package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Switches the actual stock on (FEATURE_2612_13 / E9 · D28 · D29 · D45). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Products to switch to actual stock")
public class ActualStockOnRequest {

    @NotEmpty(message = "물품을 고르세요")
    @Schema(description = "Product ids", example = "[10]")
    private List<Long> productIds;

    @NotNull(message = "재고 세는 방식을 고르세요")
    @Schema(description = "true = per seller, false = integrated", example = "false")
    private Boolean perSeller;

    @Valid
    @Schema(description = "Counted numbers (stock link off only; changed cells only)", nullable = true)
    private List<ActualStockCount> counts;
}
