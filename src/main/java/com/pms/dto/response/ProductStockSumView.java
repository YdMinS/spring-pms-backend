package com.pms.dto.response;

/**
 * Stock ledger sum of one product over every seller, undecided-seller rows included (FEATURE_2612_14 D15).
 *
 * <p>The quantity keeps the stored sign: a negative sum is returned as is.
 */
public record ProductStockSumView(Long productId, long quantity) {
}
