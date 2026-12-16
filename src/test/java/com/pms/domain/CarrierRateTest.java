package com.pms.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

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

    @Test
    void testAppliesFromIsFirstDayWhenWholeMonth() {
        LocalDate day = LocalDate.of(2026, 9, 5);
        CarrierRate wholeMonth = CarrierRate.builder().effectiveDate(day).wholeMonth(true).build();
        CarrierRate fromDay = CarrierRate.builder().effectiveDate(day).wholeMonth(false).build();

        assertThat(wholeMonth.appliesFrom()).isEqualTo(LocalDate.of(2026, 9, 1));
        assertThat(fromDay.appliesFrom()).isEqualTo(LocalDate.of(2026, 9, 5));
    }

    /** FEATURE_2612_10 R5: a debtor share is rounded up to the won; one seller or fewer keeps the amount. */
    @Test
    void testDebtorShareRoundsUp() {
        assertThat(CarrierRate.debtorShare(new BigDecimal("3301"), 3)).isEqualByComparingTo("1101");
        assertThat(CarrierRate.debtorShare(new BigDecimal("3301"), 2)).isEqualByComparingTo("1651");
        assertThat(CarrierRate.debtorShare(new BigDecimal("300"), 3)).isEqualByComparingTo("100");
        assertThat(CarrierRate.debtorShare(new BigDecimal("3301"), 1)).isEqualByComparingTo("3301");
        assertThat(CarrierRate.debtorShare(new BigDecimal("3301"), 0)).isEqualByComparingTo("3301");
    }
}
