package com.pms.dto.response;

/**
 * One 「배송비 대납」 history row (FEATURE_2612_10 P1 · P2 · P3).
 *
 * @param id              the row id (P3 payerId)
 * @param startMonth      YYYY-MM
 * @param payerSellerId   null = 「본인 부담」
 * @param payerSellerName null = 「본인 부담」
 */
public record ShippingPayerView(Long id, String startMonth, Long payerSellerId, String payerSellerName) {
}
