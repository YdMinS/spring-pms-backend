package com.pms.dto.request;

import com.pms.domain.MasterStockState;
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

    @Schema(description = "State the screen saw on releaseMasterId: SOLD_OUT or STOPPED; absent = SOLD_OUT "
            + "(FEATURE_2612_17 / D16)", nullable = true)
    private MasterStockState releaseMasterState;

    /** D67: null counts as false. */
    public boolean revive() {
        return Boolean.TRUE.equals(reviveChannelPauses);
    }

    /** FEATURE_2612_17 / D16: null counts as SOLD_OUT (an older screen does not send it). */
    public MasterStockState expectedReleaseState() {
        return releaseMasterState == null ? MasterStockState.SOLD_OUT : releaseMasterState;
    }
}
