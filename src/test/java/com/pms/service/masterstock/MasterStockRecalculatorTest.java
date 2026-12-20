package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterProductOptionItem;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.ProductUnitStock;
import com.pms.domain.SalePause;
import com.pms.domain.Seller;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionItemRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.ProductUnitStockRepository;
import com.pms.service.listing.ChannelStockPushService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_03 / R10 · R11 · FEATURE_2612_13 / R3 · R4 · D73 · R11: option stocks follow the product stocks; the push waits for the commit. */
@ExtendWith(MockitoExtension.class)
class MasterStockRecalculatorTest {

    @Mock private MasterProductRepository masterProductRepository;
    @Mock private MasterProductComponentRepository componentRepository;
    @Mock private MasterProductOptionRepository optionRepository;
    @Mock private MasterProductOptionItemRepository optionItemRepository;
    @Mock private ProductListingRepository productListingRepository;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
    @Mock private ProductRepository productRepository;
    @Mock private ProductUnitStockRepository productUnitStockRepository;
    @Mock private ObjectProvider<ChannelStockPushService> channelStockPushServiceProvider;
    @Mock private ChannelStockPushService channelStockPushService;
    @Mock private PlatformTransactionManager transactionManager;
    @InjectMocks private MasterStockRecalculator recalculator;

    @BeforeEach
    void wirePushService() {
        lenient().when(channelStockPushServiceProvider.getObject()).thenReturn(channelStockPushService);
    }

    private static MasterProduct master(MasterStockMode mode) {
        return MasterProduct.builder().id(1L).name("생수").active(true).stockMode(mode).build();
    }

    private static Product product(Long id) {
        return Product.builder().id(id).productName("물품" + id).build();
    }

    private static Product actual(Long id, boolean perSeller) {
        return Product.builder().id(id).productName("물품" + id).actualStock(true).stockPerSeller(perSeller).build();
    }

    private static Seller seller(Long id) {
        return Seller.builder().id(id).sellerName("판매자" + id).build();
    }

    private static ProductUnitStock stock(Long productId, Long sellerId, int number) {
        return ProductUnitStock.builder().product(product(productId))
                .seller(sellerId == null ? null : seller(sellerId)).unitStock(number).build();
    }

    private void givenNumbers(List<Product> products, List<ProductUnitStock> rows) {
        given(productRepository.findAllById(any())).willReturn(products);
        given(productUnitStockRepository.findByProductIdIn(any())).willReturn(rows);
    }

    private static MasterProductOptionItem item(MasterProductOption option, Long productId, int quantity) {
        return MasterProductOptionItem.builder().option(option).product(product(productId)).quantity(quantity).build();
    }

    private static ProductListingOption cellOption(Long id, MasterProductOption linked, Integer stock) {
        return ProductListingOption.builder().id(id).masterProductOption(linked).optionName("옵션" + id)
                .sellingPrice(java.math.BigDecimal.ZERO).stockQuantity(stock).active(true).build();
    }

    @SuppressWarnings("unchecked")
    private List<ProductListingOption> savedCellOptions() {
        ArgumentCaptor<List<ProductListingOption>> captor = ArgumentCaptor.forClass(List.class);
        verify(productListingOptionRepository).saveAll(captor.capture());
        return captor.getValue();
    }

    /** One ACTUAL master 1 with option 100 = {@code items}; returns the option. */
    private MasterProductOption givenActualOption(Integer stock, Map<Long, Integer> vector) {
        MasterProduct master = master(MasterStockMode.ACTUAL);
        MasterProductOption option = MasterProductOption.builder().id(100L).masterProduct(master)
                .name("1개").stockQuantity(stock).build();
        given(masterProductRepository.findById(1L)).willReturn(Optional.of(master));
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(option));
        given(optionItemRepository.findByOptionIdIn(List.of(100L))).willReturn(vector.entrySet().stream()
                .map(e -> item(option, e.getKey(), e.getValue())).toList());
        lenient().when(optionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        return option;
    }

    @Test
    void testWriteOptionStocksPerSellerWritesChannelAndSum() {
        MasterProductOption option = givenActualOption(null, Map.of(10L, 1));
        givenNumbers(List.of(actual(10L, true)), List.of(stock(10L, 1L, 4), stock(10L, 2L, 6)));
        ProductListing l1 = ProductListing.builder().id(5L).seller(seller(1L)).build();
        ProductListing l2 = ProductListing.builder().id(6L).seller(seller(2L)).build();
        given(productListingRepository.findByMasterProductId(1L)).willReturn(List.of(l1, l2));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(List.of(cellOption(50L, option, null)));
        given(productListingOptionRepository.findByProductListingId(6L)).willReturn(List.of(cellOption(60L, option, null)));

        recalculator.writeOptionStocks(1L);

        ArgumentCaptor<MasterProductOption> master = ArgumentCaptor.forClass(MasterProductOption.class);
        verify(optionRepository).save(master.capture());
        assertThat(master.getValue().getStockQuantity()).isEqualTo(10);
        assertThat(savedCellOptions()).extracting(ProductListingOption::getId, ProductListingOption::getStockQuantity)
                .containsExactlyInAnyOrder(tuple(50L, 4), tuple(60L, 6));
    }

    @Test
    void testWriteOptionStocksIntegratedClearsChannelNumbers() {
        MasterProductOption option = givenActualOption(null, Map.of(10L, 1));
        givenNumbers(List.of(actual(10L, false)), List.of(stock(10L, null, 8)));
        ProductListing l1 = ProductListing.builder().id(5L).seller(seller(1L)).build();
        given(productListingRepository.findByMasterProductId(1L)).willReturn(List.of(l1));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(List.of(cellOption(50L, option, 3)));

        recalculator.writeOptionStocks(1L);

        ArgumentCaptor<MasterProductOption> master = ArgumentCaptor.forClass(MasterProductOption.class);
        verify(optionRepository).save(master.capture());
        assertThat(master.getValue().getStockQuantity()).isEqualTo(8);
        assertThat(savedCellOptions()).singleElement()
                .satisfies(saved -> assertThat(saved.getStockQuantity()).isNull());
    }

    @Test
    void testWriteOptionStocksLeavesNonActualProductOut() {
        givenActualOption(null, Map.of(10L, 6, 20L, 1));
        givenNumbers(List.of(actual(10L, false)), List.of(stock(10L, null, 30)));

        recalculator.writeOptionStocks(1L);

        ArgumentCaptor<MasterProductOption> master = ArgumentCaptor.forClass(MasterProductOption.class);
        verify(optionRepository).save(master.capture());
        assertThat(master.getValue().getStockQuantity()).isEqualTo(5);
    }

    @Test
    void testWriteOptionStocksKeepsSalePause() {
        MasterProductOption option = givenActualOption(8, Map.of(10L, 1));
        givenNumbers(List.of(actual(10L, false)), List.of(stock(10L, null, 8)));
        ProductListing l1 = ProductListing.builder().id(5L).seller(seller(1L)).build();
        given(productListingRepository.findByMasterProductId(1L)).willReturn(List.of(l1));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(List.of(
                cellOption(50L, option, 3).toBuilder().salePause(SalePause.MASTER_SOLD_OUT).build()));

        recalculator.writeOptionStocks(1L);

        assertThat(savedCellOptions()).singleElement()
                .satisfies(saved -> assertThat(saved.getSalePause()).isEqualTo(SalePause.MASTER_SOLD_OUT));
    }

    @Test
    void testWriteStockStateCountsFullyPausedOptionAsZero() {
        MasterProduct master = master(MasterStockMode.ACTUAL);
        MasterProductOption a = MasterProductOption.builder().id(100L).masterProduct(master).name("A").stockQuantity(5).build();
        MasterProductOption b = MasterProductOption.builder().id(101L).masterProduct(master).name("B").stockQuantity(5).build();
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(a, b));
        given(productListingOptionRepository.findByMasterProductOption_IdIn(List.of(100L, 101L))).willReturn(List.of(
                cellOption(50L, a, null).toBuilder().salePause(SalePause.CHANNEL).build(),
                cellOption(60L, b, null)));

        recalculator.writeStockState(1L);

        verify(masterProductRepository).updateStockState(1L, "PARTIAL");
    }

    @Test
    void testRefreshStockModeFollowsProducts() {
        MasterProduct always = master(MasterStockMode.ALWAYS_STOCKED);
        given(masterProductRepository.findById(1L)).willReturn(Optional.of(always));
        given(componentRepository.findWithProductByMasterProductIdIn(List.of(1L))).willReturn(List.of(
                MasterProductComponent.builder().masterProduct(always).product(product(10L)).build(),
                MasterProductComponent.builder().masterProduct(always).product(actual(20L, false)).build()));

        assertThat(recalculator.refreshStockMode(1L)).isEqualTo(MasterStockMode.ACTUAL);
        ArgumentCaptor<MasterProduct> saved = ArgumentCaptor.forClass(MasterProduct.class);
        verify(masterProductRepository).save(saved.capture());
        assertThat(saved.getValue().getStockMode()).isEqualTo(MasterStockMode.ACTUAL);

        MasterProduct actualMaster = master(MasterStockMode.ACTUAL);
        given(masterProductRepository.findById(1L)).willReturn(Optional.of(actualMaster));
        given(componentRepository.findWithProductByMasterProductIdIn(List.of(1L))).willReturn(List.of(
                MasterProductComponent.builder().masterProduct(actualMaster).product(product(10L)).build(),
                MasterProductComponent.builder().masterProduct(actualMaster).product(product(20L)).build()));

        assertThat(recalculator.refreshStockMode(1L)).isEqualTo(MasterStockMode.ALWAYS_STOCKED);
        verify(masterProductRepository, org.mockito.Mockito.times(2)).save(saved.capture());
        assertThat(saved.getValue().getStockMode()).isEqualTo(MasterStockMode.ALWAYS_STOCKED);
    }

    @Test
    void testWriteOptionStocksSavesOnlyChangedOptions() {
        MasterProduct master = master(MasterStockMode.ACTUAL);
        MasterProductOption option100 = MasterProductOption.builder().id(100L).masterProduct(master)
                .name("1개").stockQuantity(4).build();
        MasterProductOption option101 = MasterProductOption.builder().id(101L).masterProduct(master)
                .name("2개").build();
        given(masterProductRepository.findById(1L)).willReturn(Optional.of(master));
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(option100, option101));
        givenNumbers(List.of(actual(10L, false)), List.of(stock(10L, null, 4)));
        given(optionItemRepository.findByOptionIdIn(List.of(100L, 101L))).willReturn(List.of(
                MasterProductOptionItem.builder().option(option100).product(product(10L)).quantity(1).build(),
                MasterProductOptionItem.builder().option(option101).product(product(10L)).quantity(2).build()));
        given(optionRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        int saved = recalculator.writeOptionStocks(1L);

        assertThat(saved).isEqualTo(1);
        ArgumentCaptor<MasterProductOption> captor = ArgumentCaptor.forClass(MasterProductOption.class);
        verify(optionRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(101L);
        assertThat(captor.getValue().getStockQuantity()).isEqualTo(2);
        verify(masterProductRepository).updateStockState(1L, "IN_STOCK");
    }

    @Test
    void testWriteOptionStocksSkipsAlwaysStockedMaster() {
        given(masterProductRepository.findById(1L)).willReturn(Optional.of(master(MasterStockMode.ALWAYS_STOCKED)));

        assertThat(recalculator.writeOptionStocks(1L)).isZero();
        verify(optionRepository, never()).save(any());
        verify(masterProductRepository, never()).updateStockState(any(), any());
    }

    @Test
    void testWriteStockStateWritesTheComputedState() {
        MasterProduct master = master(MasterStockMode.ALWAYS_STOCKED);
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(
                MasterProductOption.builder().id(100L).masterProduct(master).name("1개").stockQuantity(0).build(),
                MasterProductOption.builder().id(101L).masterProduct(master).name("2개").stockQuantity(0).build()));

        assertThat(recalculator.writeStockState(1L)).isEqualTo(MasterStockState.SOLD_OUT);
        verify(masterProductRepository).updateStockState(1L, "SOLD_OUT");
    }

    @Test
    void testWriteStockStateWithoutOptionsWritesInStock() {
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of());

        assertThat(recalculator.writeStockState(1L)).isEqualTo(MasterStockState.IN_STOCK);
        verify(masterProductRepository).updateStockState(1L, "IN_STOCK");
    }

    /** FEATURE_2612_17 / D10: the market values of a stopped master are all 0. */
    @Test
    void snapshot_stoppedMasterIsAllZero() {
        MasterProductOption option = MasterProductOption.builder().id(100L).name("1개").build();
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(option));
        given(productListingRepository.findByMasterProductId(1L))
                .willReturn(List.of(ProductListing.builder().id(5L).seller(seller(1L)).build()));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(List.of(cellOption(50L, option, 7)));
        given(masterProductRepository.findIdsBySaleStatus(List.of(1L), MasterSaleStatus.STOPPED)).willReturn(List.of(1L));

        assertThat(recalculator.snapshot(1L)).isEqualTo(Map.of(5L, Map.of(50L, 0)));
    }

    @Test
    void testPushAfterCommitPushesNowWithoutTransaction() {
        recalculator.pushAfterCommit(Map.of(5L, List.of(50L)));

        verify(channelStockPushService).push(Map.of(5L, List.of(50L)));
    }

    @Test
    void testPushAfterCommitWaitsForCommit() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            recalculator.pushAfterCommit(Map.of(5L, List.of(50L)));

            verify(channelStockPushService, never()).push(any());
            List<TransactionSynchronization> registered = TransactionSynchronizationManager.getSynchronizations();
            registered.forEach(TransactionSynchronization::afterCommit);
            verify(channelStockPushService).push(Map.of(5L, List.of(50L)));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
