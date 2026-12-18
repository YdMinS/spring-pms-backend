package com.pms.domain;

/**
 * How a master product's stock is kept (FEATURE_2612_03 / D16 · D17).
 *
 * <ul>
 *   <li>{@link #ALWAYS_STOCKED} — 「상시 입고 모드」: option stock stays empty and goes to the markets as 9999
 *       (D18); sold out = 0. Default for new and existing masters (D16 · D23).</li>
 *   <li>{@link #ACTUAL} — 「실제 재고 모드」: option stock is computed from the product stocks of its actual-stock components
 *       ({@code product_unit_stock}, FEATURE_2612_13 / D28 · D37). Derived from the products by {@code MasterStockRecalculator.refreshStockMode}.</li>
 * </ul>
 */
public enum MasterStockMode {
    ALWAYS_STOCKED,
    ACTUAL
}
