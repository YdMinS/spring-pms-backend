package com.pms.dto.response;

import java.time.LocalDate;

/**
 * One lot an old adjust − may be tied to — 「고친 입고」 (FEATURE_2612_06 R14 · §3-2 {@code CorrectionLot}).
 *
 * @param lotId      the lot row
 * @param movedOn    the lot's day
 * @param sellerName the lot's seller
 * @param quantity   what is left of the lot (0 or below included)
 */
public record CorrectionLotView(
        Long lotId,
        LocalDate movedOn,
        String sellerName,
        int quantity
) {}
