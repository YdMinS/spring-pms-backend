package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Unit stock save (FEATURE_2612_03 / E4 · R6); with release an ALWAYS_STOCKED master becomes ACTUAL (FEATURE_2612_04 / D14). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Unit stock of every component product")
public class MasterUnitStockRequest {

    @NotEmpty
    @Valid
    @Schema(description = "Every component product, once each")
    private List<MasterUnitInput> units;

    @Schema(description = "true = master-level sold-out release (channel zeros are cleared; an ALWAYS_STOCKED master becomes ACTUAL)", example = "false")
    private boolean release;
}
