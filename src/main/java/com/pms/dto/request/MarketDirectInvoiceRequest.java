package com.pms.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The real invoice of a Coupang bundle whose representative is 777777777777 (FEATURE_2612_02 D10 · D20). The carrier
 * is the real invoice's (never DIRECT); hyphens and spaces of the invoice are stripped by the server.
 */
public record MarketDirectInvoiceRequest(
        @NotNull(message = "배송 묶음 ID는 필수입니다") Long orderShipmentId,
        @NotBlank(message = "택배사는 필수입니다")
        @Size(max = 30, message = "택배사 코드는 30자 이하여야 합니다") String deliveryCompanyCode,
        @NotBlank(message = "송장번호는 필수입니다")
        @Size(max = 50, message = "송장번호는 50자 이하여야 합니다") String invoiceNumber) {
}
