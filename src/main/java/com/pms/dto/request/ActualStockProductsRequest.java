package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Products of an actual-stock preview (FEATURE_2612_13 / E8 · E10). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Product ids of an actual-stock preview")
public class ActualStockProductsRequest {

    @NotEmpty(message = "물품을 고르세요")
    @Schema(description = "Product ids", example = "[10]")
    private List<Long> productIds;
}
