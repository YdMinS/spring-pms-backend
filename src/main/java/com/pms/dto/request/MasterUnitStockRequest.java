package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Unit stock save of an ACTUAL master (FEATURE_2612_03 / E4 · R6). */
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

    @Schema(description = "true = master-level sold-out release (channel zeros are cleared)", example = "false")
    private boolean release;
}
