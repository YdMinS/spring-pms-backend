package com.pms.service.shipping;

import com.pms.domain.Carrier;
import com.pms.domain.CarrierRate;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Order;
import com.pms.domain.OrderShipment;
import com.pms.domain.ParcelStatus;
import com.pms.domain.Platform;
import com.pms.domain.PlatformCarrierCode;
import com.pms.domain.Seller;
import com.pms.domain.SellerShippingPayer;
import com.pms.domain.ShipmentParcel;
import com.pms.repository.CarrierRateRepository;
import com.pms.repository.PlatformCarrierCodeRepository;
import com.pms.repository.SellerShippingPayerRepository;
import com.pms.repository.ShipmentParcelRepository;
import com.pms.service.CarrierCodeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Shipping debts of 「사업자 간 채무」 (FEATURE_2612_10 / 02 §6-2). Parcel times are UTC wall clock; days are KST.
 */
@ExtendWith(MockitoExtension.class)
class ShippingDebtCalculatorTest {

    private static final LocalDateTime PACKED_AT = LocalDateTime.of(2026, 12, 5, 1, 0);

    @Mock private ShipmentParcelRepository shipmentParcelRepository;
    @Mock private CarrierRateRepository carrierRateRepository;
    @Mock private PlatformCarrierCodeRepository platformCarrierCodeRepository;
    @Mock private SellerShippingPayerRepository sellerShippingPayerRepository;
    @Mock private ShippingCostSettingService shippingCostSettingService;
    @Mock private CarrierCodeService carrierCodeService;

    private ShippingDebtCalculator calculator;

    private final Carrier carrier = Carrier.builder().id(1L).name("CJ").isActive(true).build();
    private final Seller hong = Seller.builder().id(1L).sellerName("홍길동").build();
    private final Seller kim = Seller.builder().id(2L).sellerName("김철수").build();
    private final Seller payer = Seller.builder().id(3L).sellerName("넌세르미").build();
    private final Seller park = Seller.builder().id(4L).sellerName("박영희").build();
    private final Map<Long, MarketplaceAccount> accounts = Map.of(
            1L, account(11L, hong),
            2L, account(12L, kim),
            3L, account(13L, payer),
            4L, account(14L, park));

    private final List<SellerShippingPayer> history = new ArrayList<>();

    @BeforeEach
    void setUp() {
        calculator = new ShippingDebtCalculator(shipmentParcelRepository, carrierRateRepository,
                platformCarrierCodeRepository, sellerShippingPayerRepository, shippingCostSettingService,
                new CarrierNameLookup(carrierCodeService));
        history.add(designation(hong, LocalDate.of(2026, 11, 1), payer));
        history.add(designation(kim, LocalDate.of(2026, 12, 1), payer));
        history.add(designation(park, LocalDate.of(2026, 12, 1), null));
        lenient().when(sellerShippingPayerRepository.findAllWithSellers()).thenReturn(history);
        lenient().when(platformCarrierCodeRepository.findAllWithCarrier()).thenReturn(List.of(
                PlatformCarrierCode.builder().id(1L).carrier(carrier).platform(Platform.COUPANG)
                        .deliveryCompanyCode("CJGLS").build()));
        lenient().when(carrierRateRepository.findAllWithCarrier()).thenReturn(List.of(
                CarrierRate.builder().id(1L).carrier(carrier).type("기본").cost(new BigDecimal("3001"))
                        .effectiveDate(LocalDate.of(2026, 11, 1)).isDefault(false).wholeMonth(false).build()));
        lenient().when(shippingCostSettingService.carrierVatRate()).thenReturn(new BigDecimal("0.1"));
        lenient().when(shippingCostSettingService.boxVatRate()).thenReturn(BigDecimal.ZERO);
    }

    private void givenRows(ShipmentParcel... rows) {
        lenient().when(shipmentParcelRepository.findForShippingCost(any(), any(), any(), any()))
                .thenReturn(List.of(rows));
    }

    @Test
    void testSoloBoxOwesWholeCharge() {
        givenRows(row(101L, 1L, "INV-101", PACKED_AT, "300"));

        List<ShippingDebtShare> shares = calculator.shares();

        assertThat(shares).hasSize(1);
        ShippingDebtShare share = shares.get(0);
        assertThat(share.debtor().getId()).isEqualTo(1L);
        assertThat(share.creditor().getId()).isEqualTo(3L);
        assertThat(share.packedOn()).isEqualTo(LocalDate.of(2026, 12, 5));
        assertThat(share.parcelId()).isEqualTo(101L);
        assertThat(share.orderNumbers()).containsExactly("O-101");
        assertThat(share.carrierName()).isEqualTo("CJ대한통운");
        assertThat(share.invoiceNumber()).isEqualTo("INV-101");
        assertThat(share.deliveryCharge()).isEqualByComparingTo("3301");
        assertThat(share.boxCharge()).isEqualByComparingTo("300");
        assertThat(share.sellerCount()).isEqualTo(1);
    }

    @Test
    void testCombinedBoxRoundsDebtorSharesUp() {
        givenRows(row(201L, 1L, "INV-200", PACKED_AT, "300"),
                row(202L, 2L, "INV-200", PACKED_AT, "0"),
                row(203L, 3L, "INV-200", PACKED_AT, "0"));

        List<ShippingDebtShare> shares = calculator.shares();

        assertThat(shares).hasSize(2);
        assertThat(shares).extracting(share -> share.debtor().getId()).containsExactly(1L, 2L);
        assertThat(shares).allSatisfy(share -> {
            assertThat(share.creditor().getId()).isEqualTo(3L);
            assertThat(share.deliveryCharge()).isEqualByComparingTo("1101");
            assertThat(share.boxCharge()).isEqualByComparingTo("100");
            assertThat(share.sellerCount()).isEqualTo(3);
            assertThat(share.parcelId()).isEqualTo(201L);
        });
    }

    @Test
    void testDebtorsOnlyBoxSumsAboveBoxCharge() {
        givenRows(row(301L, 1L, "INV-301", PACKED_AT, "300"),
                row(302L, 2L, "INV-301", PACKED_AT, "0"));

        List<ShippingDebtShare> shares = calculator.shares();

        assertThat(shares).hasSize(2);
        assertThat(shares).allSatisfy(share -> {
            assertThat(share.deliveryCharge()).isEqualByComparingTo("1651");
            assertThat(share.boxCharge()).isEqualByComparingTo("150");
            assertThat(share.sellerCount()).isEqualTo(2);
        });
    }

    @Test
    void testSameSellerTwoOrdersIsOneShare() {
        givenRows(withOrderNumber(row(401L, 1L, "INV-401", PACKED_AT, "300"), "O-402"),
                withOrderNumber(row(402L, 1L, "INV-401", PACKED_AT, "0"), "O-401"),
                row(403L, 2L, "INV-401", PACKED_AT, "0"));

        List<ShippingDebtShare> shares = calculator.shares();

        assertThat(shares).hasSize(2);
        ShippingDebtShare hongShare = shares.get(0);
        assertThat(hongShare.debtor().getId()).isEqualTo(1L);
        assertThat(hongShare.orderNumbers()).containsExactly("O-401", "O-402");
        assertThat(hongShare.deliveryCharge()).isEqualByComparingTo("1651");
        assertThat(hongShare.sellerCount()).isEqualTo(2);
    }

    @Test
    void testUnknownCarrierKeepsBoxCharge() {
        givenRows(row(501L, 1L, "INV-501", PACKED_AT, "300").toBuilder()
                .carrierCode(null).carrierName(null).build());

        List<ShippingDebtShare> shares = calculator.shares();

        assertThat(shares).hasSize(1);
        assertThat(shares.get(0).deliveryCharge()).isNull();
        assertThat(shares.get(0).boxCharge()).isEqualByComparingTo("300");
        assertThat(shares.get(0).carrierName()).isNull();
    }

    @Test
    void testSelfPaidAndPayerOwnBoxesAreNotDebts() {
        givenRows(row(601L, 4L, "INV-601", PACKED_AT, "300"),
                row(602L, 3L, "INV-602", PACKED_AT, "300"));

        assertThat(calculator.shares()).isEmpty();
    }

    @Test
    void testMonthPicksLatestStartOnOrBefore() {
        history.add(designation(hong, LocalDate.of(2026, 12, 1), null));
        givenRows(row(701L, 1L, "INV-701", LocalDateTime.of(2026, 11, 20, 1, 0), "300"),
                row(702L, 1L, "INV-702", LocalDateTime.of(2026, 12, 3, 1, 0), "300"));

        List<ShippingDebtShare> shares = calculator.shares();

        assertThat(shares).hasSize(1);
        assertThat(shares.get(0).parcelId()).isEqualTo(701L);
    }

    @Test
    void testKstDayDecidesTheMonth() {
        givenRows(row(801L, 2L, "INV-801", LocalDateTime.of(2026, 11, 30, 15, 30), "300"));

        List<ShippingDebtShare> shares = calculator.shares();

        assertThat(shares).hasSize(1);
        assertThat(shares.get(0).packedOn()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(shares.get(0).month()).isEqualTo(YearMonth.of(2026, 12));
        assertThat(shares.get(0).debtor().getId()).isEqualTo(2L);
        assertThat(shares.get(0).creditor().getId()).isEqualTo(3L);
    }

    @Test
    void testVatSwitchesApplyPerBox() {
        lenient().when(shippingCostSettingService.carrierVatRate()).thenReturn(BigDecimal.ZERO);
        lenient().when(shippingCostSettingService.boxVatRate()).thenReturn(new BigDecimal("0.1"));
        givenRows(row(101L, 1L, "INV-101", PACKED_AT, "300"));

        List<ShippingDebtShare> shares = calculator.shares();

        assertThat(shares.get(0).deliveryCharge()).isEqualByComparingTo("3001");
        assertThat(shares.get(0).boxCharge()).isEqualByComparingTo("330");
    }

    @Test
    void testNoDesignationReadsNoParcels() {
        history.clear();
        history.add(designation(park, LocalDate.of(2026, 12, 1), null));

        assertThat(calculator.shares()).isEmpty();
        verify(shipmentParcelRepository, never()).findForShippingCost(any(), any(), any(), any());
    }

    @Test
    void testReadRangeStartsAtEarliestDesignatedMonth() {
        givenRows();

        calculator.shares();

        verify(shipmentParcelRepository, times(1)).findForShippingCost(eq(ParcelStatus.PACKED),
                eq(ParcelStatus.PENDING), eq(LocalDateTime.of(2026, 10, 31, 15, 0)), any());
    }

    // --- fixtures ---

    private static MarketplaceAccount account(Long id, Seller seller) {
        return MarketplaceAccount.builder().id(id).seller(seller).platform(Platform.COUPANG).build();
    }

    private static SellerShippingPayer designation(Seller seller, LocalDate startMonth, Seller payerSeller) {
        return SellerShippingPayer.builder().seller(seller).startMonth(startMonth).payerSeller(payerSeller).build();
    }

    private ShipmentParcel row(Long id, Long sellerId, String invoice, LocalDateTime packedAt, String boxCost) {
        Order order = Order.builder().marketplaceAccount(accounts.get(sellerId)).platform(Platform.COUPANG)
                .externalOrderId("O-" + id).build();
        return ShipmentParcel.builder().id(id).orderShipment(OrderShipment.builder().order(order).build())
                .status(ParcelStatus.PACKED).invoiceNumber(invoice).packedAt(packedAt)
                .carrierCode("CJGLS").carrierName("CJ대한통운").actualBoxCost(new BigDecimal(boxCost)).build();
    }

    private static ShipmentParcel withOrderNumber(ShipmentParcel row, String orderNumber) {
        OrderShipment shipment = row.getOrderShipment();
        return row.toBuilder().orderShipment(shipment.toBuilder()
                .order(shipment.getOrder().toBuilder().externalOrderId(orderNumber).build()).build()).build();
    }
}
