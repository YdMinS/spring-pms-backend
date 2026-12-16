package com.pms.service.shipping;

import com.pms.domain.Carrier;
import com.pms.domain.CarrierRate;
import com.pms.domain.Platform;
import com.pms.domain.PlatformCarrierCode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link DeliveryChargeBook#missingReason} matches the empty branches of {@code costOn} (FEATURE_2612_01 R6). */
class DeliveryChargeBookTest {

    private final Carrier carrier = Carrier.builder().id(1L).name("CJ").isActive(true).build();

    private DeliveryChargeBook book() {
        return DeliveryChargeBook.of(
                List.of(PlatformCarrierCode.builder().id(1L).carrier(carrier).platform(Platform.COUPANG)
                        .deliveryCompanyCode("CJGLS").build()),
                List.of(CarrierRate.builder().id(1L).carrier(carrier).type("기본").cost(new BigDecimal("3000"))
                        .effectiveDate(LocalDate.of(2026, 10, 1)).isDefault(false).build()));
    }

    @Test
    void testMissingReasonSplitsTheThreeBranches() {
        DeliveryChargeBook book = book();
        LocalDate day = LocalDate.of(2026, 11, 2);

        assertThat(book.missingReason(Platform.COUPANG, null, day)).contains(UnknownAmountReason.CARRIER_UNKNOWN);
        assertThat(book.missingReason(null, "CJGLS", day)).contains(UnknownAmountReason.CARRIER_UNKNOWN);
        assertThat(book.missingReason(Platform.COUPANG, "HANJIN", day))
                .contains(UnknownAmountReason.CARRIER_NOT_REGISTERED);
        assertThat(book.missingReason(Platform.COUPANG, "CJGLS", LocalDate.of(2026, 9, 30)))
                .contains(UnknownAmountReason.NO_RATE_ON_DAY);

        assertThat(book.costOn(Platform.COUPANG, null, day)).isEmpty();
        assertThat(book.costOn(null, "CJGLS", day)).isEmpty();
        assertThat(book.costOn(Platform.COUPANG, "HANJIN", day)).isEmpty();
        assertThat(book.costOn(Platform.COUPANG, "CJGLS", LocalDate.of(2026, 9, 30))).isEmpty();
    }

    @Test
    void testMissingReasonEmptyWhenCostFound() {
        DeliveryChargeBook book = book();
        LocalDate day = LocalDate.of(2026, 10, 1);

        assertThat(book.costOn(Platform.COUPANG, " cjgls ", day)).hasValueSatisfying(
                cost -> assertThat(cost).isEqualByComparingTo("3000"));
        assertThat(book.missingReason(Platform.COUPANG, " cjgls ", day)).isEmpty();
    }

    private DeliveryChargeBook bookOf(CarrierRate... rates) {
        return DeliveryChargeBook.of(
                List.of(PlatformCarrierCode.builder().id(1L).carrier(carrier).platform(Platform.COUPANG)
                        .deliveryCompanyCode("CJGLS").build()),
                List.of(rates));
    }

    private CarrierRate rate(long id, LocalDate effectiveDate, boolean wholeMonth, String cost, boolean isDefault) {
        return CarrierRate.builder().id(id).carrier(carrier).type("기본").cost(new BigDecimal(cost))
                .effectiveDate(effectiveDate).wholeMonth(wholeMonth).isDefault(isDefault).build();
    }

    @Test
    void testWholeMonthRateAppliesFromFirstDay() {
        DeliveryChargeBook book = bookOf(
                rate(1L, LocalDate.of(2026, 10, 1), false, "3000", false),
                rate(2L, LocalDate.of(2026, 11, 12), true, "3500", false));

        assertThat(book.costOn(Platform.COUPANG, "CJGLS", LocalDate.of(2026, 11, 3))).hasValueSatisfying(
                cost -> assertThat(cost).isEqualByComparingTo("3500"));
        assertThat(book.costOn(Platform.COUPANG, "CJGLS", LocalDate.of(2026, 10, 31))).hasValueSatisfying(
                cost -> assertThat(cost).isEqualByComparingTo("3000"));
    }

    @Test
    void testLaterDayInSameMonthWinsOverWholeMonth() {
        DeliveryChargeBook book = bookOf(
                rate(1L, LocalDate.of(2026, 11, 12), true, "3500", false),
                rate(2L, LocalDate.of(2026, 11, 20), false, "3700", false));

        assertThat(book.costOn(Platform.COUPANG, "CJGLS", LocalDate.of(2026, 11, 25))).hasValueSatisfying(
                cost -> assertThat(cost).isEqualByComparingTo("3700"));
        assertThat(book.costOn(Platform.COUPANG, "CJGLS", LocalDate.of(2026, 11, 15))).hasValueSatisfying(
                cost -> assertThat(cost).isEqualByComparingTo("3500"));
        assertThat(book.costOn(Platform.COUPANG, "CJGLS", LocalDate.of(2026, 11, 5))).hasValueSatisfying(
                cost -> assertThat(cost).isEqualByComparingTo("3500"));
    }

    @Test
    void testSameAppliesFromPicksLaterEffectiveDate() {
        DeliveryChargeBook book = bookOf(
                rate(1L, LocalDate.of(2026, 12, 1), false, "3000", true),
                rate(2L, LocalDate.of(2026, 12, 12), true, "3200", false));

        assertThat(book.costOn(Platform.COUPANG, "CJGLS", LocalDate.of(2026, 12, 5))).hasValueSatisfying(
                cost -> assertThat(cost).isEqualByComparingTo("3200"));
    }
}
