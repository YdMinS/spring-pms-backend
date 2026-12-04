package com.pms.service.masterstock;

import java.util.Map;

/**
 * Unit stock → option stock (FEATURE_2612_03 / D26 · R10) — the only place that turns unit stock into option stock.
 *
 * <p>Option stock = for every component product of the option, {@code unit stock ÷ quantity in the option} rounded
 * down, and the smallest of those. A product without a unit stock counts as 0; an option without components is 0.</p>
 *
 * <p>❌ Do not repeat this arithmetic in a private method elsewhere — call {@link #optionStock}.</p>
 *
 * <pre>
 * UnitStockCalculator.optionStock(Map.of(10L, 4), Map.of(10L, 2));            // 2
 * UnitStockCalculator.optionStock(Map.of(10L, 4, 20L, 1), Map.of(10L, 1, 20L, 1)); // 1
 * </pre>
 */
public final class UnitStockCalculator {

    private UnitStockCalculator() {
    }

    /**
     * @param unitsByProduct    product id → unit stock of the master (a missing product = 0)
     * @param quantityByProduct product id → quantity of that product in one option unit
     * @return the option stock (≥ 0)
     */
    public static int optionStock(Map<Long, Integer> unitsByProduct, Map<Long, Integer> quantityByProduct) {
        if (quantityByProduct == null || quantityByProduct.isEmpty()) {
            return 0;
        }
        int min = Integer.MAX_VALUE;
        for (Map.Entry<Long, Integer> entry : quantityByProduct.entrySet()) {
            Integer units = unitsByProduct == null ? null : unitsByProduct.get(entry.getKey());
            int available = units == null ? 0 : units;
            int perOption = entry.getValue() == null ? 0 : entry.getValue();
            int stock = perOption <= 0 ? 0 : available / perOption;
            min = Math.min(min, stock);
        }
        return Math.max(0, min);
    }
}
