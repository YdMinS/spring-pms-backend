package com.pms.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * 「일별 입출고 내역」 correction of a row without an amount field (FEATURE_2612_06 D3 · §3-2): the right count, an
 * optional note and an optional new day.
 *
 * @param movementId the row that was clicked
 * @param quantity   the right count (R3) — the server signs it like the row
 * @param note       the note of the correction row; blank = none
 * @param newMovedOn the row's new day, saved after the correction; null or the row's day = the day stays
 */
public record DailyCorrectRequest(
        @NotNull Long movementId,
        @NotNull @Min(value = 0, message = "맞는 개수는 0 이상이어야 합니다.") Integer quantity,
        @Size(max = 500) String note,
        LocalDate newMovedOn
) {}
