package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Masters to release or resume (FEATURE_2612_13 / E2 · D67 · FEATURE_2612_17 / D5). A repeated id counts once. */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Master ids to release or resume, and whether the channel pauses are revived too")
public class MasterReleaseRequest {

    @NotEmpty(message = "처리할 마스터를 고르세요")
    @Schema(description = "Master ids (a repeated id counts once)", example = "[1, 2]")
    private List<Long> masterIds;

    @Schema(description = "true = the CHANNEL pauses are cleared too (D67); absent = false", nullable = true)
    private Boolean reviveChannelPauses;

    /** D67: null counts as false. */
    public boolean revive() {
        return Boolean.TRUE.equals(reviveChannelPauses);
    }
}
