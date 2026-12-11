package com.pms.domain;

import java.util.Set;

/**
 * Why a physical stock movement happened (PLAN 2609_28 D7).
 *
 * <p>A code, not free text — "top N disposal causes" has to be countable.
 *
 * <p>Each value carries the {@link StockMovementType}s it may appear under, so the combination check
 * stays a single {@link #allowedFor(StockMovementType)} call instead of string comparisons scattered
 * across the service. Adding a reason means touching this file only — except a reason tied to a
 * claim (EXCHANGE_SHIP, FEATURE_2611_34 D40), whose rule also lives in
 * {@code StockLedgerServiceImpl#validate}.
 *
 * <p>⚠️ {@code SAMPLE} and {@code INTERNAL_USE} sit under {@code DISPOSAL} on purpose: from the
 * ledger's point of view they are identical — a decrease that is not a sale. What separates them is
 * where the money lands (loss vs marketing / internal cost), and that is exactly what this
 * {@code reason} column answers later. Giving them their own movement type would split the balance
 * arithmetic for no gain.
 */
public enum StockReason {

    /**
     * Bought from a supplier — the unit price is inherited from {@code purchase_record} (D8). Without a
     * record (stock link off, FEATURE_2610_09 D71 round 12 · 13) it follows the {@code OPENING} rule below.
     */
    PURCHASE(StockMovementType.STOCK_IN),

    /**
     * Goods already in the warehouse when the ledger started (D10). Unit price is optional: a typed
     * price wins, otherwise the product's registered price is snapshotted.
     */
    OPENING(StockMovementType.STOCK_IN),

    /** Received for free (sample, promotion) — unit price forced to 0 (D8). */
    FREE(StockMovementType.STOCK_IN),

    DAMAGED(StockMovementType.DISPOSAL),
    EXPIRED(StockMovementType.DISPOSAL),
    LOST(StockMovementType.DISPOSAL),
    SAMPLE(StockMovementType.DISPOSAL),
    INTERNAL_USE(StockMovementType.DISPOSAL),
    /** Goods sent back to the supplier, stock only (FEATURE_2611_34 D5 · D6). */
    SUPPLIER_RETURN(StockMovementType.DISPOSAL),
    /**
     * Goods re-sent to a customer for an exchange; the only disposal reason that requires an exchange claim
     * (FEATURE_2611_34 D40).
     */
    EXCHANGE_SHIP(StockMovementType.DISPOSAL),

    /** Stock count difference. */
    COUNT_DIFF(StockMovementType.ADJUST),

    /** A correction row (FEATURE_2612_06 D16) — written only from 「일별 입출고 내역」; allowed for no type. */
    CORRECTION,

    /** Anything else — requires {@code reasonNote} so the row is still explainable. */
    ETC(StockMovementType.STOCK_IN, StockMovementType.DISPOSAL, StockMovementType.ADJUST);

    private final Set<StockMovementType> types;

    StockReason(StockMovementType... types) {
        this.types = Set.of(types);
    }

    /** Whether this reason may be used with the given movement type. */
    public boolean allowedFor(StockMovementType type) {
        return types.contains(type);
    }
}
