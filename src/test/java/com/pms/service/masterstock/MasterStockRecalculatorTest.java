package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterProductOptionItem;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.Product;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionItemRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_03 / R10 · R11: option stocks follow unit stock; the push waits for the commit. */
@ExtendWith(MockitoExtension.class)
class MasterStockRecalculatorTest {

    @Mock private MasterProductRepository masterProductRepository;
    @Mock private MasterProductComponentRepository componentRepository;
    @Mock private MasterProductOptionRepository optionRepository;
    @Mock private MasterProductOptionItemRepository optionItemRepository;
    @Mock private ProductListingRepository productListingRepository;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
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

    @Test
    void testWriteOptionStocksSavesOnlyChangedOptions() {
        MasterProduct master = master(MasterStockMode.ACTUAL);
        MasterProductOption option100 = MasterProductOption.builder().id(100L).masterProduct(master)
                .name("1개").stockQuantity(4).build();
        MasterProductOption option101 = MasterProductOption.builder().id(101L).masterProduct(master)
                .name("2개").build();
        given(masterProductRepository.findById(1L)).willReturn(Optional.of(master));
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(option100, option101));
        given(componentRepository.findByMasterProductId(1L)).willReturn(List.of(
                MasterProductComponent.builder().id(1L).masterProduct(master).product(product(10L)).unitStock(4).build()));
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
