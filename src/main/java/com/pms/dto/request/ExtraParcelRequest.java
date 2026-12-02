package com.pms.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Extra box labels added to an already shipped delivery bundle — kept only here, never sent to the marketplace
 * (FEATURE_2611_35 D14). The carrier is the bundle's representative's (D15).
 *
 * <p>No count limit (D18) — each number is checked for blank and 50 characters only.
 */
public record ExtraParcelRequest(
        @NotNull(message = "배송 묶음 ID는 필수입니다") Long orderShipmentId,
        @NotEmpty(message = "추가할 송장번호를 입력하세요")
        List<@NotBlank(message = "송장번호는 필수입니다")
             @Size(max = 50, message = "송장번호는 50자 이하여야 합니다") String> invoiceNumbers) {
}
