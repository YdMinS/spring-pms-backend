package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterStockMode;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_13 / D81 · D82 · R17: numbers, pause and push of the channel options born on an ACTUAL master. */
@ExtendWith(MockitoExtension.class)
class NewChannelOptionStockTest {

    @Mock private MasterProductRepository masterProductRepository;
    @Mock private ProductListingRepository productListingRepository;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
    @Mock private MasterStockRecalculator masterStockRecalculator;
    @Mock private SalePauseWriter salePauseWriter;
    @InjectMocks private NewChannelOptionStock newChannelOptionStock;

    private static final Long MASTER_ID = 7L;
    private final MasterProductOption linked = MasterProductOption.builder().id(70L).name("1개").build();

    private void givenMaster(MasterStockMode mode) {
        given(masterProductRepository.findById(MASTER_ID))
                .willReturn(Optional.of(MasterProduct.builder().id(MASTER_ID).name("생수").stockMode(mode).build()));
    }

    private ProductListingOption option(Long id, boolean active, MasterProductOption master) {
        return ProductListingOption.builder().id(id).masterProductOption(master).optionName("o" + id)
                .sellingPrice(BigDecimal.ZERO).active(active).build();
    }

    private static ProductListing cell(Long id) {
        return ProductListing.builder().id(id).build();
    }

    @Test
    void testBeforeSkipsAlwaysStockedMaster() {
        givenMaster(MasterStockMode.ALWAYS_STOCKED);

        NewChannelOptionStock.Baseline baseline = newChannelOptionStock.before(MASTER_ID);
        newChannelOptionStock.after(baseline, List.of());

        assertThat(baseline.actual()).isFalse();
        verify(masterStockRecalculator, never()).lockComponents(any());
        verify(salePauseWriter, never()).fullyPaused(any());
        verify(salePauseWriter, never()).pauseNewOptions(any());
        verify(masterStockRecalculator, never()).writeOptionStocks(any());
        verify(masterStockRecalculator, never()).pushAfterCommit(any());
    }

    @Test
    void testAfterPausesNewOptionsOfFullyPausedMaster() {
        givenMaster(MasterStockMode.ACTUAL);
        given(salePauseWriter.fullyPaused(MASTER_ID)).willReturn(true);
        Map<Long, Map<Long, Integer>> snapshot = Map.of(5L, Map.of(100L, 0));
        given(masterStockRecalculator.snapshot(MASTER_ID)).willReturn(snapshot);
        given(productListingRepository.findByMasterProductId(MASTER_ID))
                .willReturn(List.of(cell(5L)), List.of(cell(5L), cell(6L)));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(
                List.of(option(100L, true, linked)),
                List.of(option(100L, true, linked), option(101L, false, linked)));
        given(productListingOptionRepository.findByProductListingId(6L))
                .willReturn(List.of(option(102L, true, linked)));
        Map<Long, List<Long>> moved = Map.of(6L, List.of(102L));
        given(masterStockRecalculator.changedSince(snapshot, MASTER_ID)).willReturn(moved);

        newChannelOptionStock.after(newChannelOptionStock.before(MASTER_ID), List.of());

        verify(masterStockRecalculator, never()).lockComponents(any());
        InOrder order = inOrder(salePauseWriter, masterStockRecalculator);
        order.verify(salePauseWriter).pauseNewOptions(List.of(101L, 102L));
        order.verify(masterStockRecalculator).writeOptionStocks(MASTER_ID);
        order.verify(masterStockRecalculator).pushAfterCommit(moved);
    }

    @Test
    void testAfterLeavesNewOptionsOpenWhenNotFullyPaused() {
        NewChannelOptionStock.Baseline baseline =
                new NewChannelOptionStock.Baseline(MASTER_ID, true, false, Set.of(100L), Map.of());
        given(productListingRepository.findByMasterProductId(MASTER_ID)).willReturn(List.of(cell(5L), cell(6L)));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(List.of(option(100L, true, linked)));
        given(productListingOptionRepository.findByProductListingId(6L)).willReturn(List.of(option(102L, true, linked)));

        newChannelOptionStock.after(baseline, List.of());

        verify(salePauseWriter, never()).pauseNewOptions(any());
        verify(masterStockRecalculator).writeOptionStocks(MASTER_ID);
        verify(masterStockRecalculator).pushAfterCommit(any());
    }

    @Test
    void testAfterSkipsKeptAndChannelOnlyOptions() {
        NewChannelOptionStock.Baseline baseline =
                new NewChannelOptionStock.Baseline(MASTER_ID, true, true, Set.of(100L), Map.of());
        given(productListingRepository.findByMasterProductId(MASTER_ID)).willReturn(List.of(cell(5L), cell(6L)));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(List.of(option(100L, true, linked)));
        given(productListingOptionRepository.findByProductListingId(6L)).willReturn(List.of(
                option(71L, true, linked), option(104L, true, null), option(103L, true, linked)));

        newChannelOptionStock.after(baseline, Set.of(71L));

        verify(salePauseWriter).pauseNewOptions(List.of(103L));
    }

    @Test
    void testAfterDoesNothingWithoutAttachedOptions() {
        NewChannelOptionStock.Baseline baseline =
                new NewChannelOptionStock.Baseline(MASTER_ID, true, true, Set.of(100L), Map.of());
        given(productListingRepository.findByMasterProductId(MASTER_ID)).willReturn(List.of(cell(5L)));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(List.of(option(100L, true, linked)));

        newChannelOptionStock.after(baseline, List.of());

        verify(salePauseWriter, never()).pauseNewOptions(any());
        verify(masterStockRecalculator, never()).writeOptionStocks(any());
        verify(masterStockRecalculator, never()).pushAfterCommit(any());
    }
}
