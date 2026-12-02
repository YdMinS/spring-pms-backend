package com.pms.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** 「택배비 내역」 one-parcel charge = registered cost × 1.1, rounded half up to the won (FEATURE_2611_35 D6). */
class CarrierRateTest {

    @Test
    void testChargeWithVatRoundsEachParcelHalfUp() {
        BigDecimal vat = new BigDecimal("0.1");

        assertThat(CarrierRate.chargeWithVat(new BigDecimal("3000"), vat)).isEqualByComparingTo("3300");
        assertThat(CarrierRate.chargeWithVat(new BigDecimal("2750"), vat)).isEqualByComparingTo("3025");
        assertThat(CarrierRate.chargeWithVat(new BigDecimal("2345"), vat)).isEqualByComparingTo("2580");
        assertThat(CarrierRate.chargeWithVat(new BigDecimal("3333"), vat)).isEqualByComparingTo("3666");
    }
}
