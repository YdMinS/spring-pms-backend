package com.pms.service.inquiry;

import com.fasterxml.jackson.databind.JsonNode;
import com.pms.domain.MarketplaceAccount;
import com.pms.dto.response.InquiryAttachmentResponse;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Files customers attached to LotteON seller inquiries: listed from the 179 answer, then copied into the private storage
 * (FEATURE_2612_19 / D17 · D23 · D27), and shown on the inquiry detail (D22 · D28 · D30).
 *
 * <p>{@link #register} and {@link #fetchPending} never throw — an attachment never fails the inquiry load.
 */
public interface LotteonInquiryAttachmentService {

    /**
     * Records the attachments of one 179 row. Call it after the inquiry itself is saved, also when its text did not
     * change (D23).
     */
    void register(MarketplaceAccount account, JsonNode row);

    /**
     * Fetches this sales channel's attachments that have no copy yet, once per round (D27 · D28).
     *
     * @param inquiredFrom only inquiries asked at or after this time
     */
    void fetchPending(MarketplaceAccount account, LocalDateTime inquiredFrom);

    /** The inquiry's attachments in {@code seq} order; empty when it has none. */
    List<InquiryAttachmentResponse> getAttachments(Long inquiryId);

    /**
     * Reads our copy from the private storage. It never calls LotteON.
     *
     * @throws com.pms.exception.ResourceNotFoundException the inquiry has no such attachment (404)
     * @throws com.pms.exception.BusinessException no copy (404) · a person deleted the copy (410) · read failure (502)
     */
    InquiryAttachmentFile getFile(Long inquiryId, Long attachmentId);

    /**
     * Fetches one attachment without a copy from LotteON now, however old the inquiry is (D28). A failed fetch does not
     * throw: the answer carries the reason. An attachment with a copy or over the size limit is returned as it is.
     *
     * @throws com.pms.exception.ResourceNotFoundException the inquiry has no such attachment (404)
     * @throws com.pms.exception.BusinessException LotteON calls are off or there is no private storage (503)
     * @throws IllegalArgumentException the sales channel has no key (400)
     */
    InquiryAttachmentResponse retry(Long inquiryId, Long attachmentId);
}
