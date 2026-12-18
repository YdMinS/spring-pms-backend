package com.pms.dto.response;

/** One seller number of a per-seller product (FEATURE_2612_13 / D80 ②). */
public record SellerStockLine(Long sellerId, String sellerName, int unitStock) {
}
