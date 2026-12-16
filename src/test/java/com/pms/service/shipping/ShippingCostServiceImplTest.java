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
import com.pms.domain.ShipmentParcel;
import com.pms.dto.response.ShippingCostByChannelResponse;
import com.pms.dto.response.ShippingCostCounts;
import com.pms.dto.response.ShippingCostDateRow;
import com.pms.dto.response.ShippingCostUnknownRow;
import com.pms.repository.CarrierRateRepository;
import com.pms.repository.PlatformCarrierCodeRepository;
import com.pms.repository.ShipmentParcelRepository;
import com.pms.service.CarrierCodeService;
import com.pms.service.CarrierOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 「택배비 내역」 aggregation (FEATURE_2611_35 / 03 §6-2). All parcel times are UTC wall clock; days are KST.
 */
@ExtendWith(MockitoExtension.class)
class ShippingCostServiceImplTest {

    @Mock private ShipmentParcelRepository shipmentParcelRepository;
    @Mock private CarrierRateRepository carrierRateRepository;
    @Mock private PlatformCarrierCodeRepository platformCarrierCodeRepository;
    @Mock private CarrierCodeService carrierCodeService;
    @Mock private ShippingCostSettingService shippingCostSettingService;

    private ShippingCostServiceImpl service;

    private final Carrier carrier = Carrier.builder().id(1L).name("CJ").isActive(true).build();
    private final Seller sellerA = Seller.builder().id(1L).sellerName("A상사").build();
    private final Seller sellerB = Seller.builder().id(2L).sellerName("B상사").build();
    private final MarketplaceAccount account11 = MarketplaceAccount.builder()
            .id(11L).seller(sellerA).platform(Platform.COUPANG).accountAlias("본계정").build();
    private final MarketplaceAccount account21 = MarketplaceAccount.builder()
            .id(21L).seller(sellerB).platform(Platform.ELEVENST).accountAlias(null).build();

    @BeforeEach
    void setUp() {
        service = new ShippingCostServiceImpl(shipmentParcelRepository, carrierRateRepository,
                platformCarrierCodeRepository, new CarrierNameLookup(carrierCodeService), shippingCostSettingService);
        lenient().when(shippingCostSettingService.carrierVatRate()).thenReturn(new BigDecimal("0.1"));
    }

    private void givenCommon() {
        given(platformCarrierCodeRepository.findAllWithCarrier()).willReturn(List.of(
                PlatformCarrierCode.builder().id(1L).carrier(carrier).platform(Platform.COUPANG)
                        .deliveryCompanyCode("CJGLS").build()));
        given(carrierRateRepository.findAllWithCarrier()).willReturn(List.of(
                rate(1L, LocalDate.of(2026, 10, 1), "3000"),
                rate(2L, LocalDate.of(2026, 11, 3), "3200")));
        given(shipmentParcelRepository.findForShippingCost(any(), any(), any(), any())).willReturn(List.of(
                packed(1L, account11, LocalDateTime.of(2026, 11, 2, 10, 0), "CJGLS"),
                packed(2L, account11, LocalDateTime.of(2026, 11, 2, 15, 30), "CJGLS"),
                packed(3L, account11, LocalDateTime.of(2026, 11, 2, 1, 0), null),
                pending(4L, account21, LocalDateTime.of(2026, 11, 4, 1, 0))));
    }

    @Test
    void testByChannelSumsPackedAmountAndCountsUnknownAndUnpacked() {
        givenCommon();

        ShippingCostByChannelResponse response =
                service.byChannel(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        assertCounts(response.total(), 3, "6820", 1, 1);
        assertThat(response.sellers()).hasSize(2);

        ShippingCostByChannelResponse.SellerRow first = response.sellers().get(0);
        assertThat(first.sellerId()).isEqualTo(1L);
        assertThat(first.sellerName()).isEqualTo("A상사");
        assertCounts(first.counts(), 3, "6820", 1, 0);
        assertThat(first.channels()).hasSize(1);
        assertThat(first.channels().get(0).accountId()).isEqualTo(11L);
        assertThat(first.channels().get(0).platform()).isEqualTo("COUPANG");
        assertThat(first.channels().get(0).accountAlias()).isEqualTo("본계정");
        assertCounts(first.channels().get(0).counts(), 3, "6820", 1, 0);

        ShippingCostByChannelResponse.SellerRow second = response.sellers().get(1);
        assertThat(second.sellerId()).isEqualTo(2L);
        assertThat(second.sellerName()).isEqualTo("B상사");
        assertCounts(second.counts(), 0, "0", 0, 1);
        assertThat(second.channels()).hasSize(1);
        assertThat(second.channels().get(0).accountId()).isEqualTo(21L);
        assertThat(second.channels().get(0).platform()).isEqualTo("ELEVENST");
        assertThat(second.channels().get(0).accountAlias()).isNull();
        assertCounts(second.channels().get(0).counts(), 0, "0", 0, 1);
    }

    /** FEATURE_2612_10 D9: 「택배비에 부가세 10% 더하기」 off = the registered cost as is. */
    @Test
    void testCarrierVatOffUsesRegisteredCost() {
        givenCommon();
        given(shippingCostSettingService.carrierVatRate()).willReturn(BigDecimal.ZERO);

        ShippingCostByChannelResponse response =
                service.byChannel(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        assertCounts(response.total(), 3, "6200", 1, 1);
    }

    @Test
    void testQueryBoundsAreKstMidnightsInUtc() {
        givenCommon();

        service.byChannel(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        verify(shipmentParcelRepository).findForShippingCost(ParcelStatus.PACKED, ParcelStatus.PENDING,
                LocalDateTime.of(2026, 10, 31, 15, 0), LocalDateTime.of(2026, 11, 30, 15, 0));
    }

    @Test
    void testByDateDayRowsUseKstDates() {
        givenCommon();

        List<ShippingCostDateRow> rows = service.byDate(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 4),
                ShippingCostUnit.DAY, null, null);

        assertThat(rows).extracting(ShippingCostDateRow::period)
                .containsExactly("2026-11-01", "2026-11-02", "2026-11-03", "2026-11-04");
        assertCounts(rows.get(0).counts(), 0, "0", 0, 0);
        assertCounts(rows.get(1).counts(), 2, "3300", 1, 0);
        assertCounts(rows.get(2).counts(), 1, "3520", 0, 0);
        assertCounts(rows.get(3).counts(), 0, "0", 0, 1);
    }

    @Test
    void testByDateMonthRowsCoverEveryMonthOfPeriod() {
        givenCommon();

        List<ShippingCostDateRow> rows = service.byDate(LocalDate.of(2026, 10, 15), LocalDate.of(2026, 11, 30),
                ShippingCostUnit.MONTH, null, null);

        assertThat(rows).extracting(ShippingCostDateRow::period).containsExactly("2026-10", "2026-11");
        assertCounts(rows.get(0).counts(), 0, "0", 0, 0);
        assertCounts(rows.get(1).counts(), 3, "6820", 1, 1);
    }

    @Test
    void testByDateFiltersSeller() {
        givenCommon();

        List<ShippingCostDateRow> rows = service.byDate(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 4),
                ShippingCostUnit.DAY, 2L, null);

        assertThat(rows).extracting(ShippingCostDateRow::period)
                .containsExactly("2026-11-01", "2026-11-02", "2026-11-03", "2026-11-04");
        assertCounts(rows.get(0).counts(), 0, "0", 0, 0);
        assertCounts(rows.get(1).counts(), 0, "0", 0, 0);
        assertCounts(rows.get(2).counts(), 0, "0", 0, 0);
        assertCounts(rows.get(3).counts(), 0, "0", 0, 1);
    }

    @Test
    void testFromAfterToIsRejected() {
        assertThatThrownBy(() -> service.byChannel(LocalDate.of(2026, 11, 5), LocalDate.of(2026, 11, 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("조회 시작일이 종료일보다 늦습니다");

        verifyNoInteractions(shipmentParcelRepository, carrierRateRepository, platformCarrierCodeRepository);
    }

    @Test
    void testCombinedParcelsCountOnce() {
        // FEATURE_2612_02 D9: two rows closed together for one real box pay one delivery.
        given(platformCarrierCodeRepository.findAllWithCarrier()).willReturn(List.of(
                PlatformCarrierCode.builder().id(1L).carrier(carrier).platform(Platform.COUPANG)
                        .deliveryCompanyCode("CJGLS").build()));
        given(carrierRateRepository.findAllWithCarrier()).willReturn(List.of(
                rate(1L, LocalDate.of(2026, 10, 1), "3000"),
                rate(2L, LocalDate.of(2026, 11, 3), "3200")));
        LocalDateTime packedAt = LocalDateTime.of(2026, 11, 2, 10, 0);
        given(shipmentParcelRepository.findForShippingCost(any(), any(), any(), any())).willReturn(List.of(
                packed(10L, account11, packedAt, "CJGLS").toBuilder().invoiceNumber("555000111222").build(),
                packed(11L, account11, packedAt, "CJGLS").toBuilder().invoiceNumber("555000111222").build()));

        ShippingCostByChannelResponse response =
                service.byChannel(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        assertCounts(response.total(), 1, "3300", 0, 0);
    }

    // ── 「금액 모름」 list (FEATURE_2612_01 / 02 §6-2) ─────────────────────────────

    private void givenUnknownBook() {
        given(platformCarrierCodeRepository.findAllWithCarrier()).willReturn(List.of(
                PlatformCarrierCode.builder().id(1L).carrier(carrier).platform(Platform.COUPANG)
                        .deliveryCompanyCode("CJGLS").build()));
        given(carrierRateRepository.findAllWithCarrier()).willReturn(List.of(
                rate(1L, LocalDate.of(2026, 10, 1), "3000")));
    }

    private void givenUnknown() {
        givenUnknownBook();
        given(shipmentParcelRepository.findForShippingCost(any(), any(), any(), any())).willReturn(List.of(
                unknown(1L, account11, LocalDateTime.of(2026, 11, 2, 10, 0), "CJGLS", false),
                unknown(3L, account11, LocalDateTime.of(2026, 11, 2, 1, 0), null, false),
                unknown(5L, account11, LocalDateTime.of(2026, 11, 5, 1, 0), "HANJIN", false),
                unknown(6L, account11, LocalDateTime.of(2026, 9, 20, 1, 0), "CJGLS", false),
                unknown(7L, account21, LocalDateTime.of(2026, 11, 6, 1, 0), "CJGLS", true),
                pending(4L, account21, LocalDateTime.of(2026, 11, 4, 1, 0))));
        given(carrierCodeService.findOptions(Platform.COUPANG)).willReturn(List.of(
                new CarrierOption("CJGLS", "CJ대한통운", true),
                new CarrierOption("HANJIN", "한진택배", false)));
        given(carrierCodeService.findOptions(Platform.ELEVENST)).willReturn(List.of());
    }

    @Test
    void testUnknownAmountsListsReasonsInPackedDateOrder() {
        givenUnknown();

        List<ShippingCostUnknownRow> rows =
                service.unknownAmounts(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 30), null, null);

        assertThat(rows).extracting(ShippingCostUnknownRow::parcelId).containsExactly(6L, 3L, 5L, 7L);

        ShippingCostUnknownRow u6 = rows.get(0);
        assertThat(u6.packedDate()).isEqualTo("2026-09-20");
        assertThat(u6.reason()).isEqualTo("NO_RATE_ON_DAY");
        assertThat(u6.reasonText()).isEqualTo("그 날짜 단가 없음 — 택배비 설정에서 2026-09-20 이전 단가를 넣으세요");
        assertThat(u6.carrierName()).isEqualTo("CJ대한통운");
        assertThat(u6.carrierPickable()).isFalse();
        assertThat(u6.sellerName()).isEqualTo("A상사");
        assertThat(u6.platform()).isEqualTo("COUPANG");
        assertThat(u6.accountAlias()).isEqualTo("본계정");
        assertThat(u6.externalOrderId()).isEqualTo("ORD-6");
        assertThat(u6.invoiceNumber()).isEqualTo("INV-6");

        ShippingCostUnknownRow u3 = rows.get(1);
        assertThat(u3.packedDate()).isEqualTo("2026-11-02");
        assertThat(u3.reason()).isEqualTo("CARRIER_UNKNOWN");
        assertThat(u3.reasonText()).isEqualTo("택배사 모름");
        assertThat(u3.carrierName()).isNull();
        assertThat(u3.carrierPickable()).isTrue();

        ShippingCostUnknownRow u5 = rows.get(2);
        assertThat(u5.packedDate()).isEqualTo("2026-11-05");
        assertThat(u5.reason()).isEqualTo("CARRIER_NOT_REGISTERED");
        assertThat(u5.reasonText()).isEqualTo("등록 안 된 택배사 — 한진택배 · 택배사 관리에 등록하세요");
        assertThat(u5.carrierName()).isEqualTo("한진택배");
        assertThat(u5.carrierPickable()).isFalse();

        ShippingCostUnknownRow u7 = rows.get(3);
        assertThat(u7.packedDate()).isEqualTo("2026-11-06");
        assertThat(u7.reason()).isEqualTo("CARRIER_NOT_REGISTERED");
        assertThat(u7.reasonText()).isEqualTo("등록 안 된 택배사 — CJGLS · 택배사 관리에 등록하세요");
        assertThat(u7.carrierName()).isNull();
        assertThat(u7.carrierPickable()).isTrue();
        assertThat(u7.sellerName()).isEqualTo("B상사");
        assertThat(u7.platform()).isEqualTo("ELEVENST");
        assertThat(u7.accountAlias()).isNull();

        verify(carrierCodeService, times(1)).findOptions(Platform.COUPANG);
        verify(carrierCodeService, times(1)).findOptions(Platform.ELEVENST);
    }

    @Test
    void testUnknownAmountsMatchUnknownCount() {
        givenUnknown();

        List<ShippingCostUnknownRow> rows =
                service.unknownAmounts(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 30), null, null);
        ShippingCostByChannelResponse response =
                service.byChannel(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 30));

        assertThat(rows).hasSize(4);
        assertThat(response.total().unknownAmountCount()).isEqualTo(4);
    }

    @Test
    void testUnknownAmountsSkipRowsClosedTogetherLikeTheCount() {
        // R15: two rows closed together for one box — only the cost carrier (id 8) is listed and counted.
        givenUnknownBook();
        LocalDateTime packedAt = LocalDateTime.of(2026, 11, 7, 1, 0);
        given(shipmentParcelRepository.findForShippingCost(any(), any(), any(), any())).willReturn(List.of(
                unknown(8L, account11, packedAt, null, false).toBuilder().invoiceNumber("555000111222").build(),
                unknown(9L, account11, packedAt, null, false).toBuilder().invoiceNumber("555000111222").build()));

        List<ShippingCostUnknownRow> rows =
                service.unknownAmounts(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), null, null);
        ShippingCostByChannelResponse response =
                service.byChannel(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        assertThat(rows).extracting(ShippingCostUnknownRow::parcelId).containsExactly(8L);
        assertThat(rows.get(0).reason()).isEqualTo("CARRIER_UNKNOWN");
        assertThat(response.total().unknownAmountCount()).isEqualTo(1);
        verifyNoInteractions(carrierCodeService);
    }

    @Test
    void testUnknownAmountsFiltersSellerAndAccount() {
        givenUnknown();

        List<ShippingCostUnknownRow> bySeller =
                service.unknownAmounts(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 30), 2L, null);
        List<ShippingCostUnknownRow> byAccount =
                service.unknownAmounts(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 30), null, 11L);

        assertThat(bySeller).extracting(ShippingCostUnknownRow::parcelId).containsExactly(7L);
        assertThat(byAccount).extracting(ShippingCostUnknownRow::parcelId).containsExactly(6L, 3L, 5L);
    }

    // ── fixtures ────────────────────────────────────────────────────────────

    private CarrierRate rate(Long id, LocalDate effectiveDate, String cost) {
        return CarrierRate.builder().id(id).carrier(carrier).type("기본").cost(new BigDecimal(cost))
                .effectiveDate(effectiveDate).isDefault(false).build();
    }

    private static OrderShipment shipment(MarketplaceAccount account) {
        Order order = Order.builder().marketplaceAccount(account).platform(account.getPlatform()).build();
        return OrderShipment.builder().order(order).build();
    }

    private static ShipmentParcel packed(Long id, MarketplaceAccount account, LocalDateTime packedAt,
                                         String carrierCode) {
        return ShipmentParcel.builder().id(id).orderShipment(shipment(account)).status(ParcelStatus.PACKED)
                .packedAt(packedAt).carrierCode(carrierCode).build();
    }

    private static ShipmentParcel unknown(Long id, MarketplaceAccount account, LocalDateTime packedAt,
                                          String carrierCode, boolean pickedByHand) {
        Order order = Order.builder().marketplaceAccount(account).platform(account.getPlatform())
                .externalOrderId("ORD-" + id).build();
        return ShipmentParcel.builder().id(id).orderShipment(OrderShipment.builder().order(order).build())
                .status(ParcelStatus.PACKED).packedAt(packedAt).invoiceNumber("INV-" + id).carrierCode(carrierCode)
                .carrierPickedByHand(pickedByHand).build();
    }

    private static ShipmentParcel pending(Long id, MarketplaceAccount account, LocalDateTime createdAt) {
        ShipmentParcel parcel = ShipmentParcel.builder().id(id).orderShipment(shipment(account))
                .status(ParcelStatus.PENDING).build();
        ReflectionTestUtils.setField(parcel, "createdAt", createdAt);
        return parcel;
    }

    private static void assertCounts(ShippingCostCounts counts, int packed, String amount, int unknown, int unpacked) {
        assertThat(counts.packedCount()).isEqualTo(packed);
        assertThat(counts.amount()).isEqualByComparingTo(amount);
        assertThat(counts.unknownAmountCount()).isEqualTo(unknown);
        assertThat(counts.unpackedCount()).isEqualTo(unpacked);
    }
}
