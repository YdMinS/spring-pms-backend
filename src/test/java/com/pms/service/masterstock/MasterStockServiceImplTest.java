package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.Platform;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.dto.request.MasterChannelReleaseRequest;
import com.pms.dto.request.MasterStockModeRequest;
import com.pms.dto.request.MasterUnitInput;
import com.pms.dto.request.MasterUnitStockRequest;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.MasterUnitStockResponse;
import com.pms.dto.response.StockBalanceView;
import com.pms.exception.MasterStockStateChangedException;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.listing.ChannelStockPushService;
import com.pms.service.listing.StockPushLine;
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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * FEATURE_2612_03 / PLAN §3-5: the saves of E1~E6 per stock mode and sold-out state (R3~R8), the 400/404 rules and the
 * result counting. Option stock recalculation itself is {@link MasterStockRecalculatorTest}'s job — here it is a mock.
 */
@ExtendWith(MockitoExtension.class)
class MasterStockServiceImplTest {

    @Mock private MasterProductRepository masterProductRepository;
    @Mock private MasterProductComponentRepository componentRepository;
    @Mock private MasterProductOptionRepository optionRepository;
    @Mock private ProductListingRepository productListingRepository;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
    @Mock private StockLedgerService stockLedgerService;
    @Mock private PurchaseSettingService purchaseSettingService;
    @Mock private MasterStockRecalculator masterStockRecalculator;
    @Mock private ChannelStockPushService channelStockPushService;
    @Mock private TransactionTemplate transactionTemplate;
    @InjectMocks private MasterStockServiceImpl service;

    @BeforeEach
    void runTransactionCallbacksInPlace() {
        lenient().when(transactionTemplate.execute(any())).thenAnswer(inv ->
                inv.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
        lenient().when(masterStockRecalculator.snapshot(any())).thenReturn(Map.of());
        lenient().when(masterStockRecalculator.changedSince(any(), any())).thenReturn(Map.of());
    }

    // ---- fixtures ----

    private static MasterProduct master(Long id, MasterStockMode mode) {
        return MasterProduct.builder().id(id).name("생수").active(true).stockMode(mode).build();
    }

    private static MasterProduct soldOutMaster(Long id, MasterStockMode mode) {
        return master(id, mode).toBuilder().stockState(MasterStockState.SOLD_OUT).build();
    }

    private static MasterProductOption option(Long id, Integer stock) {
        return MasterProductOption.builder().id(id).name("옵션" + id).stockQuantity(stock).build();
    }

    /** linked = tied to master option 100; otherwise a channel-only option. */
    private static ProductListingOption channel(Long id, boolean linked, Integer stock) {
        return ProductListingOption.builder().id(id).optionName("채널" + id)
                .masterProductOption(linked ? MasterProductOption.builder().id(100L).build() : null)
                .active(true).stockQuantity(stock).build();
    }

    private static MasterProductComponent component(Long productId, Integer unitStock) {
        return MasterProductComponent.builder().id(productId)
                .product(Product.builder().id(productId).productName("물품" + productId).build())
                .unitStock(unitStock).build();
    }

    private static MasterUnitInput unit(Long productId, int unitStock) {
        return MasterUnitInput.builder().productId(productId).unitStock(unitStock).build();
    }

    private void givenMaster(MasterProduct master) {
        lenient().when(masterProductRepository.findScopedById(master.getId())).thenReturn(Optional.of(master));
        lenient().when(masterProductRepository.findScopedByIdIn(List.of(master.getId())))
                .thenReturn(List.of(master));
        lenient().when(masterProductRepository.findStockStatesByIdIn(List.of(master.getId())))
                .thenReturn(List.<Object[]>of(new Object[] {master.getId(), master.getStockState()}));
    }

    private void givenOptions(MasterProductOption... options) {
        lenient().when(optionRepository.findByMasterProductId(1L)).thenReturn(List.of(options));
    }

    private void givenComponents(MasterProductComponent... components) {
        lenient().when(componentRepository.findByMasterProductId(1L)).thenReturn(List.of(components));
    }

    private void givenSoldOut(boolean soldOut) {
        lenient().when(masterStockRecalculator.isSoldOut(1L)).thenReturn(soldOut);
    }

    /** listing id → its channel options, all belonging to master 1. */
    private void givenListings(MasterProduct master, Map<Long, List<ProductListingOption>> optionsByListing) {
        List<ProductListing> listings = optionsByListing.keySet().stream().sorted()
                .map(id -> ProductListing.builder().id(id).platform(Platform.COUPANG).name("셀" + id)
                        .masterProduct(master).build())
                .toList();
        lenient().when(productListingRepository.findByMasterProductId(1L)).thenReturn(listings);
        listings.forEach(listing -> {
            lenient().when(productListingRepository.findScopedById(listing.getId())).thenReturn(Optional.of(listing));
            lenient().when(productListingOptionRepository.findByProductListingId(listing.getId()))
                    .thenReturn(optionsByListing.get(listing.getId()));
            lenient().when(productListingOptionRepository.findActiveStocksByListingId(listing.getId()))
                    .thenReturn(optionsByListing.get(listing.getId()).stream()
                            .filter(o -> Boolean.TRUE.equals(o.getActive()))
                            .map(ProductListingOption::getStockQuantity)
                            .toList());
        });
    }

    @SuppressWarnings("unchecked")
    private Map<Long, Integer> savedChannels() {
        ArgumentCaptor<List<ProductListingOption>> captor = ArgumentCaptor.forClass(List.class);
        verify(productListingOptionRepository, atLeast(0)).saveAll(captor.capture());
        Map<Long, Integer> saved = new HashMap<>();
        captor.getAllValues().forEach(list -> list.forEach(o -> saved.put(o.getId(), o.getStockQuantity())));
        return saved;
    }

    private Map<Long, Integer> savedOptions() {
        ArgumentCaptor<MasterProductOption> captor = ArgumentCaptor.forClass(MasterProductOption.class);
        verify(optionRepository, atLeast(0)).save(captor.capture());
        Map<Long, Integer> saved = new HashMap<>();
        captor.getAllValues().forEach(o -> saved.put(o.getId(), o.getStockQuantity()));
        return saved;
    }

    private Map<Long, Integer> savedUnits() {
        ArgumentCaptor<MasterProductComponent> captor = ArgumentCaptor.forClass(MasterProductComponent.class);
        verify(componentRepository, atLeast(0)).save(captor.capture());
        Map<Long, Integer> saved = new HashMap<>();
        captor.getAllValues().forEach(c -> saved.put(c.getProduct().getId(), c.getUnitStock()));
        return saved;
    }

    private MasterStockMode savedMode() {
        ArgumentCaptor<MasterProduct> captor = ArgumentCaptor.forClass(MasterProduct.class);
        verify(masterProductRepository).save(captor.capture());
        return captor.getValue().getStockMode();
    }

    // ---- E1 · E2 ----

    @Test
    void testSoldOutAlwaysStockedZeroesOptionsAndEveryChannelOption() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, null));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, null), channel(51L, false, 7))));

        service.soldOut(List.of(1L));

        assertThat(savedOptions()).containsEntry(100L, 0);
        assertThat(savedChannels()).containsEntry(50L, 0).containsEntry(51L, 0);
        verify(componentRepository, never()).save(any());
    }

    @Test
    void testSoldOutActualZeroesOptionsAndUnitsOnly() {
        MasterProduct master = master(1L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenOptions(option(100L, 3));
        givenComponents(component(10L, 3));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, null))));

        service.soldOut(List.of(1L));

        assertThat(savedOptions()).containsEntry(100L, 0);
        assertThat(savedUnits()).containsEntry(10L, 0);
        verify(productListingOptionRepository, never()).save(any());
        verify(productListingOptionRepository, never()).saveAll(any());
    }

    @Test
    void testSoldOutRejectsWholeRequestWhenOneIdMissing() {
        given(masterProductRepository.findScopedByIdIn(List.of(1L, 2L)))
                .willReturn(List.of(master(1L, MasterStockMode.ALWAYS_STOCKED)));

        assertThatThrownBy(() -> service.soldOut(List.of(1L, 2L)))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("MasterProduct not found with id: 2");
        verify(optionRepository, never()).save(any());
    }

    @Test
    void testReleaseAlwaysStockedClearsOptionsAndChannels() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0), channel(51L, false, 0))));

        service.release(List.of(1L));

        Map<Long, Integer> options = savedOptions();
        assertThat(options).containsKey(100L);
        assertThat(options.get(100L)).isNull();
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKeys(50L, 51L);
        assertThat(channels.get(50L)).isNull();
        assertThat(channels.get(51L)).isNull();
        verify(masterProductRepository, never()).save(any());
    }

    @Test
    void testReleaseActualSwitchesToAlwaysStockedAndClears() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenComponents(component(10L, 4));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, null), channel(51L, false, 0))));

        MasterStockBatchResponse response = service.release(List.of(1L));

        Map<Long, Integer> options = savedOptions();
        assertThat(options).containsKey(100L);
        assertThat(options.get(100L)).isNull();
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKey(51L).doesNotContainKey(50L);
        assertThat(channels.get(51L)).isNull();
        assertThat(savedMode()).isEqualTo(MasterStockMode.ALWAYS_STOCKED);
        verify(componentRepository, never()).save(any());
        assertThat(response.results().get(0).notice()).isNull();
    }

    @Test
    void testReleaseRejectsWholeRequestWhenOneMasterIsNoLongerSoldOut() {
        given(masterProductRepository.findScopedByIdIn(List.of(1L, 2L))).willReturn(List.of(
                soldOutMaster(1L, MasterStockMode.ALWAYS_STOCKED), soldOutMaster(2L, MasterStockMode.ALWAYS_STOCKED)));
        given(masterProductRepository.findStockStatesByIdIn(List.of(1L, 2L))).willReturn(List.of(
                new Object[] {1L, MasterStockState.SOLD_OUT}, new Object[] {2L, MasterStockState.PARTIAL}));
        givenOptions(option(100L, 0));

        assertThatThrownBy(() -> service.release(List.of(1L, 2L)))
                .isInstanceOf(MasterStockStateChangedException.class)
                .hasMessage("그 사이 품절 상태가 바뀐 마스터가 있어 아무것도 바꾸지 않았습니다. 새로 불러온 뒤 다시 골라 주세요.");
        verify(optionRepository, never()).save(any());
        verify(productListingOptionRepository, never()).saveAll(any());
        verify(masterProductRepository, never()).save(any());
        verify(channelStockPushService, never()).push(any());
    }

    @Test
    void testSoldOutResultCountsPushLines() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, null));
        given(masterStockRecalculator.changedSince(any(), any())).willReturn(Map.of(5L, List.of(50L)));
        given(channelStockPushService.push(Map.of(5L, List.of(50L)))).willReturn(List.of(
                new StockPushLine(5L, Platform.COUPANG, "판매자A", "2개", StockPushLine.Result.PUSHED, null),
                new StockPushLine(5L, Platform.COUPANG, "판매자A", "3개", StockPushLine.Result.SKIPPED, null),
                new StockPushLine(5L, Platform.COUPANG, "판매자A", "1개", StockPushLine.Result.FAILED, "거절")));

        MasterStockResult result = service.soldOut(List.of(1L)).results().get(0);

        assertThat(result.pushedCount()).isEqualTo(1);
        assertThat(result.savedOnlyCount()).isEqualTo(1);
        assertThat(result.failedCount()).isEqualTo(1);
        assertThat(result.failures().get(0).sellerName()).isEqualTo("판매자A");
        assertThat(result.failures().get(0).platform()).isEqualTo("COUPANG");
        assertThat(result.failures().get(0).optionName()).isEqualTo("1개");
        assertThat(result.failures().get(0).message()).isEqualTo("거절");
    }

    @Test
    void testSoldOutLocksMastersInIdOrder() {
        MasterProduct master1 = master(1L, MasterStockMode.ACTUAL);
        MasterProduct master2 = master(2L, MasterStockMode.ACTUAL);
        given(masterProductRepository.findScopedByIdIn(List.of(2L, 1L))).willReturn(List.of(master1, master2));

        MasterStockBatchResponse response = service.soldOut(List.of(2L, 1L));

        InOrder order = inOrder(masterStockRecalculator);
        order.verify(masterStockRecalculator).lockComponents(1L);
        order.verify(masterStockRecalculator).lockComponents(2L);
        assertThat(response.results()).extracting(MasterStockResult::masterId).containsExactly(2L, 1L);
    }

    // ---- E3 ----

    @Test
    void testGetUnitStocksSumsPositiveSellerBalances() {
        givenMaster(master(1L, MasterStockMode.ACTUAL));
        given(purchaseSettingService.isStockLinked()).willReturn(true);
        given(componentRepository.findWithProductByMasterProductIdIn(List.of(1L))).willReturn(List.of(component(10L, 2)));
        given(stockLedgerService.balances(10L, null, null)).willReturn(List.of(
                new StockBalanceView(10L, "물품10", null, 1L, "판매자1", 3),
                new StockBalanceView(10L, "물품10", null, 2L, "판매자2", -2),
                new StockBalanceView(10L, "물품10", null, null, null, 5),
                new StockBalanceView(10L, "물품10", null, 3L, "판매자3", 4)));

        MasterUnitStockResponse response = service.getUnitStocks(1L);

        assertThat(response.components().get(0).balance()).isEqualTo(7L);
    }

    @Test
    void testGetUnitStocksBalanceNullWhenStockLinkOff() {
        givenMaster(master(1L, MasterStockMode.ACTUAL));
        given(purchaseSettingService.isStockLinked()).willReturn(false);
        given(componentRepository.findWithProductByMasterProductIdIn(List.of(1L))).willReturn(List.of(component(10L, 2)));

        MasterUnitStockResponse response = service.getUnitStocks(1L);

        assertThat(response.components().get(0).balance()).isNull();
        verify(stockLedgerService, never()).balances(any(), any(), any());
    }

    // ---- E4 ----

    @Test
    void testSaveUnitStocksRejectsAlwaysStockedMaster() {
        givenMaster(master(1L, MasterStockMode.ALWAYS_STOCKED));

        assertThatThrownBy(() -> service.saveUnitStocks(1L, new MasterUnitStockRequest(List.of(unit(10L, 4)), false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("실제 재고 모드 마스터만 낱개 재고를 넣을 수 있습니다");
    }

    @Test
    void testSaveUnitStocksRejectsUnitsNotMatchingComponents() {
        givenMaster(master(1L, MasterStockMode.ACTUAL));
        givenComponents(component(10L, 0), component(20L, 0));

        assertThatThrownBy(() -> service.saveUnitStocks(1L, new MasterUnitStockRequest(List.of(unit(10L, 5)), false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("구성상품마다 낱개 재고를 넣어야 합니다");
        verify(componentRepository, never()).save(any());
    }

    @Test
    void testSaveUnitStocksWithReleaseClearsChannelZeros() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenComponents(component(10L, 0));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0), channel(52L, true, null))));

        service.saveUnitStocks(1L, new MasterUnitStockRequest(List.of(unit(10L, 4)), true));

        assertThat(savedUnits()).containsEntry(10L, 4);
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKey(50L).doesNotContainKey(52L);
        assertThat(channels.get(50L)).isNull();
        verify(masterStockRecalculator).writeOptionStocks(1L);
        verify(masterProductRepository, never()).save(any());
    }

    @Test
    void testSaveUnitStocksReleaseSwitchesAlwaysStockedToActual() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenComponents(component(10L, null));
        givenListings(master, Map.of(5L, List.of(
                channel(50L, true, 0), channel(52L, true, null), channel(53L, false, 0))));

        service.saveUnitStocks(1L, new MasterUnitStockRequest(List.of(unit(10L, 4)), true));

        assertThat(savedMode()).isEqualTo(MasterStockMode.ACTUAL);
        assertThat(savedUnits()).containsEntry(10L, 4);
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKeys(50L, 53L).doesNotContainKey(52L);
        assertThat(channels.get(50L)).isNull();
        assertThat(channels.get(53L)).isNull();
        InOrder order = inOrder(masterProductRepository, masterStockRecalculator);
        order.verify(masterProductRepository).save(any());
        order.verify(masterStockRecalculator).writeOptionStocks(1L);
    }

    @Test
    void testSaveUnitStocksReleaseRejectsMasterNoLongerSoldOut() {
        givenMaster(master(1L, MasterStockMode.ACTUAL));
        givenComponents(component(10L, 0));

        assertThatThrownBy(() -> service.saveUnitStocks(1L, new MasterUnitStockRequest(List.of(unit(10L, 4)), true)))
                .isInstanceOf(MasterStockStateChangedException.class);
        verify(componentRepository, never()).save(any());
        verify(masterProductRepository, never()).save(any());
    }

    @Test
    void testSaveUnitStocksLocksBeforeSaving() {
        givenMaster(master(1L, MasterStockMode.ACTUAL));
        givenComponents(component(10L, 0));

        service.saveUnitStocks(1L, new MasterUnitStockRequest(List.of(unit(10L, 4)), false));

        InOrder order = inOrder(masterStockRecalculator, componentRepository);
        order.verify(masterStockRecalculator).lockComponents(1L);
        order.verify(componentRepository).save(any());
    }

    // ---- E5 ----

    @Test
    void testChangeStockModeRejectsSameMode() {
        givenMaster(master(1L, MasterStockMode.ALWAYS_STOCKED));

        assertThatThrownBy(() -> service.changeStockMode(1L,
                new MasterStockModeRequest(MasterStockMode.ALWAYS_STOCKED, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("이미 그 재고 관리 방식입니다");
    }

    @Test
    void testChangeToActualWhileSoldOutClearsChannelsAndZeroesUnits() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenSoldOut(true);
        givenComponents(component(10L, null));
        givenListings(master, Map.of(5L, List.of(
                channel(50L, true, 0), channel(51L, false, 0), channel(53L, true, 30))));

        service.changeStockMode(1L, new MasterStockModeRequest(MasterStockMode.ACTUAL, null));

        assertThat(savedMode()).isEqualTo(MasterStockMode.ACTUAL);
        assertThat(savedUnits()).containsEntry(10L, 0);
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKeys(50L, 51L, 53L);
        assertThat(channels.values()).containsOnlyNulls();
        verify(optionRepository, never()).save(any());
    }

    @Test
    void testChangeToActualKeepsChannelZeroAndClearsNumbers() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, null), option(101L, 0));
        givenSoldOut(false);
        givenComponents(component(10L, null));
        givenListings(master, Map.of(5L, List.of(
                channel(50L, true, 0), channel(53L, true, 30), channel(51L, false, 7))));

        service.changeStockMode(1L, new MasterStockModeRequest(MasterStockMode.ACTUAL, List.of(unit(10L, 4))));

        assertThat(savedUnits()).containsEntry(10L, 4);
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKey(53L).doesNotContainKeys(50L, 51L);
        assertThat(channels.get(53L)).isNull();
        verify(masterStockRecalculator).writeOptionStocks(1L);
    }

    @Test
    void testChangeToActualRequiresUnitsWhenNotSoldOut() {
        givenMaster(master(1L, MasterStockMode.ALWAYS_STOCKED));
        givenOptions(option(100L, null));
        givenSoldOut(false);

        assertThatThrownBy(() -> service.changeStockMode(1L, new MasterStockModeRequest(MasterStockMode.ACTUAL, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("구성상품마다 낱개 재고를 넣어야 합니다");
    }

    @Test
    void testChangeToAlwaysStockedWhileSoldOutZeroesEmptyChannels() {
        MasterProduct master = master(1L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenSoldOut(true);
        givenListings(master, Map.of(5L, List.of(channel(50L, true, null), channel(51L, false, null))));

        service.changeStockMode(1L, new MasterStockModeRequest(MasterStockMode.ALWAYS_STOCKED, null));

        assertThat(savedChannels()).containsEntry(50L, 0).containsEntry(51L, 0);
        assertThat(savedMode()).isEqualTo(MasterStockMode.ALWAYS_STOCKED);
    }

    @Test
    void testChangeToAlwaysStockedClearsOptionNumbers() {
        givenMaster(master(1L, MasterStockMode.ACTUAL));
        givenOptions(option(100L, 4), option(101L, 0));
        givenSoldOut(false);

        service.changeStockMode(1L, new MasterStockModeRequest(MasterStockMode.ALWAYS_STOCKED, null));

        Map<Long, Integer> options = savedOptions();
        assertThat(options).containsKeys(100L, 101L);
        assertThat(options.values()).containsOnlyNulls();
        verify(productListingOptionRepository, never()).saveAll(any());
    }

    // ---- E6 ----

    @Test
    void testReleaseChannelActualSoldOutZeroesOtherEmptyLinkedChannels() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenSoldOut(true);
        givenComponents(component(10L, 0));
        givenListings(master, Map.of(
                5L, List.of(channel(50L, true, 0)),
                6L, List.of(channel(60L, true, null), channel(61L, false, null), channel(62L, true, 0))));

        service.releaseChannel(1L, 5L, new MasterChannelReleaseRequest(List.of(unit(10L, 4))));

        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsEntry(60L, 0).containsKey(50L).doesNotContainKeys(61L, 62L);
        assertThat(channels.get(50L)).isNull();
        assertThat(savedUnits()).containsEntry(10L, 4);
        verify(masterStockRecalculator).writeOptionStocks(1L);
    }

    @Test
    void testReleaseChannelAlwaysStockedSoldOutClearsMasterAndThisListing() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenSoldOut(true);
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0)), 6L, List.of(channel(60L, true, 0))));

        service.releaseChannel(1L, 5L, null);

        Map<Long, Integer> options = savedOptions();
        assertThat(options).containsKey(100L);
        assertThat(options.get(100L)).isNull();
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKey(50L).doesNotContainKey(60L);
        assertThat(channels.get(50L)).isNull();
    }

    @Test
    void testReleaseChannelAlwaysStockedSoldOutZeroesOtherEmptyLinkedChannels() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenSoldOut(true);
        givenListings(master, Map.of(
                5L, List.of(channel(50L, true, 0)),
                6L, List.of(channel(60L, true, null), channel(61L, false, null))));

        service.releaseChannel(1L, 5L, null);

        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsEntry(60L, 0).containsKey(50L).doesNotContainKey(61L);
        assertThat(channels.get(50L)).isNull();
        assertThat(savedOptions().get(100L)).isNull();
        assertThat(savedOptions()).containsKey(100L);
    }

    @Test
    void testReleaseChannelNotSoldOutClearsOnlyThisListing() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, null));
        givenSoldOut(false);
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0))));

        service.releaseChannel(1L, 5L, null);

        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKey(50L);
        assertThat(channels.get(50L)).isNull();
        verify(optionRepository, never()).save(any());
    }

    @Test
    void testReleaseChannelRejectsWhenNeitherChannelNorMasterIsSoldOut() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, null));
        givenSoldOut(false);
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0), channel(51L, true, 3))));

        assertThatThrownBy(() -> service.releaseChannel(1L, 5L, null))
                .isInstanceOf(MasterStockStateChangedException.class);
        verify(productListingOptionRepository, never()).saveAll(any());
    }

    @Test
    void testReleaseChannelRejectsWhenMasterSoldOutMovedSinceRequestStart() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenSoldOut(true);
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0))));

        assertThatThrownBy(() -> service.releaseChannel(1L, 5L, null))
                .isInstanceOf(MasterStockStateChangedException.class);
        verify(productListingOptionRepository, never()).saveAll(any());
        verify(optionRepository, never()).save(any());
    }

    @Test
    void testReleaseChannelAllowsSoldOutActualMasterWithEmptyChannel() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenSoldOut(true);
        givenComponents(component(10L, 0));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, null))));

        service.releaseChannel(1L, 5L, new MasterChannelReleaseRequest(List.of(unit(10L, 4))));

        assertThat(savedUnits()).containsEntry(10L, 4);
        verify(masterStockRecalculator).writeOptionStocks(1L);
    }

    @Test
    void testReleaseChannelRejectsListingOfAnotherMaster() {
        givenMaster(master(1L, MasterStockMode.ALWAYS_STOCKED));
        given(productListingRepository.findScopedById(5L)).willReturn(Optional.of(ProductListing.builder()
                .id(5L).platform(Platform.COUPANG).name("셀").masterProduct(master(2L, MasterStockMode.ALWAYS_STOCKED))
                .build()));

        assertThatThrownBy(() -> service.releaseChannel(1L, 5L, null))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("ProductListing not found with id: 5");
    }
}
