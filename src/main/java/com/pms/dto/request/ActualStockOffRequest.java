package com.pms.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

/** Switches the actual stock off (FEATURE_2612_13 / E11 · D31 · D51 ② · D69 ①). */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Products to switch off the actual stock")
public class ActualStockOffRequest {

    @NotEmpty(message = "물품을 고르세요")
    @Schema(description = "Product ids", example = "[10]")
    private List<Long> productIds;

    @Schema(description = "The master that pressed the release (D51 ②) — it is sold empty", nullable = true)
    private Long releaseMasterId;

    @Schema(description = "true = the CHANNEL pauses of releaseMasterId are cleared too (D67)", nullable = true)
    private Boolean reviveChannelPauses;

    /** D67: null counts as false. */
    public boolean revive() {
        return Boolean.TRUE.equals(reviveChannelPauses);
    }
}
