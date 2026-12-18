package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.Product;
import com.pms.domain.SalePause;
import com.pms.domain.StockMovementType;
import com.pms.domain.StockReason;
import com.pms.dto.request.ActualStockCount;
import com.pms.dto.request.ActualStockMethodRequest;
import com.pms.dto.request.ActualStockOffRequest;
import com.pms.dto.request.ActualStockOnRequest;
import com.pms.dto.request.StockMovementRequest;
import com.pms.dto.response.ActualStockMasterLine;
import com.pms.dto.response.ActualStockOffPreviewResponse;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.StockBalanceView;
import com.pms.exception.MasterStockStateChangedException;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.MasterUnitShortageRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.ProductUnitStockRepository;
import com.pms.repository.SellerRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.listing.ChannelStockPushService;
import com.pms.service.stock.StockLedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * FEATURE_2612_13 / E9 ~ E13 · R9 · R10 · D45 · D69: switch on (count difference rows, zeros to pauses), switch off
 * (pauses to zeros, the released master), the counting method change and the switch-off preview. The numbers
 * ({@link ProductStockSync}), the pauses ({@link SalePauseWriter}) and the recalculation are mocks.
 */
@ExtendWith(MockitoExtension.class)
class ProductActualStockServiceImplTest {

    private static final String NOTICE = "저장했습니다 — 마켓 재고는 이어서 보냅니다(결과는 판매채널 재고 창에서 확인)";

    @Mock private ProductRepository productRepository;
    @Mock private MasterProductRepository masterProductRepository;
    @Mock private MasterProductComponentRepository componentRepository;
    @Mock private ProductUnitStockRepository productUnitStockRepository;
    @Mock private MasterUnitShortageRepository masterUnitShortageRepository;
    @Mock private SellerRepository sellerRepository;
    @Mock private PurchaseSettingService purchaseSettingService;
    @Mock private StockLedgerService stockLedgerService;
    @Mock private StockMovementRepository stockMovementRepository;
    @Mock private ProductStockSync productStockSync;
    @Mock private SalePauseWriter salePauseWriter;
    @Mock private MasterStockRecalculator masterStockRecalculator;
    @Mock private ProductStockReader productStockReader;
    @Mock private ChannelStockPushService channelStockPushService;
    @Mock private TransactionTemplate transactionTemplate;
    @InjectMocks private ProductActualStockServiceImpl service;

    @BeforeEach
    void runTransactionCallbacksInPlace() {
        lenient().when(transactionTemplate.execute(any())).thenAnswer(inv ->
                inv.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
        lenient().when(masterStockRecalculator.snapshot(any())).thenReturn(Map.of());
        lenient().when(masterStockRecalculator.changedSince(any(), any())).thenReturn(Map.of());
    }

    // ---- fixtures ----

    private static Product product(Long id, boolean actual, boolean perSeller) {
        return Product.builder().id(id).productName("물품" + id).actualStock(actual).stockPerSeller(perSeller).build();
    }

    private static MasterProduct master(Long id, MasterStockMode mode) {
        return MasterProduct.builder().id(id).name("마스터" + id).active(true).stockMode(mode).build();
    }

    private static MasterProductComponent component(MasterProduct master, Product product) {
        return MasterProductComponent.builder().id(master.getId() * 100 + product.getId()).masterProduct(master)
                .product(product).build();
    }

    private void givenProduct(Product product) {
        lenient().when(productRepository.findScopedById(product.getId())).thenReturn(Optional.of(product));
    }

    /** Product 10 is used by these masters. */
    private void givenMastersUsing10(MasterProduct... masters) {
        List<Long> ids = java.util.Arrays.stream(masters).map(MasterProduct::getId).toList();
        lenient().when(componentRepository.findMasterIdsContainingAny(List.of(10L))).thenReturn(ids);
        lenient().when(masterProductRepository.findScopedByIdIn(ids)).thenReturn(List.of(masters));
    }

    private void givenBalance(Long sellerId, long onHand) {
        given(stockLedgerService.balances(10L, sellerId, null)).willReturn(List.of(
                new StockBalanceView(10L, "물품10", null, sellerId, "판매자" + sellerId, onHand)));
    }

    private static ActualStockOnRequest on(List<ActualStockCount> counts) {
        return new ActualStockOnRequest(List.of(10L), false, counts);
    }

    private Product savedProduct() {
        ArgumentCaptor<Product> captor = ArgumentCaptor.forClass(Product.class);
        verify(productRepository).save(captor.capture());
        return captor.getValue();
    }

    // ---- E9 ----

    @Test
    void testTurnOnRecordsCountDifference() {
        givenProduct(product(10L, false, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(purchaseSettingService.isStockLinked()).willReturn(false);
        givenBalance(1L, 8);

        service.turnOn(on(List.of(new ActualStockCount(10L, 1L, 5))));

        ArgumentCaptor<StockMovementRequest> captor = ArgumentCaptor.forClass(StockMovementRequest.class);
        verify(stockLedgerService).record(captor.capture());
        assertThat(captor.getValue().movementType()).isEqualTo(StockMovementType.ADJUST);
        assertThat(captor.getValue().quantity()).isEqualTo(-3);
        assertThat(captor.getValue().reason()).isEqualTo(StockReason.COUNT_DIFF);
        assertThat(captor.getValue().sellerId()).isEqualTo(1L);
    }

    @Test
    void testTurnOnSkipsUnchangedCount() {
        givenProduct(product(10L, false, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(purchaseSettingService.isStockLinked()).willReturn(false);
        givenBalance(2L, 4);

        service.turnOn(on(List.of(new ActualStockCount(10L, 2L, 4))));

        verify(stockLedgerService, never()).record(any());
    }

    @Test
    void testTurnOnCountsAssignedShareOfUndecidedRow() {
        givenProduct(product(10L, false, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(purchaseSettingService.isStockLinked()).willReturn(false);
        givenBalance(1L, 10);

        service.turnOn(on(List.of(new ActualStockCount(10L, 1L, 10))));

        verify(stockLedgerService, never()).record(any());
        verifyNoInteractions(stockMovementRepository);
    }

    @Test
    void testTurnOnIgnoresCountsWhenLinked() {
        givenProduct(product(10L, false, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(purchaseSettingService.isStockLinked()).willReturn(true);

        service.turnOn(on(List.of(new ActualStockCount(10L, 1L, 5))));

        verify(stockLedgerService, never()).record(any());
        verify(stockLedgerService, never()).balances(any(), any(), any());
    }

    @Test
    void testTurnOnMovesZerosToPauses() {
        givenProduct(product(10L, false, false));
        givenMastersUsing10(master(7L, MasterStockMode.ALWAYS_STOCKED));
        given(purchaseSettingService.isStockLinked()).willReturn(true);
        given(masterStockRecalculator.refreshStockMode(7L)).willReturn(MasterStockMode.ACTUAL);

        MasterStockBatchResponse response = service.turnOn(on(null));

        InOrder order = inOrder(salePauseWriter, productStockSync);
        order.verify(salePauseWriter).zerosToPauses(7L);
        order.verify(productStockSync).recompute(List.of(10L), true);
        verify(masterStockRecalculator, never()).writeOptionStocks(any());
        verify(masterStockRecalculator, never()).pushAfterCommit(any());
        verify(channelStockPushService, never()).push(any());
        Product saved = savedProduct();
        assertThat(saved.isActualStock()).isTrue();
        assertThat(saved.getActualStockSince()).isNotNull();
        assertThat(response.results()).hasSize(1);
        assertThat(response.results().get(0).masterId()).isEqualTo(7L);
        assertThat(response.results().get(0).notice()).isEqualTo(NOTICE);
    }

    @Test
    void testTurnOnRejectsActualProduct() {
        givenProduct(product(10L, true, false));

        assertThatThrownBy(() -> service.turnOn(on(null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("이미 실제 재고로 관리 중인 물품입니다");
        verify(productRepository, never()).save(any());
    }

    // ---- E11 ----

    @Test
    void testTurnOffKeepsActualMasterPaused() {
        givenProduct(product(10L, true, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(masterStockRecalculator.refreshStockMode(7L)).willReturn(MasterStockMode.ACTUAL);

        service.turnOff(new ActualStockOffRequest(List.of(10L), null, null));

        verify(masterStockRecalculator).writeOptionStocks(7L);
        verify(salePauseWriter, never()).pausesToZeros(any());
        verify(productUnitStockRepository).deleteByProductId(10L);
        assertThat(savedProduct().isActualStock()).isFalse();
    }

    @Test
    void testTurnOffMovesPausesToZeros() {
        givenProduct(product(10L, true, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(masterStockRecalculator.refreshStockMode(7L)).willReturn(MasterStockMode.ALWAYS_STOCKED);

        service.turnOff(new ActualStockOffRequest(List.of(10L), null, null));

        InOrder order = inOrder(masterStockRecalculator, salePauseWriter);
        order.verify(masterStockRecalculator).clearOptionStocks(7L);
        order.verify(salePauseWriter).pausesToZeros(7L);
    }

    @Test
    void testTurnOffReleaseMasterKeepsChannelPauseAsZero() {
        givenProduct(product(10L, true, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(masterProductRepository.findStockStatesByIdIn(List.of(7L)))
                .willReturn(List.<Object[]>of(new Object[] {7L, MasterStockState.SOLD_OUT}));
        given(masterStockRecalculator.refreshStockMode(7L)).willReturn(MasterStockMode.ALWAYS_STOCKED);

        service.turnOff(new ActualStockOffRequest(List.of(10L), 7L, false));

        InOrder order = inOrder(masterStockRecalculator, salePauseWriter);
        order.verify(masterStockRecalculator).clearOptionStocks(7L);
        order.verify(salePauseWriter).clearMaster(7L, EnumSet.of(SalePause.MASTER_SOLD_OUT));
        order.verify(salePauseWriter).channelPausesToZeros(7L);
        verify(salePauseWriter, never()).pausesToZeros(any());
    }

    @Test
    void testTurnOffReleaseMasterRevivesChannelPause() {
        givenProduct(product(10L, true, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(masterProductRepository.findStockStatesByIdIn(List.of(7L)))
                .willReturn(List.<Object[]>of(new Object[] {7L, MasterStockState.SOLD_OUT}));
        given(masterStockRecalculator.refreshStockMode(7L)).willReturn(MasterStockMode.ALWAYS_STOCKED);

        service.turnOff(new ActualStockOffRequest(List.of(10L), 7L, true));

        verify(salePauseWriter).clearMaster(7L, EnumSet.allOf(SalePause.class));
        verify(salePauseWriter, never()).pausesToZeros(any());
        verify(salePauseWriter, never()).channelPausesToZeros(any());
    }

    @Test
    void testTurnOffReleaseMasterNotSoldOutIsConflict() {
        givenProduct(product(10L, true, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));
        given(masterProductRepository.findStockStatesByIdIn(List.of(7L)))
                .willReturn(List.<Object[]>of(new Object[] {7L, MasterStockState.IN_STOCK}));

        assertThatThrownBy(() -> service.turnOff(new ActualStockOffRequest(List.of(10L), 7L, false)))
                .isInstanceOf(MasterStockStateChangedException.class);
        verify(productRepository, never()).save(any());
    }

    // ---- E13 ----

    @Test
    void testChangeMethodRecomputesWithoutInput() {
        givenProduct(product(10L, true, false));
        givenMastersUsing10(master(7L, MasterStockMode.ACTUAL));

        MasterStockBatchResponse response = service.changeMethod(10L, new ActualStockMethodRequest(true));

        assertThat(savedProduct().isStockPerSeller()).isTrue();
        InOrder order = inOrder(productUnitStockRepository, productStockSync);
        order.verify(productUnitStockRepository).deleteByProductId(10L);
        order.verify(productStockSync).recompute(List.of(10L), true);
        verify(masterStockRecalculator, never()).pushAfterCommit(any());
        verify(channelStockPushService, never()).push(any());
        assertThat(response.results()).isNotEmpty()
                .allSatisfy(result -> assertThat(result.notice()).isEqualTo(NOTICE));
    }

    @Test
    void testChangeMethodRejectsSameMethod() {
        givenProduct(product(10L, true, false));

        assertThatThrownBy(() -> service.changeMethod(10L, new ActualStockMethodRequest(false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("이미 그 방식입니다");
        verify(productRepository, never()).save(any());
    }

    // ---- E10 ----

    @Test
    void testOffPreviewMarksMastersBecomingAlwaysStocked() {
        Product p10 = product(10L, true, false);
        Product p20 = product(20L, true, false);
        givenProduct(p10);
        MasterProduct master7 = master(7L, MasterStockMode.ACTUAL);
        MasterProduct master8 = master(8L, MasterStockMode.ACTUAL);
        givenMastersUsing10(master7, master8);
        given(componentRepository.findWithProductByMasterProductIdIn(List.of(7L, 8L))).willReturn(List.of(
                component(master7, p10), component(master8, p10), component(master8, p20)));

        ActualStockOffPreviewResponse response = service.offPreview(List.of(10L));

        assertThat(response.masters()).extracting(ActualStockMasterLine::masterId).containsExactly(7L, 8L);
        assertThat(response.masters()).extracting(ActualStockMasterLine::becomesAlwaysStocked)
                .containsExactly(true, false);
    }
}
