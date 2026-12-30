package com.pms.service.inquiry;

import com.fasterxml.jackson.databind.JsonNode;
import com.pms.config.LotteonProperties;
import com.pms.domain.LotteonInquiryAttachment;
import com.pms.domain.LotteonInquiryAttachmentStatus;
import com.pms.domain.MarketplaceAccount;
import com.pms.dto.response.InquiryAttachmentResponse;
import com.pms.exception.BusinessException;
import com.pms.exception.PrivateFileNotFoundException;
import com.pms.exception.ResourceNotFoundException;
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
import org.springframework.http.HttpStatus;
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
    /** D12: shown when LotteON gave no reason of its own. */
    static final String LOAD_FAILED_MESSAGE = "첨부파일을 불러오지 못했습니다";
    /** D30: the row has a key but the bucket has no such object. */
    static final String REMOVED_MESSAGE = "지운 첨부입니다";
    /** D26: retry without a private bucket. */
    static final String STORAGE_NOT_READY_MESSAGE = "첨부 저장 공간이 아직 준비되지 않았습니다";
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

    @Override
    public List<InquiryAttachmentResponse> getAttachments(Long inquiryId) {
        return lotteonInquiryAttachmentRepository.findByCustomerInquiry_IdOrderBySeqAsc(inquiryId).stream()
                .map(LotteonInquiryAttachmentServiceImpl::toResponse)
                .toList();
    }

    @Override
    public InquiryAttachmentFile getFile(Long inquiryId, Long attachmentId) {
        LotteonInquiryAttachment attachment = find(inquiryId, attachmentId);
        if (!attachment.hasCopy()) {
            throw new BusinessException(LOAD_FAILED_MESSAGE, HttpStatus.NOT_FOUND);
        }
        try {
            return new InquiryAttachmentFile(privateFileStorage.get(attachment.getStoredKey()),
                    attachment.getContentType(), fileName(attachment));
        } catch (PrivateFileNotFoundException e) {
            throw new BusinessException(REMOVED_MESSAGE, HttpStatus.GONE);
        } catch (RuntimeException e) {
            log.warn("[LotteON] inquiry attachment copy not read: attachment={} error={}", attachmentId,
                    e.getClass().getSimpleName());
            throw new BusinessException(LOAD_FAILED_MESSAGE, HttpStatus.BAD_GATEWAY);
        }
    }

    @Override
    public InquiryAttachmentResponse retry(Long inquiryId, Long attachmentId) {
        LotteonInquiryAttachment attachment = find(inquiryId, attachmentId);
        if (!retryable(attachment)) {
            return toResponse(attachment);
        }
        // R5: the development server answer comes before the storage one.
        if (!lotteonProperties.isOutboundEnabled()) {
            throw new BusinessException(LotteonApiClient.OUTBOUND_DISABLED_MESSAGE, HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (!privateFileStorage.isReady()) {
            throw new BusinessException(STORAGE_NOT_READY_MESSAGE, HttpStatus.SERVICE_UNAVAILABLE);
        }
        fetch(attachment, LotteonCredentials.of(attachment.getCustomerInquiry().getMarketplaceAccount()).apiKey());
        return toResponse(find(inquiryId, attachmentId));
    }

    private LotteonInquiryAttachment find(Long inquiryId, Long attachmentId) {
        return lotteonInquiryAttachmentRepository.findByIdAndCustomerInquiry_Id(attachmentId, inquiryId)
                .orElseThrow(() -> new ResourceNotFoundException("InquiryAttachment", attachmentId));
    }

    private static InquiryAttachmentResponse toResponse(LotteonInquiryAttachment attachment) {
        boolean stored = attachment.hasCopy();
        return new InquiryAttachmentResponse(attachment.getId(), attachment.getSeq(), stored,
                stored && attachment.getContentType().startsWith("image/"),
                stored ? null : failureMessage(attachment), retryable(attachment));
    }

    /** D28 · D30: a stored file and a file over the size limit are never fetched again. */
    private static boolean retryable(LotteonInquiryAttachment attachment) {
        return !attachment.hasCopy() && attachment.getStatus() != LotteonInquiryAttachmentStatus.TOO_LARGE;
    }

    private static String failureMessage(LotteonInquiryAttachment attachment) {
        if (attachment.getStatus() == LotteonInquiryAttachmentStatus.TOO_LARGE) {
            return TOO_LARGE_MESSAGE;
        }
        return attachment.getFailureReason() != null ? attachment.getFailureReason() : LOAD_FAILED_MESSAGE;
    }

    /** D10 · R9: our number plus the original extension. */
    private static String fileName(LotteonInquiryAttachment attachment) {
        String name = "첨부 " + attachment.getSeq();
        return attachment.getFileExt() == null ? name : name + "." + attachment.getFileExt();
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
