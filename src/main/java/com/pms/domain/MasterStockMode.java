package com.pms.domain;

/**
 * How a master product's stock is kept (FEATURE_2612_03 / D16 · D17).
 *
 * <ul>
 *   <li>{@link #ALWAYS_STOCKED} — 「상시 입고 모드」: option stock stays empty and goes to the markets as 9999
 *       (D18); sold out = 0. Default for new and existing masters (D16 · D23).</li>
 *   <li>{@link #ACTUAL} — 「실제 재고 모드」: option stock is computed from the components' unit stock
 *       ({@code master_product_component.unit_stock}, D26).</li>
 * </ul>
 */
public enum MasterStockMode {
    ALWAYS_STOCKED,
    ACTUAL
}
