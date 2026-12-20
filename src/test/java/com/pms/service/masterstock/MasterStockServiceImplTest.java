package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.Platform;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.SalePause;
import com.pms.domain.Seller;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.ReleasePreviewResponse;
import com.pms.dto.response.SellerStockLine;
import com.pms.dto.response.SoldOutPreviewResponse;
import com.pms.dto.response.StockWarningLine;
import com.pms.dto.response.RelatedMasterLine;
import com.pms.exception.MasterSaleStatusChangedException;
import com.pms.exception.MasterSaleStoppedException;
import com.pms.exception.MasterStockStateChangedException;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.service.listing.ChannelStockPushService;
import com.pms.service.listing.StockPushLine;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * FEATURE_2612_03 / PLAN §3-5: the saves of E1 · E2 · E6 per stock mode and sold-out state, the 400/404 rules and the
 * result counting. FEATURE_2612_13: the ACTUAL pauses (E1 · E2 · E6 · E7 · E14) and the previews (E1P · E2P). Option stock recalculation itself is {@link MasterStockRecalculatorTest}'s job — here it is a mock.
 */
@ExtendWith(MockitoExtension.class)
class MasterStockServiceImplTest {

    @Mock private MasterProductRepository masterProductRepository;
    @Mock private MasterProductComponentRepository componentRepository;
    @Mock private MasterProductOptionRepository optionRepository;
    @Mock private ProductListingRepository productListingRepository;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
    @Mock private MasterStockRecalculator masterStockRecalculator;
    @Mock private SalePauseWriter salePauseWriter;
    @Mock private ProductStockReader productStockReader;
    @Mock private MasterStockStateReader masterStockStateReader;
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

    private static ProductListingOption paused(Long id, SalePause pause) {
        return channel(id, true, null).toBuilder().salePause(pause).build();
    }

    private static Product product(Long id, boolean actual, boolean perSeller) {
        return Product.builder().id(id).productName("물품" + id).actualStock(actual).stockPerSeller(perSeller).build();
    }

    private static MasterProductComponent component(MasterProduct master, Product product) {
        return MasterProductComponent.builder().id(master.getId() * 100 + product.getId()).masterProduct(master)
                .product(product).build();
    }

    private void givenMaster(MasterProduct master) {
        lenient().when(masterProductRepository.findScopedById(master.getId())).thenReturn(Optional.of(master));
        lenient().when(masterProductRepository.findScopedByIdIn(List.of(master.getId())))
                .thenReturn(List.of(master));
        lenient().when(masterProductRepository.findStockStatesByIdIn(List.of(master.getId())))
                .thenReturn(List.<Object[]>of(new Object[] {master.getId(), master.getStockState()}));
        lenient().when(masterStockStateReader.states(List.of(master.getId())))
                .thenReturn(Map.of(master.getId(), master.getStockState()));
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

    /** listing id → its channel options, all belonging to {@code master}. */
    private void givenListings(MasterProduct master, Map<Long, List<ProductListingOption>> optionsByListing) {
        List<ProductListing> listings = optionsByListing.keySet().stream().sorted()
                .map(id -> ProductListing.builder().id(id).platform(Platform.COUPANG).name("셀" + id)
                        .masterProduct(master).build())
                .toList();
        lenient().when(productListingRepository.findByMasterProductId(master.getId())).thenReturn(listings);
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
    void testSoldOutActualPausesWithoutTouchingNumbers() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenListings(master, Map.of(70L, List.of(channel(700L, true, null), paused(701L, SalePause.CHANNEL))));

        service.soldOut(List.of(7L));

        verify(salePauseWriter).pauseMaster(7L);
        verify(masterStockRecalculator).writeStockState(7L);
        verify(optionRepository, never()).save(any());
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

        service.release(List.of(1L), false);

        Map<Long, Integer> options = savedOptions();
        assertThat(options).containsKey(100L);
        assertThat(options.get(100L)).isNull();
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKeys(50L, 51L);
        assertThat(channels.get(50L)).isNull();
        assertThat(channels.get(51L)).isNull();
        verify(masterProductRepository, never()).save(any());
    }

    /** FEATURE_2612_16 / D18: the stored column says IN_STOCK, but every channel is sold out. */
    @Test
    void testReleaseAcceptsMasterWhoseChannelsAreAllSoldOut() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        given(masterStockStateReader.states(List.of(1L))).willReturn(Map.of(1L, MasterStockState.SOLD_OUT));
        givenOptions(option(100L, null));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0), channel(51L, true, 0))));

        service.release(List.of(1L), false);

        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsOnlyKeys(50L, 51L);
        assertThat(channels.get(50L)).isNull();
        assertThat(channels.get(51L)).isNull();
    }

    @Test
    void testReleaseActualClearsMasterPauseKeepsChannelPause() {
        MasterProduct master = soldOutMaster(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenListings(master, Map.of(70L, List.of(
                paused(700L, SalePause.MASTER_SOLD_OUT), paused(701L, SalePause.CHANNEL))));

        MasterStockBatchResponse response = service.release(List.of(7L), false);

        InOrder order = inOrder(salePauseWriter, masterStockRecalculator);
        order.verify(salePauseWriter).clearMaster(7L, EnumSet.of(SalePause.MASTER_SOLD_OUT));
        order.verify(masterStockRecalculator).writeOptionStocks(7L);
        verify(masterProductRepository, never()).save(any());
        verify(productListingOptionRepository, never()).saveAll(any());
        assertThat(response.results().get(0).notice()).isNull();
    }

    @Test
    void testReleaseActualRevivesChannelPause() {
        MasterProduct master = soldOutMaster(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenListings(master, Map.of(70L, List.of(
                paused(700L, SalePause.MASTER_SOLD_OUT), paused(701L, SalePause.CHANNEL))));

        service.release(List.of(7L), true);

        verify(salePauseWriter).clearMaster(7L, EnumSet.allOf(SalePause.class));
        verify(masterStockRecalculator).writeOptionStocks(7L);
    }

    @Test
    void testReleaseRejectsWholeRequestWhenOneMasterIsNoLongerSoldOut() {
        given(masterProductRepository.findScopedByIdIn(List.of(1L, 2L))).willReturn(List.of(
                soldOutMaster(1L, MasterStockMode.ALWAYS_STOCKED), soldOutMaster(2L, MasterStockMode.ALWAYS_STOCKED)));
        given(masterStockStateReader.states(List.of(1L, 2L)))
                .willReturn(Map.of(1L, MasterStockState.SOLD_OUT, 2L, MasterStockState.PARTIAL));
        givenOptions(option(100L, 0));

        assertThatThrownBy(() -> service.release(List.of(1L, 2L), false))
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

    // ---- E6 ----

    @Test
    void testReleaseChannelAlwaysStockedSoldOutClearsMasterAndThisListing() {
        MasterProduct master = soldOutMaster(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, 0));
        givenSoldOut(true);
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0)), 6L, List.of(channel(60L, true, 0))));

        service.releaseChannel(1L, 5L);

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

        service.releaseChannel(1L, 5L);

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

        service.releaseChannel(1L, 5L);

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

        assertThatThrownBy(() -> service.releaseChannel(1L, 5L))
                .isInstanceOf(MasterStockStateChangedException.class);
        verify(productListingOptionRepository, never()).saveAll(any());
    }

    @Test
    void testReleaseChannelRejectsWhenMasterSoldOutMovedSinceRequestStart() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenSoldOut(true);
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 0))));

        assertThatThrownBy(() -> service.releaseChannel(1L, 5L))
                .isInstanceOf(MasterStockStateChangedException.class);
        verify(productListingOptionRepository, never()).saveAll(any());
        verify(optionRepository, never()).save(any());
    }

    @Test
    void testReleaseChannelActualWithoutPauseIsConflict() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenListings(master, Map.of(70L, List.of(channel(700L, true, null))));

        assertThatThrownBy(() -> service.releaseChannel(7L, 70L))
                .isInstanceOf(MasterStockStateChangedException.class);
        verify(salePauseWriter, never()).clearListing(any());
    }

    @Test
    void testReleaseChannelActualClearsOnlyThisListing() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenListings(master, Map.of(
                70L, List.of(paused(700L, SalePause.MASTER_SOLD_OUT)),
                71L, List.of(paused(710L, SalePause.MASTER_SOLD_OUT))));

        service.releaseChannel(7L, 70L);

        verify(salePauseWriter).clearListing(70L);
        verify(salePauseWriter, never()).clearListing(71L);
        verify(productListingOptionRepository, never()).saveAll(any());
        verify(masterStockRecalculator).writeOptionStocks(7L);
    }

    // ---- E7 ----

    @Test
    void testPauseChannelActualWritesChannelPause() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenListings(master, Map.of(70L, List.of(channel(700L, true, null),
                paused(701L, SalePause.MASTER_SOLD_OUT),
                channel(702L, true, null).toBuilder().active(false).build())));

        service.pauseChannel(7L, 70L);

        InOrder order = inOrder(masterStockRecalculator, salePauseWriter);
        order.verify(masterStockRecalculator).lockComponents(7L);
        order.verify(salePauseWriter).pauseListing(70L);
        order.verify(masterStockRecalculator).writeStockState(7L);
    }

    @Test
    void testPauseChannelRejectsAlwaysStocked() {
        givenMaster(master(7L, MasterStockMode.ALWAYS_STOCKED));

        assertThatThrownBy(() -> service.pauseChannel(7L, 70L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("실제 재고 마스터만 판매채널을 일시 정지할 수 있습니다");
        verify(salePauseWriter, never()).pauseListing(any());
    }

    // ---- E1P · E2P ----

    @Test
    void testSoldOutPreviewWarnsPositiveStocks() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        Product integrated = product(10L, true, false);
        Product off = product(20L, false, false);
        Product perSeller = product(30L, true, true);
        given(componentRepository.findWithProductByMasterProductIdIn(Set.of(7L))).willReturn(List.of(
                component(master, integrated), component(master, off), component(master, perSeller)));
        given(productStockReader.integratedStocks(any())).willReturn(Map.of(10L, 40));
        given(productStockReader.sellerStocks(any())).willReturn(Map.of(30L, List.of(
                new SellerStockLine(1L, "판매자1", 3), new SellerStockLine(2L, "판매자2", 0))));
        given(componentRepository.findMasterIdsContainingAny(any())).willReturn(List.of(7L));

        SoldOutPreviewResponse response = service.soldOutPreview(List.of(7L));

        assertThat(response.stockWarnings()).containsExactly(
                new StockWarningLine(10L, "물품10", null, 40),
                new StockWarningLine(30L, "물품30", "판매자1", 3));
        assertThat(response.relatedMasters()).isEmpty();
    }

    @Test
    void testSoldOutPreviewListsRelatedMasters() {
        MasterProduct master7 = master(7L, MasterStockMode.ACTUAL);
        MasterProduct master8 = master(8L, MasterStockMode.ACTUAL);
        MasterProduct master9 = master(9L, MasterStockMode.ACTUAL);
        givenMaster(master7);
        Product shared = product(10L, true, false);
        given(componentRepository.findWithProductByMasterProductIdIn(Set.of(7L)))
                .willReturn(List.of(component(master7, shared)));
        given(productStockReader.integratedStocks(any())).willReturn(Map.of());
        given(productStockReader.sellerStocks(any())).willReturn(Map.of());
        given(componentRepository.findMasterIdsContainingAny(any())).willReturn(List.of(9L, 7L, 8L));
        given(masterProductRepository.findScopedByIdIn(List.of(8L, 9L))).willReturn(List.of(master9, master8));
        given(componentRepository.findWithProductByMasterProductIdIn(List.of(8L, 9L))).willReturn(List.of(
                component(master8, shared), component(master8, product(20L, false, false)), component(master9, shared)));
        given(masterStockStateReader.states(List.of(8L, 9L)))
                .willReturn(Map.of(8L, MasterStockState.IN_STOCK, 9L, MasterStockState.SOLD_OUT));

        SoldOutPreviewResponse response = service.soldOutPreview(List.of(7L));

        assertThat(response.relatedMasters()).containsExactly(
                new RelatedMasterLine(8L, "생수", "ACTUAL", List.of("물품10"), "IN_STOCK"),
                new RelatedMasterLine(9L, "생수", "ACTUAL", List.of("물품10"), "SOLD_OUT"));
    }

    @Test
    void testReleasePreviewListsChannelPausedListings() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        Seller seller = Seller.builder().id(1L).sellerName("판매자1").build();
        ProductListing listing70 = ProductListing.builder().id(70L).platform(Platform.COUPANG).name("셀70")
                .masterProduct(master).seller(seller).build();
        ProductListing listing71 = ProductListing.builder().id(71L).platform(Platform.COUPANG).name("셀71")
                .masterProduct(master).seller(seller).build();
        given(productListingRepository.findWithSellerByMasterProductIdIn(List.of(7L)))
                .willReturn(List.of(listing71, listing70));
        given(productListingOptionRepository.findByProductListingId(70L))
                .willReturn(List.of(paused(700L, SalePause.CHANNEL)));
        given(productListingOptionRepository.findByProductListingId(71L))
                .willReturn(List.of(paused(710L, SalePause.MASTER_SOLD_OUT)));

        ReleasePreviewResponse response = service.releasePreview(List.of(7L));

        assertThat(response.channelPauses()).hasSize(1);
        assertThat(response.channelPauses().get(0).listingId()).isEqualTo(70L);
        assertThat(response.channelPauses().get(0).sellerName()).isEqualTo("판매자1");
        assertThat(response.channelPauses().get(0).platform()).isEqualTo("COUPANG");
    }

    // ---- E14 ----

    @Test
    void testClearSalePausesRecomputesActualMasters() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        ProductListing listing = ProductListing.builder().id(70L).platform(Platform.COUPANG).name("셀70")
                .masterProduct(master).build();
        given(productListingOptionRepository.findWithConfigByIdIn(List.of(700L))).willReturn(List.of(
                paused(700L, SalePause.CHANNEL).toBuilder().productListing(listing).build()));
        given(masterProductRepository.findScopedByIdIn(any())).willReturn(List.of(master));

        MasterStockBatchResponse response = service.clearSalePauses(List.of(700L));

        InOrder order = inOrder(salePauseWriter, masterStockRecalculator);
        order.verify(salePauseWriter).clearOptions(List.of(700L));
        order.verify(masterStockRecalculator).writeOptionStocks(7L);
        assertThat(response.results()).hasSize(1);
        assertThat(response.results().get(0).masterId()).isEqualTo(7L);
    }

    @Test
    void testReleaseChannelRejectsListingOfAnotherMaster() {
        givenMaster(master(1L, MasterStockMode.ALWAYS_STOCKED));
        given(productListingRepository.findScopedById(5L)).willReturn(Optional.of(ProductListing.builder()
                .id(5L).platform(Platform.COUPANG).name("셀").masterProduct(master(2L, MasterStockMode.ALWAYS_STOCKED))
                .build()));

        assertThatThrownBy(() -> service.releaseChannel(1L, 5L))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("ProductListing not found with id: 5");
    }

    // ---- sale stop · resume (FEATURE_2612_17) ----

    private void givenStopped(List<Long> asked, List<Long> stopped) {
        given(masterProductRepository.findIdsBySaleStatus(asked, MasterSaleStatus.STOPPED)).willReturn(stopped);
    }

    @Test
    void testStopSaleWritesOnlyTheSaleStatus() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, 5));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, null))));
        given(masterStockRecalculator.changedSince(any(), any())).willReturn(Map.of(5L, List.of(50L)));
        given(channelStockPushService.push(Map.of(5L, List.of(50L)))).willReturn(List.of(
                new StockPushLine(5L, Platform.COUPANG, "판매자A", "2개", StockPushLine.Result.PUSHED, null)));

        MasterStockBatchResponse response = service.stopSale(List.of(1L));

        verify(masterProductRepository, times(1)).updateSaleStatus(1L, "STOPPED");
        verify(optionRepository, never()).save(any());
        verify(productListingOptionRepository, never()).saveAll(any());
        verifyNoInteractions(salePauseWriter);
        assertThat(response.results().get(0).pushedCount()).isEqualTo(1);
    }

    @Test
    void testStopSaleRejectsWholeRequestWhenOneIsAlreadyStopped() {
        given(masterProductRepository.findScopedByIdIn(List.of(1L, 2L))).willReturn(List.of(
                master(1L, MasterStockMode.ALWAYS_STOCKED), master(2L, MasterStockMode.ALWAYS_STOCKED)));
        givenStopped(List.of(1L, 2L), List.of(2L));

        assertThatThrownBy(() -> service.stopSale(List.of(1L, 2L)))
                .isInstanceOf(MasterSaleStatusChangedException.class)
                .hasMessage("그 사이 판매 상태가 바뀐 마스터가 있어 아무것도 바꾸지 않았습니다. 새로 불러온 뒤 다시 골라 주세요.");
        verify(masterProductRepository, never()).updateSaleStatus(any(), any());
        verify(channelStockPushService, never()).push(any());
    }

    @Test
    void testResumeSaleAlwaysStockedClearsNumbers() {
        MasterProduct master = master(1L, MasterStockMode.ALWAYS_STOCKED);
        givenMaster(master);
        givenOptions(option(100L, 5));
        givenListings(master, Map.of(5L, List.of(channel(50L, true, 7))));
        givenStopped(List.of(1L), List.of(1L));

        service.resumeSale(List.of(1L), false);

        verify(masterProductRepository, times(1)).updateSaleStatus(1L, "SELLING");
        Map<Long, Integer> options = savedOptions();
        assertThat(options).containsKey(100L);
        assertThat(options.get(100L)).isNull();
        Map<Long, Integer> channels = savedChannels();
        assertThat(channels).containsKey(50L);
        assertThat(channels.get(50L)).isNull();
    }

    @Test
    void testResumeSaleActualRevivesChannelPause() {
        givenMaster(master(7L, MasterStockMode.ACTUAL));
        givenStopped(List.of(7L), List.of(7L));

        service.resumeSale(List.of(7L), true);

        InOrder order = inOrder(masterProductRepository, salePauseWriter, masterStockRecalculator);
        order.verify(masterProductRepository).updateSaleStatus(7L, "SELLING");
        order.verify(salePauseWriter).clearMaster(7L, EnumSet.allOf(SalePause.class));
        order.verify(masterStockRecalculator).writeOptionStocks(7L);
    }

    @Test
    void testResumeSaleRejectsWhenOneIsNotStopped() {
        given(masterProductRepository.findScopedByIdIn(List.of(1L, 2L))).willReturn(List.of(
                soldOutMaster(1L, MasterStockMode.ALWAYS_STOCKED), soldOutMaster(2L, MasterStockMode.ALWAYS_STOCKED)));
        givenStopped(List.of(1L, 2L), List.of(1L));

        assertThatThrownBy(() -> service.resumeSale(List.of(1L, 2L), false))
                .isInstanceOf(MasterSaleStatusChangedException.class);
        verify(masterProductRepository, never()).updateSaleStatus(any(), any());
        verify(optionRepository, never()).save(any());
        verify(channelStockPushService, never()).push(any());
    }

    @Test
    void testSoldOutRejectsStoppedMaster() {
        givenMaster(master(1L, MasterStockMode.ALWAYS_STOCKED));
        givenOptions(option(100L, null));
        givenStopped(List.of(1L), List.of(1L));

        assertThatThrownBy(() -> service.soldOut(List.of(1L)))
                .isInstanceOf(MasterSaleStoppedException.class)
                .hasMessage("판매 중지된 상품입니다. [판매 재개] 를 먼저 누르세요.");
        verify(optionRepository, never()).save(any());
    }

    @Test
    void testReleaseChannelRejectsStoppedMaster() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenListings(master, Map.of(70L, List.of(paused(700L, SalePause.CHANNEL))));
        givenStopped(List.of(7L), List.of(7L));

        assertThatThrownBy(() -> service.releaseChannel(7L, 70L))
                .isInstanceOf(MasterSaleStoppedException.class);
        verify(salePauseWriter, never()).clearListing(any());
    }

    @Test
    void testPauseChannelRejectsStoppedMaster() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        givenMaster(master);
        givenListings(master, Map.of(70L, List.of(channel(700L, true, null))));
        givenStopped(List.of(7L), List.of(7L));

        assertThatThrownBy(() -> service.pauseChannel(7L, 70L))
                .isInstanceOf(MasterSaleStoppedException.class);
        verify(salePauseWriter, never()).pauseListing(any());
    }

    @Test
    void testClearSalePausesRejectsStoppedMaster() {
        MasterProduct master = master(7L, MasterStockMode.ACTUAL);
        ProductListing listing = ProductListing.builder().id(70L).platform(Platform.COUPANG).name("셀70")
                .masterProduct(master).build();
        given(productListingOptionRepository.findWithConfigByIdIn(List.of(700L))).willReturn(List.of(
                paused(700L, SalePause.CHANNEL).toBuilder().productListing(listing).build()));
        given(masterProductRepository.findScopedByIdIn(any())).willReturn(List.of(master));
        givenStopped(List.of(7L), List.of(7L));

        assertThatThrownBy(() -> service.clearSalePauses(List.of(700L)))
                .isInstanceOf(MasterSaleStoppedException.class);
        verify(salePauseWriter, never()).clearOptions(any());
    }
}
