package com.pms.dto.response;

/** Master count per sold-out state (FEATURE_2612_04 / D13 · PLAN §3-2). */
public record MasterStockStateCountsResponse(long all, long inStock, long partial, long soldOut) {
}
