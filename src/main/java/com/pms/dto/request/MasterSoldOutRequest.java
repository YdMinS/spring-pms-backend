package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Masters to sell out or stop selling (FEATURE_2612_03 / E1 · FEATURE_2612_17 / D3). A repeated id counts once. */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Master ids to sell out or stop selling")
public class MasterSoldOutRequest {

    @NotEmpty(message = "처리할 마스터를 고르세요")
    @Schema(description = "Master ids (a repeated id counts once)", example = "[1, 2]")
    private List<Long> masterIds;
}
