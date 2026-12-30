package com.pms.service.inquiry;

import com.fasterxml.jackson.databind.JsonNode;
import com.pms.config.LotteonProperties;
import com.pms.domain.LotteonInquiryAttachment;
import com.pms.domain.LotteonInquiryAttachmentStatus;
import com.pms.domain.MarketplaceAccount;
import com.pms.repository.LotteonInquiryAttachmentRepository;
import com.pms.service.ImageSignature;
import com.pms.service.PrivateFileStorage;
import com.pms.service.lotteon.LotteonApiClient;
import com.pms.service.lotteon.LotteonCredentials;
import com.pms.service.lotteon.LotteonFileException;
import com.pms.service.lotteon.LotteonOrderRows;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link LotteonInquiryAttachmentService} implementation (FEATURE_2612_19).
 *
 * <p>🔴 No {@code @Transactional} on the class or on any method: it waits for external HTTP (LotteON and S3), which must
 * not hold a database transaction. {@link LotteonInquiryAttachmentRecorder} commits each write on its own.
 *
 * <p>🔴 Logs carry our numbers and the exception class only — never the address or the exception text (D4).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LotteonInquiryAttachmentServiceImpl implements LotteonInquiryAttachmentService {

    /** D27: per sales channel and round; the rest waits for the next round. */
    static final int MAX_FILES_PER_ROUND = 20;
    /** D20. */
    static final String TOO_LARGE_MESSAGE = "첨부파일이 너무 커서 저장할 수 없습니다";
    /** R2: stored type of a file that is not one of the four image formats. */
    static final String DOWNLOAD_ONLY_TYPE = "application/octet-stream";

    /** Column lengths (R7). */
    private static final int FILE_ID_MAX_LENGTH = 100;
    private static final int OPEN_API_URL_MAX_LENGTH = 200;

    private final LotteonInquiryAttachmentRepository lotteonInquiryAttachmentRepository;
    private final LotteonInquiryAttachmentRecorder lotteonInquiryAttachmentRecorder;
    private final LotteonApiClient lotteonApiClient;
    private final LotteonProperties lotteonProperties;
    private final PrivateFileStorage privateFileStorage;

    @Override
    public void register(MarketplaceAccount account, JsonNode row) {
        String externalInquiryId = LotteonOrderRows.text(row, "slrInqNo");
        try {
            List<LotteonInquiryAttachmentRecorder.AttachmentRow> rows = attachmentRows(row);
            if (!rows.isEmpty()) {
                lotteonInquiryAttachmentRecorder.register(account.getId(), externalInquiryId, rows);
            }
        } catch (RuntimeException e) {
            log.warn("[LotteON] inquiry attachments not registered: inquiry={} error={}", externalInquiryId,
                    e.getClass().getSimpleName());
        }
    }

    @Override
    public void fetchPending(MarketplaceAccount account, LocalDateTime inquiredFrom) {
        if (!lotteonProperties.isOutboundEnabled() || !privateFileStorage.isReady()) {
            return;
        }
        try {
            List<LotteonInquiryAttachment> attachments = lotteonInquiryAttachmentRepository.findFetchable(
                    account.getId(), inquiredFrom, PageRequest.of(0, MAX_FILES_PER_ROUND));
            if (attachments.isEmpty()) {
                return;
            }
            String apiKey = LotteonCredentials.of(account).apiKey();
            for (LotteonInquiryAttachment attachment : attachments) {
                if (!fetch(attachment, apiKey)) {
                    return;
                }
            }
        } catch (RuntimeException e) {
            log.warn("[LotteON] inquiry attachment round failed: account={} error={}", account.getId(),
                    e.getClass().getSimpleName());
        }
    }

    /** The readable {@code atflList} items (D17); an item without a usable number or address is dropped (R7). */
    static List<LotteonInquiryAttachmentRecorder.AttachmentRow> attachmentRows(JsonNode row) {
        List<LotteonInquiryAttachmentRecorder.AttachmentRow> rows = new ArrayList<>();
        for (JsonNode item : row.path("atflList")) {
            String fileId = LotteonOrderRows.text(item, "fileId");
            String openApiUrl = LotteonOrderRows.text(item, "atflOpenApiUrl");
            if (fileId == null || fileId.length() > FILE_ID_MAX_LENGTH
                    || openApiUrl == null || openApiUrl.length() > OPEN_API_URL_MAX_LENGTH) {
                log.warn("[LotteON] unreadable inquiry attachment skipped: inquiry={}",
                        LotteonOrderRows.text(row, "slrInqNo"));
                continue;
            }
            rows.add(new LotteonInquiryAttachmentRecorder.AttachmentRow(fileId, openApiUrl,
                    extension(LotteonOrderRows.text(item, "atflNm"))));
        }
        return rows;
    }

    /** R9: the 1 ~ 10 letters or digits after the last dot, as they are; anything else → null. */
    private static String extension(String fileName) {
        if (fileName == null || fileName.lastIndexOf('.') < 0) {
            return null;
        }
        String value = fileName.substring(fileName.lastIndexOf('.') + 1);
        return value.matches("[A-Za-z0-9]{1,10}") ? value : null;
    }

    /**
     * Fetches one file, stores it and records the result.
     *
     * @return false = stop this sales channel's round (D27)
     */
    private boolean fetch(LotteonInquiryAttachment attachment, String apiKey) {
        Long id = attachment.getId();
        try {
            byte[] content = lotteonApiClient.downloadFile(attachment.getOpenApiUrl(), apiKey);
            String contentType = ImageSignature.detect(content).map(ImageSignature::contentType)
                    .orElse(DOWNLOAD_ONLY_TYPE);
            String key = storageKey(attachment);
            privateFileStorage.put(key, content, contentType);
            lotteonInquiryAttachmentRecorder.recordFetched(id, key, contentType);
            return true;
        } catch (LotteonFileException e) {
            log.warn("[LotteON] inquiry attachment not fetched: attachment={} reason={}", id, e.getReason());
            boolean tooLarge = e.getReason() == LotteonFileException.Reason.TOO_LARGE;
            lotteonInquiryAttachmentRecorder.recordFetchFailure(id,
                    tooLarge ? LotteonInquiryAttachmentStatus.TOO_LARGE : LotteonInquiryAttachmentStatus.FAILED,
                    tooLarge ? TOO_LARGE_MESSAGE : e.getMessage());
            return e.getReason() != LotteonFileException.Reason.STOP_ROUND;
        } catch (RuntimeException e) {
            log.warn("[LotteON] inquiry attachment not stored: attachment={} error={}", id,
                    e.getClass().getSimpleName());
            lotteonInquiryAttachmentRecorder.recordFetchFailure(id, LotteonInquiryAttachmentStatus.FAILED, null);
            return true;
        }
    }

    /** D26: fixed per attachment, so a second fetch overwrites the same object. */
    private static String storageKey(LotteonInquiryAttachment attachment) {
        return "tenants/" + attachment.getTenantId() + "/inquiry-attachments/"
                + attachment.getCustomerInquiry().getId() + "/" + attachment.getSeq();
    }
}
