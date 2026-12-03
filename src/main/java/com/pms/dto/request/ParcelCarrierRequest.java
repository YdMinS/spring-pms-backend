package com.pms.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * Carrier picked by hand for parcels (FEATURE_2612_01 D10 · D17 · R1); null or blank carrierCode = back to 「택배사 모름」.
 */
public record ParcelCarrierRequest(
        @NotEmpty(message = "택배사를 지정할 송장을 고르세요") List<@NotNull Long> parcelIds,
        String carrierCode) {
}
