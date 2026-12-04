package com.pms.dto.request;

import com.pms.domain.MasterStockMode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Stock mode change (FEATURE_2612_03 / E5 · R8). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Stock mode change")
public class MasterStockModeRequest {

    @NotNull
    @Schema(description = "The mode to switch to", example = "ACTUAL")
    private MasterStockMode stockMode;

    @Valid
    @Schema(description = "Unit stock — required only when switching to ACTUAL and the master is not sold out",
            nullable = true)
    private List<MasterUnitInput> units;
}
