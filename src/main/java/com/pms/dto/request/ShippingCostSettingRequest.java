package com.pms.dto.request;

import jakarta.validation.constraints.NotNull;

/** Shipping cost VAT settings save request (FEATURE_2612_10 S2). */
public record ShippingCostSettingRequest(
        @NotNull(message = "택배비 부가세 여부를 보내세요")
        Boolean carrierVat,
        @NotNull(message = "상자비 부가세 여부를 보내세요")
        Boolean boxVat) {
}
