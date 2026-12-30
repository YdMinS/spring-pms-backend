package com.pms.service.inquiry;

import com.pms.domain.CustomerInquiry;
import com.pms.domain.InquiryType;
import com.pms.domain.LotteonInquiryAttachment;
import com.pms.domain.LotteonInquiryAttachmentStatus;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.CustomerInquiryRepository;
import com.pms.repository.LotteonInquiryAttachmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The only writer of {@code lotteon_inquiry_attachment} (FEATURE_2612_19). Each method commits on its own because the
 * caller ({@link LotteonInquiryAttachmentServiceImpl}) runs external HTTP without a transaction.
 */
@Component
@RequiredArgsConstructor
public class LotteonInquiryAttachmentRecorder {

    private static final int FAILURE_REASON_MAX_LENGTH = 500;

    private final LotteonInquiryAttachmentRepository lotteonInquiryAttachmentRepository;
    private final CustomerInquiryRepository customerInquiryRepository;

    /** One readable {@code atflList} item. */
    public record AttachmentRow(String fileId, String openApiUrl, String fileExt) {
    }

    /**
     * Adds new files after the inquiry's last {@code seq} and moves the address of files without a copy (D23). A file
     * with a copy is untouched, and a file missing from the answer keeps its row.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void register(Long accountId, String externalInquiryId, List<AttachmentRow> rows) {
        Optional<CustomerInquiry> inquiry = customerInquiryRepository
                .findByMarketplaceAccount_IdAndInquiryTypeAndExternalInquiryId(accountId, InquiryType.SELLER_INQUIRY,
                        externalInquiryId);
        if (inquiry.isEmpty()) {
            return;
        }
        Map<String, LotteonInquiryAttachment> stored = new HashMap<>();
        int lastSeq = 0;
        for (LotteonInquiryAttachment attachment : lotteonInquiryAttachmentRepository
                .findByCustomerInquiry_IdOrderBySeqAsc(inquiry.get().getId())) {
            stored.put(attachment.getFileId(), attachment);
            lastSeq = Math.max(lastSeq, attachment.getSeq());
        }
        Set<String> seen = new HashSet<>();
        for (AttachmentRow row : rows) {
            if (!seen.add(row.fileId())) {
                continue;
            }
            LotteonInquiryAttachment existing = stored.get(row.fileId());
            if (existing == null) {
                lastSeq++;
                lotteonInquiryAttachmentRepository.save(LotteonInquiryAttachment.builder()
                        .customerInquiry(inquiry.get())
                        .fileId(row.fileId())
                        .openApiUrl(row.openApiUrl())
                        .fileExt(row.fileExt())
                        .seq(lastSeq)
                        .status(LotteonInquiryAttachmentStatus.PENDING)
                        .build());
            } else if (!existing.hasCopy() && !existing.getOpenApiUrl().equals(row.openApiUrl())) {
                lotteonInquiryAttachmentRepository.save(existing.toBuilder().openApiUrl(row.openApiUrl()).build());
            }
        }
    }

    /** The copy is in the private storage. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFetched(Long attachmentId, String storedKey, String contentType) {
        lotteonInquiryAttachmentRepository.save(find(attachmentId).toBuilder()
                .status(LotteonInquiryAttachmentStatus.STORED)
                .storedKey(storedKey)
                .contentType(contentType)
                .storedAt(LocalDateTime.now())
                .failureReason(null)
                .build());
    }

    /**
     * The fetch failed. A row that already has a copy is left alone.
     *
     * @param reason the text to show, null when there is none; cut to the column length
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFetchFailure(Long attachmentId, LotteonInquiryAttachmentStatus status, String reason) {
        LotteonInquiryAttachment attachment = find(attachmentId);
        if (attachment.hasCopy()) {
            return;
        }
        String text = (reason == null || reason.length() <= FAILURE_REASON_MAX_LENGTH)
                ? reason : reason.substring(0, FAILURE_REASON_MAX_LENGTH);
        lotteonInquiryAttachmentRepository.save(attachment.toBuilder().status(status).failureReason(text).build());
    }

    private LotteonInquiryAttachment find(Long attachmentId) {
        return lotteonInquiryAttachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Inquiry attachment", attachmentId));
    }
}
