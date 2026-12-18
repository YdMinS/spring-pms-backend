package com.pms.dto.response;

/** D45 · D80 ①: the current ledger balance of one seller (negatives as they are). */
public record SellerBalanceLine(Long sellerId, String sellerName, Long productId, long onHand) {
}
