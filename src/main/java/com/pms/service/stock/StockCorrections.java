package com.pms.service.stock;

import com.pms.domain.StockAllocation;
import com.pms.domain.StockMovement;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The combined and empty counts of a row (FEATURE_2612_06 R3 · R12) — the one place that counts corrections.
 *
 * <p>Used by {@code LotLedgerServiceImpl.rebuild} · {@code StockDailyServiceImpl} · {@code StockFillServiceImpl} ·
 * {@code StockCorrectionServiceImpl}.
 *
 * <p>❌ Do not count corrections in a private method elsewhere.
 */
public final class StockCorrections {

    private StockCorrections() {
    }

    /** The row's quantity plus the quantities of its correction rows among {@code corrections}. */
    public static int effectiveQuantity(StockMovement row, Collection<StockMovement> corrections) {
        int sum = row.getQuantity();
        for (StockMovement c : corrections) {
            if (c.getCorrectedMovement() != null && Objects.equals(c.getCorrectedMovement().getId(), row.getId())) {
                sum += c.getQuantity();
            }
        }
        return sum;
    }

    /**
     * Pieces of an outgoing row without a lot: −combined count − Σ |quantity| of the row's pieces among
     * {@code allocations}; never below 0.
     */
    public static int emptyQuantity(StockMovement row, Collection<StockMovement> corrections,
                                    Collection<StockAllocation> allocations) {
        int placed = 0;
        for (StockAllocation a : allocations) {
            if (Objects.equals(a.getMovement().getId(), row.getId())) {
                placed += Math.abs(a.getQuantity());
            }
        }
        return Math.max(-effectiveQuantity(row, corrections) - placed, 0);
    }

    /** Corrected row id → its correction rows, in the given order. */
    public static Map<Long, List<StockMovement>> byCorrectedRow(Collection<StockMovement> corrections) {
        Map<Long, List<StockMovement>> map = new LinkedHashMap<>();
        for (StockMovement c : corrections) {
            if (c.getCorrectedMovement() == null) continue;
            map.computeIfAbsent(c.getCorrectedMovement().getId(), k -> new ArrayList<>()).add(c);
        }
        return map;
    }
}
