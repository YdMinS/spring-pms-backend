package com.pms.service.inquiry;

import com.fasterxml.jackson.databind.JsonNode;
import com.pms.domain.MarketplaceAccount;

import java.time.LocalDateTime;

/**
 * Files customers attached to LotteON seller inquiries: listed from the 179 answer, then copied into the private storage
 * (FEATURE_2612_19 / D17 · D23 · D27). Neither method throws — an attachment never fails the inquiry load.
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
}
