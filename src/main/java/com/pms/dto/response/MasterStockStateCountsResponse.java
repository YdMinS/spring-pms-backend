package com.pms.dto.response;

/** Master count per stock tab (FEATURE_2612_04 / D13 · FEATURE_2612_17 / D9) — all = the sum of the other four. */
public record MasterStockStateCountsResponse(long all, long inStock, long partial, long soldOut, long stopped) {
}
