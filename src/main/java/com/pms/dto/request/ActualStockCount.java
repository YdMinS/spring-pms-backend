package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** One counted number of a switch-on (FEATURE_2612_13 / D45 · D80 ①). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Counted number of one product for one seller")
public class ActualStockCount {

    @NotNull
    @Schema(description = "Product id", example = "10")
    private Long productId;

    @NotNull
    @Schema(description = "Seller id", example = "1")
    private Long sellerId;

    @NotNull
    @Schema(description = "Counted number", example = "5")
    private Integer quantity;
}
