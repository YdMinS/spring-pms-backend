package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Switches integrated ↔ per seller (FEATURE_2612_13 / E13 · D26 · D34). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Actual-stock counting method")
public class ActualStockMethodRequest {

    @NotNull(message = "재고 세는 방식을 고르세요")
    @Schema(description = "true = per seller, false = integrated", example = "true")
    private Boolean perSeller;
}
