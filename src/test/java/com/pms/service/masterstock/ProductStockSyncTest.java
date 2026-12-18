package com.pms.service.masterstock;

import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterUnitShortage;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.domain.Product;
import com.pms.domain.ProductUnitStock;
import com.pms.domain.SalePause;
import com.pms.domain.Seller;
import com.pms.dto.response.PausedOptionView;
import com.pms.dto.response.StockBalanceView;
import com.pms.dto.response.StockOutSumView;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterUnitShortageRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.ProductUnitStockRepository;
import com.pms.repository.SellerRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.stock.OrderLineExpander;
import com.pms.service.stock.StockLedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_13 / R2 · R5 · R7 · R8 · D37 · D65: the product stock number and what follows it. */
@ExtendWith(MockitoExtension.class)
class ProductStockSyncTest {

    @Mock private ProductRepository productRepository;
    @Mock private ProductUnitStockRepository productUnitStockRepository;
    @Mock private SellerRepository sellerRepository;
    @Mock private StockMovementRepository stockMovementRepository;
    @Mock private ObjectProvider<StockLedgerService> stockLedgerServiceProvider;
    @Mock private StockLedgerService stockLedgerService;
    @Mock private OrderLineRepository orderLineRepository;
    @Mock private OrderLineExpander orderLineExpander;
    @Mock private MasterProductComponentRepository componentRepository;
    @Mock private MasterUnitShortageRepository shortageRepository;
    @Mock private MasterStockRecalculator masterStockRecalculator;
    @Mock private SalePauseWriter salePauseWriter;
    @Mock private PausedOptionCollector pausedOptionCollector;
    @InjectMocks private ProductStockSync sync;

    private static final LocalDateTime SINCE = LocalDateTime.of(2026, 12, 1, 0, 0);
    /** Line id → quantity of product 10 in one unit of the line's option. */
    private final Map<Long, Integer> perUnitByLine = new HashMap<>();
    private final List<OrderLine> lines = new ArrayList<>();

    @BeforeEach
    void wire() {
        lenient().when(stockLedgerServiceProvider.getObject()).thenReturn(stockLedgerService);
        lenient().when(orderLineRepository.findCreatedSinceUsingProduct(eq(10L), any())).thenAnswer(inv -> lines);
        lenient().when(orderLineRepository.findUnlinkedCreatedSince(any())).thenReturn(List.of());
        lenient().when(orderLineExpander.expand(any(), any())).thenAnswer(inv -> {
            Collection<OrderLine> given = inv.getArgument(0);
            Map<Long, OrderLineExpander.LineExpansion> result = new LinkedHashMap<>();
            for (OrderLine line : given) {
                result.put(line.getId(), new OrderLineExpander.LineExpansion(line.getId(), List.of(
                        new OrderLineExpander.ExpandedProduct(10L, "생수", perUnitByLine.get(line.getId()), null)),
                        null, 100L));
            }
            return result;
        });
    }

    private void givenProduct(boolean actual, boolean perSeller) {
        given(productRepository.findAllById(any())).willReturn(List.of(Product.builder().id(10L).productName("생수")
                .actualStock(actual).stockPerSeller(perSeller).actualStockSince(SINCE).build()));
    }

    private void givenBalances(Object... sellerAndOnHand) {
        List<StockBalanceView> views = new ArrayList<>();
        for (int i = 0; i < sellerAndOnHand.length; i += 2) {
            views.add(new StockBalanceView(10L, "생수", null, (Long) sellerAndOnHand[i], "s",
                    ((Number) sellerAndOnHand[i + 1]).longValue()));
        }
        given(stockLedgerService.balances(10L, null, null)).willReturn(views);
    }

    private void givenOldRows(ProductUnitStock... rows) {
        given(productUnitStockRepository.lockByProductIdIn(List.of(10L))).willReturn(List.of(rows));
    }

    private static ProductUnitStock row(Long sellerId, int number) {
        return ProductUnitStock.builder().id(sellerId == null ? 1L : sellerId + 1).product(Product.builder().id(10L).build())
                .seller(sellerId == null ? null : Seller.builder().id(sellerId).build()).unitStock(number).build();
    }

    private OrderLine line(Long id, OrderStatus status, int orderQty, int cancelQty, int perUnit,
                           LocalDateTime orderedAt, Long sellerId) {
        MarketplaceAccount account = MarketplaceAccount.builder().id(sellerId == null ? 1L : sellerId)
                .seller(sellerId == null ? null : Seller.builder().id(sellerId).build()).build();
        OrderLine line = OrderLine.builder().id(id).status(status).orderQty(orderQty).cancelQty(cancelQty).holdQty(0)
                .order(Order.builder().id(id * 10).orderedAt(orderedAt).marketplaceAccount(account).build()).build();
        lines.add(line);
        perUnitByLine.put(id, perUnit);
        return line;
    }

    private List<ProductUnitStock> savedRows() {
        ArgumentCaptor<ProductUnitStock> captor = ArgumentCaptor.forClass(ProductUnitStock.class);
        verify(productUnitStockRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getAllValues();
    }

    @Test
    void testIntegratedNumberIsBalanceMinusOrderShare() {
        givenProduct(true, false);
        givenOldRows(row(null, 20));
        givenBalances(1L, 30, 2L, 5, null, 7, 3L, -2);
        line(1L, OrderStatus.PAID, 2, 0, 3, null, null);                   // A: 6
        OrderLine c = line(3L, OrderStatus.SHIPPED, 1, 1, 3, null, null);  // C: shipped → cancel ignored, 3 − 1 = 2
        given(stockMovementRepository.findStockOutSums(any()))
                .willReturn(List.of(new StockOutSumView(c.getId(), 10L, -1L)));

        sync.recompute(List.of(10L), false);

        assertThat(savedRows()).singleElement().satisfies(saved -> {
            assertThat(saved.getSeller()).isNull();
            assertThat(saved.getUnitStock()).isEqualTo(27);
        });
    }

    @Test
    void testPerSellerNumberSplitsBySeller() {
        givenProduct(true, true);
        givenOldRows();
        given(sellerRepository.findAll(any(org.springframework.data.domain.Sort.class))).willReturn(List.of(
                Seller.builder().id(1L).build(), Seller.builder().id(2L).build()));
        givenBalances(1L, 10, 2L, 4);
        OrderLine sold = line(5L, OrderStatus.PAID, 2, 0, 3, null, 2L);

        sync.recompute(List.of(10L), false);

        assertThat(savedRows()).extracting(saved -> saved.getSeller().getId(), ProductUnitStock::getUnitStock)
                .containsExactlyInAnyOrder(tuple(1L, 10), tuple(2L, 0));
        ArgumentCaptor<MasterUnitShortage> shortage = ArgumentCaptor.forClass(MasterUnitShortage.class);
        verify(shortageRepository, times(1)).save(shortage.capture());
        assertThat(shortage.getValue().getOrderLine()).isSameAs(sold);
        assertThat(shortage.getValue().getProduct().getId()).isEqualTo(10L);
        assertThat(shortage.getValue().getShortUnits()).isEqualTo(2);
    }

    @Test
    void testShortageGoesToLatestUnshippedLineFirst() {
        givenProduct(true, false);
        givenOldRows(row(null, 3));
        givenBalances(1L, 3);
        line(11L, OrderStatus.PAID, 2, 0, 1, LocalDateTime.of(2026, 12, 2, 9, 0), null);
        OrderLine l2 = line(12L, OrderStatus.PAID, 3, 0, 1, LocalDateTime.of(2026, 12, 3, 9, 0), null);
        MasterUnitShortage old = MasterUnitShortage.builder().id(900L).shortUnits(1).build();
        given(shortageRepository.findByProductIdIn(any())).willReturn(List.of(old));

        sync.recompute(List.of(10L), false);

        ArgumentCaptor<ProductUnitStock> number = ArgumentCaptor.forClass(ProductUnitStock.class);
        verify(productUnitStockRepository).save(number.capture());
        assertThat(number.getValue().getUnitStock()).isZero();
        InOrder order = inOrder(shortageRepository);
        order.verify(shortageRepository).deleteAll(List.of(old));
        order.verify(shortageRepository).flush();
        ArgumentCaptor<MasterUnitShortage> shortage = ArgumentCaptor.forClass(MasterUnitShortage.class);
        order.verify(shortageRepository).save(shortage.capture());
        assertThat(shortage.getAllValues()).singleElement().satisfies(saved -> {
            assertThat(saved.getOrderLine()).isSameAs(l2);
            assertThat(saved.getShortUnits()).isEqualTo(2);
        });
    }

    @Test
    void testRiseClearsMasterSoldOutOfFullyPausedMaster() {
        givenProduct(true, false);
        givenOldRows(row(null, 0));
        givenBalances(1L, 5);
        given(componentRepository.findMasterIdsContainingAny(any())).willReturn(List.of(7L));
        given(salePauseWriter.fullyPaused(7L)).willReturn(true);

        sync.recompute(List.of(10L), false);

        InOrder order = inOrder(salePauseWriter, masterStockRecalculator);
        order.verify(salePauseWriter, times(1)).clearMaster(7L, EnumSet.of(SalePause.MASTER_SOLD_OUT));
        order.verify(masterStockRecalculator).writeOptionStocks(7L);
    }

    @Test
    void testNoRiseKeepsPauses() {
        givenProduct(true, false);
        givenOldRows(row(null, 5));
        givenBalances(1L, 5);
        given(componentRepository.findMasterIdsContainingAny(any())).willReturn(List.of(7L));
        lenient().when(salePauseWriter.fullyPaused(7L)).thenReturn(true);

        sync.recompute(List.of(10L), false);

        verify(salePauseWriter, never()).clearMaster(any(), any());
        verify(masterStockRecalculator, times(1)).writeOptionStocks(7L);
    }

    @Test
    void testHumanRiseCollectsPausedOptions() {
        givenProduct(true, false);
        givenOldRows(row(null, 0));
        givenBalances(1L, 5);
        given(componentRepository.findMasterIdsContainingAny(any())).willReturn(List.of(7L));
        given(salePauseWriter.pausedOptions(List.of(7L))).willReturn(List.of(
                new PausedOptionView(50L, 7L, "생수", 5L, "판매자1", "COUPANG", "1개", "CHANNEL")));

        sync.recompute(List.of(10L), true);
        sync.recompute(List.of(10L), false);

        verify(pausedOptionCollector, times(1)).add(any());
    }

    @Test
    void testBalanceIncludesAssignedShareOfUndecidedRow() {
        givenProduct(true, false);
        givenOldRows(row(null, 0));
        givenBalances(1L, 10, null, 6);

        sync.recompute(List.of(10L), false);

        assertThat(savedRows()).singleElement()
                .satisfies(saved -> assertThat(saved.getUnitStock()).isEqualTo(10));
        verify(stockMovementRepository, never()).findBalances(anyLong(), any(), any());
    }

    @Test
    void testSkipsProductThatIsNotActual() {
        givenProduct(false, false);

        sync.recompute(List.of(10L), true);

        verify(productUnitStockRepository, never()).lockByProductIdIn(any());
    }
}
