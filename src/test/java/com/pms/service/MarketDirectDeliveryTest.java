package com.pms.service;

import com.pms.domain.ShipmentParcel;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@link MarketDirectDelivery} — automatic market-direct decision and placeholder guards (FEATURE_2612_02 R2 · R3). */
class MarketDirectDeliveryTest {

    @Test
    void testDirectOrderIdsMarksLaterAccounts() {
        Map<String, List<String>> invoices = new LinkedHashMap<>();
        invoices.put("100", List.of("555000111222"));
        invoices.put("200", List.of("555000111222"));
        invoices.put("300", List.of("555000111222"));
        invoices.put("400", List.of("5550-0011-1222"));
        Map<String, Long> accounts = Map.of("100", 1L, "200", 2L, "300", 1L, "400", 3L);

        assertThat(MarketDirectDelivery.directOrderIds(invoices, accounts)).containsExactly("200", "400");
    }

    @Test
    void testDirectOrderIdsSkipsOrdersWithoutAccount() {
        Map<String, List<String>> invoices = new LinkedHashMap<>();
        invoices.put("100", List.of("555000111222"));
        invoices.put("200", List.of("555000111222"));
        invoices.put("300", List.of("555000111222"));
        Map<String, Long> accounts = Map.of("200", 2L, "300", 3L);

        assertThat(MarketDirectDelivery.directOrderIds(invoices, accounts)).containsExactly("300");
    }

    @Test
    void testIsRealRepresentative() {
        ShipmentParcel real = ShipmentParcel.builder().representative(true).invoiceNumber("555000111222").build();
        ShipmentParcel placeholder = ShipmentParcel.builder().representative(true).invoiceNumber("777777777777").build();
        ShipmentParcel extra = ShipmentParcel.builder().representative(false).invoiceNumber("555000111222").build();

        assertThat(MarketDirectDelivery.isRealRepresentative(real)).isTrue();
        assertThat(MarketDirectDelivery.isRealRepresentative(placeholder)).isFalse();
        assertThat(MarketDirectDelivery.isRealRepresentative(extra)).isFalse();
    }

    @Test
    void testRequireRealInvoiceRejectsPlaceholderValues() {
        assertThatThrownBy(() -> MarketDirectDelivery.requireRealInvoice("777777777777", "CJGLS"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MarketDirectDelivery.PLACEHOLDER_INVOICE_MESSAGE);
        assertThatThrownBy(() -> MarketDirectDelivery.requireRealInvoice("555000111222", "DIRECT"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MarketDirectDelivery.DIRECT_CARRIER_MESSAGE);
        assertThatCode(() -> MarketDirectDelivery.requireRealInvoice("555000111222", "CJGLS"))
                .doesNotThrowAnyException();
    }
}
