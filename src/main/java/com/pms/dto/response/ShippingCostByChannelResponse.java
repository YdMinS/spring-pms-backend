package com.pms.dto.response;

import java.util.List;

/** 「택배비 내역」 per seller and channel (FEATURE_2611_35 PLAN §3-4). Sellers by id, channels by account id (R13). */
public record ShippingCostByChannelResponse(ShippingCostCounts total, List<SellerRow> sellers) {

    /** One seller and its channels. */
    public record SellerRow(Long sellerId, String sellerName, ShippingCostCounts counts, List<ChannelRow> channels) {
    }

    /** One channel (marketplace account). */
    public record ChannelRow(Long accountId, String platform, String accountAlias, ShippingCostCounts counts) {
    }
}
