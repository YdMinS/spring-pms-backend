package com.pms.dto.response;

/** FEATURE_2612_16 / D6: one channel of a master with at least one sold-out option; both counts cover active options only. */
public record SoldOutChannelLine(Long listingId, String platform, String sellerName, int optionCount,
                                 int soldOutOptionCount) {
}
