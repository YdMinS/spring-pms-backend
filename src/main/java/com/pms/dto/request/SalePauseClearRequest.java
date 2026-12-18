package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Channel options whose sale pause is cleared (FEATURE_2612_13 / E14 · D66). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Channel option ids to sell again")
public class SalePauseClearRequest {

    @NotEmpty(message = "다시 팔 옵션을 고르세요")
    @Schema(description = "Channel option ids", example = "[700]")
    private List<Long> listingOptionIds;
}
