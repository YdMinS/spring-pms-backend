package com.pms.service.masterstock;

import java.util.Map;

/**
 * Product stock → option stock (FEATURE_2612_13 / D77) — the only place that turns product stocks into option stock.
 *
 * <p>Option stock = the smallest of {@code stock ÷ quantity} rounded down over the option's actual-stock products; a product missing from the map is not actual and is left out; no actual product = null.</p>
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
     * @param numbersByProduct product id → stock of the actual-stock products only
     * @param quantityByProduct product id → quantity of that product in one option unit
     * @return the option stock (≥ 0), or null when none of the option's products is actual
     */
    public static Integer optionStock(Map<Long, Integer> numbersByProduct, Map<Long, Integer> quantityByProduct) {
        if (quantityByProduct == null || quantityByProduct.isEmpty() || numbersByProduct == null) {
            return null;
        }
        Integer min = null;
        for (Map.Entry<Long, Integer> entry : quantityByProduct.entrySet()) {
            Integer number = numbersByProduct.get(entry.getKey());
            if (number == null) {
                continue;
            }
            int perOption = entry.getValue() == null ? 0 : entry.getValue();
            int stock = perOption <= 0 ? 0 : Math.max(0, number) / perOption;
            min = min == null ? stock : Math.min(min, stock);
        }
        return min;
    }
}
