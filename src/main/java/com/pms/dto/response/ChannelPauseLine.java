package com.pms.dto.response;

/** D67: a channel of the master with a CHANNEL pause. */
public record ChannelPauseLine(Long masterId, String masterName, Long listingId, String sellerName, String platform) {
}
