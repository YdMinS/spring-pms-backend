package com.pms.service.masterstock;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** FEATURE_2612_03 / D26 · R10: option stock = min over components of floor(unit ÷ quantity). */
class UnitStockCalculatorTest {

    @Test
    void testOptionStockFloorsPerComponent() {
        Map<Long, Integer> units = Map.of(10L, 4);

        assertThat(UnitStockCalculator.optionStock(units, Map.of(10L, 1))).isEqualTo(4);
        assertThat(UnitStockCalculator.optionStock(units, Map.of(10L, 2))).isEqualTo(2);
        assertThat(UnitStockCalculator.optionStock(units, Map.of(10L, 3))).isEqualTo(1);
    }

    @Test
    void testOptionStockTakesMinimumAcrossComponents() {
        assertThat(UnitStockCalculator.optionStock(Map.of(10L, 4, 20L, 1), Map.of(10L, 1, 20L, 1))).isEqualTo(1);
    }

    /** FEATURE_2612_13 / D77: a product without a number is not actual and is left out. */
    @Test
    void testOptionStockSkipsProductWithoutNumber() {
        assertThat(UnitStockCalculator.optionStock(Map.of(10L, 30), Map.of(10L, 6, 20L, 1))).isEqualTo(5);
    }

    @Test
    void testOptionStockIsZeroWhenActualProductEmpty() {
        assertThat(UnitStockCalculator.optionStock(Map.of(10L, 0), Map.of(10L, 6, 20L, 1))).isZero();
    }

    /** FEATURE_2612_13 / D80 ④: no actual product = empty (9999 on the market). */
    @Test
    void testOptionStockIsNullWithoutActualProduct() {
        assertThat(UnitStockCalculator.optionStock(Map.of(), Map.of(10L, 6))).isNull();
    }
}
