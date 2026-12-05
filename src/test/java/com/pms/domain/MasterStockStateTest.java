package com.pms.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** FEATURE_2612_04 / R1: option stocks → sold-out state (PLAN §3-6). */
class MasterStockStateTest {

    static Stream<Arguments> stocks() {
        return Stream.of(
                Arguments.of(Arrays.<Integer>asList(), MasterStockState.IN_STOCK),
                Arguments.of(Arrays.asList(5, null), MasterStockState.IN_STOCK),
                Arguments.of(Arrays.asList(0, null), MasterStockState.PARTIAL),
                Arguments.of(Arrays.asList(0, 3), MasterStockState.PARTIAL),
                Arguments.of(Arrays.asList(0, 0), MasterStockState.SOLD_OUT));
    }

    @ParameterizedTest
    @MethodSource("stocks")
    void testOf(List<Integer> stocks, MasterStockState expected) {
        assertThat(MasterStockState.of(stocks)).isEqualTo(expected);
    }
}
