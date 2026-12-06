package com.pms.domain;

import java.util.Collection;

/**
 * Sold-out state of a master product's option stocks.
 *
 * <p>The one rule: FEATURE_2612_04 / D2 · D9 · D21 (PLAN §3-6).</p>
 *
 * <table>
 *   <caption>Option stocks → state</caption>
 *   <tr><th>Option stocks</th><th>State</th></tr>
 *   <tr><td>{@code []} (no option)</td><td>{@link #IN_STOCK}</td></tr>
 *   <tr><td>{@code [5, null]}</td><td>{@link #IN_STOCK}</td></tr>
 *   <tr><td>{@code [0, null]}</td><td>{@link #PARTIAL} (empty is not 0)</td></tr>
 *   <tr><td>{@code [0, 3]}</td><td>{@link #PARTIAL}</td></tr>
 *   <tr><td>{@code [0, 0]}</td><td>{@link #SOLD_OUT}</td></tr>
 * </table>
 */
public enum MasterStockState {
    IN_STOCK,
    PARTIAL,
    SOLD_OUT;

    /**
     * Computes the state from the master's option stocks. A {@code null} stock is not 0.
     *
     * @param optionStocks stock of every option of one master (may be empty, elements may be null)
     */
    public static MasterStockState of(Collection<Integer> optionStocks) {
        long zeros = optionStocks.stream()
                .filter(stock -> stock != null && stock == 0)
                .count();
        if (zeros == 0) {
            return IN_STOCK;
        }
        return zeros == optionStocks.size() ? SOLD_OUT : PARTIAL;
    }
}
