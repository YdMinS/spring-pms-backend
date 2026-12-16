package com.pms.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Save one 「배송비 대납」 history row (FEATURE_2612_10 P2).
 *
 * @param startMonth    YYYY-MM
 * @param payerSellerId the paying seller; null = 「본인 부담」
 */
public record ShippingPayerRequest(
        @NotNull(message = "시작 월은 YYYY-MM 형식이어야 합니다")
        @Pattern(regexp = "^\\d{4}-(0[1-9]|1[0-2])$", message = "시작 월은 YYYY-MM 형식이어야 합니다")
        String startMonth,
        Long payerSellerId) {
}
