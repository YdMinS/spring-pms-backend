package com.pms.dto.request;

import jakarta.validation.constraints.NotNull;

/**
 * Ties an old adjust − of 「일별 입출고 내역」 to a lot (FEATURE_2612_06 D12 · D22 · §3-2).
 *
 * @param movementId the adjust − row
 * @param lotId      the lot picked from {@code GET /api/admin/stock/daily/attach-lots}
 */
public record DailyAttachRequest(
        @NotNull Long movementId,
        @NotNull Long lotId
) {}
