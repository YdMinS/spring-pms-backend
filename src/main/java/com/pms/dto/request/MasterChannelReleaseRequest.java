package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Release one channel (FEATURE_2612_03 / E6 · R7). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Release one channel listing")
public class MasterChannelReleaseRequest {

    @Valid
    @Schema(description = "Unit stock — required only when the master is ACTUAL and sold out", nullable = true)
    private List<MasterUnitInput> units;
}
