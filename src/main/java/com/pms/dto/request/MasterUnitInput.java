package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Unit stock of one component product (FEATURE_2612_03 / D26). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Unit stock of one component product")
public class MasterUnitInput {

    @NotNull
    @Schema(description = "Component product id", example = "10")
    private Long productId;

    @NotNull
    @Min(0)
    @Max(99999)
    @Schema(description = "Unit stock", example = "4")
    private Integer unitStock;
}
