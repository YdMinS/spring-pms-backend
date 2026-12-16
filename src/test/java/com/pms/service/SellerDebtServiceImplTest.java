package com.pms.service;

import com.pms.domain.Seller;
import com.pms.domain.SellerSettlement;
import com.pms.dto.response.SellerDebtEntryView;
import com.pms.dto.response.SellerDebtPairView;
import com.pms.dto.response.ShippingDebtBoxView;
import com.pms.repository.ProductRepository;
import com.pms.repository.PurchaseRecordRepository;
import com.pms.repository.SellerDebtRepository;
import com.pms.repository.SellerRepository;
import com.pms.repository.SellerSettlementRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.cost.CostPropagationService;
import com.pms.service.price.PriceHistoryRecorder;
import com.pms.service.shipping.ShippingDebtCalculator;
import com.pms.service.shipping.ShippingDebtShare;
import com.pms.service.stock.BasePriceFillService;
import com.pms.service.stock.CorrectionRecordPricer;
import com.pms.service.stock.LotLedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Shipping debts on 「사업자 간 채무」 pairs and entries (FEATURE_2612_10 / 02 §6-2 · D12 · R10 · R11).
 */
@ExtendWith(MockitoExtension.class)
class SellerDebtServiceImplTest {

    @Mock private SellerDebtRepository sellerDebtRepository;
    @Mock private SellerSettlementRepository sellerSettlementRepository;
    @Mock private SellerRepository sellerRepository;
    @Mock private PurchaseRecordRepository purchaseRecordRepository;
    @Mock private StockMovementRepository stockMovementRepository;
    @Mock private ProductRepository productRepository;
    @Mock private CostPropagationService costPropagationService;
    @Mock private PriceHistoryRecorder priceHistoryRecorder;
    @Mock private LotLedgerService lotLedgerService;
    @Mock private BasePriceFillService basePriceFillService;
    @Mock private CorrectionRecordPricer correctionRecordPricer;
    @Mock private ShippingDebtCalculator shippingDebtCalculator;

    @InjectMocks private SellerDebtServiceImpl service;

    private final Seller hong = Seller.builder().id(1L).sellerName("홍길동").build();
    private final Seller kim = Seller.builder().id(2L).sellerName("김철수").build();
    private final Seller payer = Seller.builder().id(3L).sellerName("넌세르미").build();

    @BeforeEach
    void setUp() {
        lenient().when(sellerDebtRepository.findAllWithSellers()).thenReturn(List.of());
        lenient().when(sellerSettlementRepository.findAllWithSellers()).thenReturn(List.of());
    }

    private ShippingDebtShare share(Seller debtor, Seller creditor, LocalDate packedOn, long parcelId,
                                    String deliveryCharge, String boxCharge, int sellerCount) {
        return new ShippingDebtShare(debtor, creditor, packedOn, parcelId, List.of("O-" + parcelId), "CJ대한통운",
                "INV-" + parcelId, deliveryCharge == null ? null : new BigDecimal(deliveryCharge),
                new BigDecimal(boxCharge), sellerCount);
    }

    private List<ShippingDebtShare> firstShares() {
        return List.of(
                share(hong, payer, LocalDate.of(2026, 12, 5), 101L, "3301", "300", 1),
                share(hong, payer, LocalDate.of(2026, 12, 9), 201L, "1101", "100", 3),
                share(hong, payer, LocalDate.of(2026, 12, 10), 501L, null, "300", 1));
    }

    @Test
    void testPairsAddShippingSharesAndCountUnknown() {
        when(shippingDebtCalculator.shares()).thenReturn(firstShares());

        List<SellerDebtPairView> pairs = service.pairs();

        assertThat(pairs).hasSize(1);
        SellerDebtPairView pair = pairs.get(0);
        assertThat(pair.sellerAId()).isEqualTo(1L);
        assertThat(pair.sellerBId()).isEqualTo(3L);
        assertThat(pair.debtorId()).isEqualTo(1L);
        assertThat(pair.balance()).isEqualByComparingTo("5102");
        assertThat(pair.unknownCount()).isZero();
        assertThat(pair.shippingUnknownCount()).isEqualTo(1);
    }

    @Test
    void testPairsListShippingUnknownOnlyPair() {
        when(shippingDebtCalculator.shares()).thenReturn(List.of(
                share(kim, payer, LocalDate.of(2026, 12, 7), 502L, null, "0", 1)));

        List<SellerDebtPairView> pairs = service.pairs();

        assertThat(pairs).hasSize(1);
        assertThat(pairs.get(0).debtorId()).isNull();
        assertThat(pairs.get(0).balance()).isEqualByComparingTo("0");
        assertThat(pairs.get(0).shippingUnknownCount()).isEqualTo(1);
    }

    @Test
    void testPairsNetShippingAgainstSettlement() {
        when(shippingDebtCalculator.shares()).thenReturn(firstShares());
        when(sellerSettlementRepository.findAllWithSellers()).thenReturn(List.of(SellerSettlement.builder()
                .id(5L).payer(hong).receiver(payer).settledOn(LocalDate.of(2026, 12, 9))
                .amount(new BigDecimal("5000")).build()));

        List<SellerDebtPairView> pairs = service.pairs();

        assertThat(pairs.get(0).debtorId()).isEqualTo(1L);
        assertThat(pairs.get(0).balance()).isEqualByComparingTo("102");
    }

    @Test
    void testEntriesGroupShippingByDebtorAndMonth() {
        when(sellerDebtRepository.findBetween(1L, 3L)).thenReturn(List.of());
        when(sellerSettlementRepository.findBetween(1L, 3L)).thenReturn(List.of());
        when(shippingDebtCalculator.shares()).thenReturn(List.of(
                share(hong, payer, LocalDate.of(2026, 12, 5), 101L, "3301", "300", 1),
                share(hong, payer, LocalDate.of(2026, 12, 9), 201L, "1101", "100", 3),
                share(hong, payer, LocalDate.of(2026, 11, 20), 701L, "3301", "300", 1),
                share(kim, payer, LocalDate.of(2026, 12, 7), 202L, "1101", "100", 3)));

        List<SellerDebtEntryView> entries = service.entries(1L, 3L);

        assertThat(entries).hasSize(2);
        SellerDebtEntryView december = entries.get(0);
        assertThat(december.kind()).isEqualTo("SHIPPING");
        assertThat(december.id()).isNull();
        assertThat(december.date()).isEqualTo(LocalDate.of(2026, 12, 9));
        assertThat(december.month()).isEqualTo("2026-12");
        assertThat(december.fromSellerId()).isEqualTo(1L);
        assertThat(december.toSellerId()).isEqualTo(3L);
        assertThat(december.amount()).isEqualByComparingTo("4802");
        assertThat(december.soloBoxCount()).isEqualTo(1);
        assertThat(december.combinedBoxCount()).isEqualTo(1);
        assertThat(december.shippingUnknownCount()).isZero();
        assertThat(december.boxes()).extracting(ShippingDebtBoxView::parcelId).containsExactly(201L, 101L);

        SellerDebtEntryView november = entries.get(1);
        assertThat(november.date()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(november.month()).isEqualTo("2026-11");
        assertThat(november.amount()).isEqualByComparingTo("3601");
        assertThat(november.soloBoxCount()).isEqualTo(1);
        assertThat(november.combinedBoxCount()).isZero();
    }

    @Test
    void testEntriesSortShippingAfterSettlementSameDay() {
        when(sellerDebtRepository.findBetween(1L, 3L)).thenReturn(List.of());
        when(sellerSettlementRepository.findBetween(1L, 3L)).thenReturn(List.of(SellerSettlement.builder()
                .id(5L).payer(hong).receiver(payer).settledOn(LocalDate.of(2026, 12, 9))
                .amount(new BigDecimal("1000")).build()));
        when(shippingDebtCalculator.shares()).thenReturn(List.of(
                share(hong, payer, LocalDate.of(2026, 12, 9), 201L, "1101", "100", 3)));

        List<SellerDebtEntryView> entries = service.entries(1L, 3L);

        assertThat(entries).hasSize(2);
        assertThat(entries.get(0).kind()).isEqualTo("SETTLEMENT");
        assertThat(entries.get(1).kind()).isEqualTo("SHIPPING");
    }
}
