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
}
