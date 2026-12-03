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
import com.pms.repository.CarrierRateRepository;
import com.pms.repository.PlatformCarrierCodeRepository;
import com.pms.repository.ShipmentParcelRepository;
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
                platformCarrierCodeRepository, new BigDecimal("0.1"));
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
