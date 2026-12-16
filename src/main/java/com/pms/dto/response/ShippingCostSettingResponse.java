package com.pms.dto.response;

/**
 * Shipping cost VAT settings (FEATURE_2612_10 S1 · S2).
 *
 * @param carrierVat      「택배비에 부가세 10% 더하기」 — true when no row
 * @param boxVat          「상자비에 부가세 10% 더하기」 — false when no row
 * @param payerDesignated the 「배송비 대납」 history has at least one row (R15)
 */
public record ShippingCostSettingResponse(boolean carrierVat, boolean boxVat, boolean payerDesignated) {
}
