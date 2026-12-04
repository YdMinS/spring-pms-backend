package com.pms.service.alert;

import com.pms.domain.AlertType;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterUnitShortage;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.Platform;
import com.pms.domain.Product;
import com.pms.domain.Seller;
import com.pms.dto.response.AlertFeedItemResponse;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.service.masterstock.MasterShortageReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

/**
 * StockShortageAlerts — unshipped shortage records grouped into one alert row per order (FEATURE_2612_03 / D52 · D53 · R20).
 */
@ExtendWith(MockitoExtension.class)
class StockShortageAlertsTest {

    private static final LocalDateTime ORDERED_AT = LocalDateTime.of(2026, 12, 5, 10, 0);

    @Mock private MasterShortageReader masterShortageReader;

    @InjectMocks private StockShortageAlerts stockShortageAlerts;

    private final Order order = order(1L, "O-1", ORDERED_AT);
    private final OrderLine line7 = line(7L, order, "생수 묶음");
    private final OrderLine line8 = line(8L, order, "컵 세트");
    private final Product water = product(10L, "생수");
    private final Product cup = product(20L, "컵");

    @Test
    void testRowsGroupByOrderAndOpenSmallestLine() {
        given(masterShortageReader.unshipped()).willReturn(List.of(
                shortage(line8, cup, 1), shortage(line7, water, 2)));

        List<AlertFeedItemResponse> rows = stockShortageAlerts.rows();

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.alertType()).isEqualTo(AlertType.STOCK_SHORTAGE);
            assertThat(row.refId()).isEqualTo(7L);
            assertThat(row.externalOrderId()).isEqualTo("O-1");
            assertThat(row.platform()).isEqualTo("COUPANG");
            assertThat(row.sellerName()).isEqualTo("셀러A");
            assertThat(row.itemName()).isEqualTo("생수 묶음");
            assertThat(row.itemCount()).isNull();
            assertThat(row.detail()).isEqualTo("생수 2개 · 컵 1개");
            assertThat(row.occurredAt()).isEqualTo(ORDERED_AT);
            assertThat(row.claimType()).isNull();
        });
    }

    @Test
    void testRowsSumSameProductInOneOrder() {
        given(masterShortageReader.unshipped()).willReturn(List.of(
                shortage(line7, water, 2), shortage(line8, water, 3)));

        List<AlertFeedItemResponse> rows = stockShortageAlerts.rows();

        assertThat(rows).singleElement()
                .extracting(AlertFeedItemResponse::detail).isEqualTo("생수 5개");
    }

    @Test
    void testRowsSkipOrderWithoutOrderedAt() {
        Order undated = order(2L, "O-2", null);
        OrderLine line9 = line(9L, undated, "생수 낱개");
        given(masterShortageReader.unshipped()).willReturn(List.of(
                shortage(line9, water, 1), shortage(line7, water, 2)));

        List<AlertFeedItemResponse> rows = stockShortageAlerts.rows();

        assertThat(rows).singleElement()
                .extracting(AlertFeedItemResponse::externalOrderId).isEqualTo("O-1");
    }

    @Test
    void testRowsTruncateDetailAt200() {
        Product longName = product(10L, "가".repeat(300));
        given(masterShortageReader.unshipped()).willReturn(List.of(shortage(line7, longName, 1)));

        List<AlertFeedItemResponse> rows = stockShortageAlerts.rows();

        assertThat(rows).singleElement()
                .satisfies(row -> assertThat(row.detail()).hasSize(200));
    }

    // ------------------------------------------------------------- fixtures

    private static Order order(Long id, String externalOrderId, LocalDateTime orderedAt) {
        MarketplaceAccount account = MarketplaceAccountFixture.coupangStubBuilder()
                .seller(Seller.builder().sellerName("셀러A").build())
                .build();
        return Order.builder()
                .id(id)
                .marketplaceAccount(account)
                .platform(Platform.COUPANG)
                .externalOrderId(externalOrderId)
                .orderedAt(orderedAt)
                .build();
    }

    private static OrderLine line(Long id, Order order, String itemName) {
        return OrderLine.builder().id(id).order(order).itemName(itemName).build();
    }

    private static Product product(Long id, String name) {
        return Product.builder().id(id).productName(name).build();
    }

    private static MasterUnitShortage shortage(OrderLine line, Product product, int shortUnits) {
        return MasterUnitShortage.builder().orderLine(line).product(product).shortUnits(shortUnits).build();
    }
}
