package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.SalePause;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_13 / D63 · D64 · D69 · D81: the sale pause column writes. */
@ExtendWith(MockitoExtension.class)
class SalePauseWriterTest {

    @Mock private MasterProductRepository masterProductRepository;
    @Mock private MasterProductOptionRepository optionRepository;
    @Mock private ProductListingRepository productListingRepository;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
    @Mock private MasterStockRecalculator masterStockRecalculator;
    @InjectMocks private SalePauseWriter writer;

    private final MasterProduct master = MasterProduct.builder().id(1L).name("생수").build();

    private MasterProductOption masterOption(Long id, Integer stock) {
        return MasterProductOption.builder().id(id).masterProduct(master).name("옵션" + id).stockQuantity(stock).build();
    }

    private static ProductListingOption option(Long id, MasterProductOption linked, boolean active, Integer stock,
                                               SalePause pause) {
        return ProductListingOption.builder().id(id).masterProductOption(linked).optionName("o" + id)
                .sellingPrice(BigDecimal.ZERO).active(active).stockQuantity(stock).salePause(pause).build();
    }

    /** Master 1 with one channel 5 holding {@code options}. */
    private void givenChannelOptions(ProductListingOption... options) {
        given(productListingRepository.findByMasterProductId(1L))
                .willReturn(List.of(ProductListing.builder().id(5L).build()));
        given(productListingOptionRepository.findByProductListingId(5L)).willReturn(List.of(options));
    }

    /** Option id → the last saved state of every option saved through {@code saveAll}. */
    @SuppressWarnings("unchecked")
    private Map<Long, ProductListingOption> saved() {
        ArgumentCaptor<List<ProductListingOption>> captor = ArgumentCaptor.forClass(List.class);
        verify(productListingOptionRepository, atLeastOnce()).saveAll(captor.capture());
        Map<Long, ProductListingOption> byId = new HashMap<>();
        captor.getAllValues().forEach(list -> list.forEach(option -> byId.put(option.getId(), option)));
        return byId;
    }

    @Test
    void testPauseMasterKeepsChannelPause() {
        MasterProductOption mo = masterOption(100L, 5);
        givenChannelOptions(option(1L, mo, true, null, null), option(2L, mo, true, null, SalePause.CHANNEL),
                option(3L, mo, false, null, null));

        int changed = writer.pauseMaster(1L);

        assertThat(changed).isEqualTo(1);
        Map<Long, ProductListingOption> saved = saved();
        assertThat(saved).containsOnlyKeys(1L);
        assertThat(saved.get(1L).getSalePause()).isEqualTo(SalePause.MASTER_SOLD_OUT);
    }

    @Test
    void testZerosToPausesWhenMasterAllZero() {
        MasterProductOption a = masterOption(100L, 0);
        MasterProductOption b = masterOption(101L, 0);
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(a, b));
        givenChannelOptions(option(1L, a, true, null, null), option(2L, b, true, 0, null));

        writer.zerosToPauses(1L);

        Map<Long, ProductListingOption> saved = saved();
        assertThat(saved.get(1L).getSalePause()).isEqualTo(SalePause.MASTER_SOLD_OUT);
        assertThat(saved.get(2L).getSalePause()).isEqualTo(SalePause.MASTER_SOLD_OUT);
    }

    @Test
    void testZerosToPausesMarksOnlyZeroChannels() {
        MasterProductOption a = masterOption(100L, 5);
        MasterProductOption b = masterOption(101L, 0);
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(a, b));
        givenChannelOptions(option(1L, a, true, null, null), option(2L, b, true, 0, null));

        writer.zerosToPauses(1L);

        Map<Long, ProductListingOption> saved = saved();
        assertThat(saved).containsOnlyKeys(2L);
        assertThat(saved.get(2L).getSalePause()).isEqualTo(SalePause.CHANNEL);
    }

    @Test
    void testPausesToZerosFullyPaused() {
        MasterProductOption a = masterOption(100L, null);
        given(optionRepository.findByMasterProductId(1L)).willReturn(List.of(a));
        givenChannelOptions(option(1L, a, true, null, SalePause.MASTER_SOLD_OUT),
                option(2L, a, true, 4, SalePause.CHANNEL), option(3L, null, false, 7, null));

        writer.pausesToZeros(1L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<MasterProductOption>> masterCaptor = ArgumentCaptor.forClass(List.class);
        verify(optionRepository).saveAll(masterCaptor.capture());
        assertThat(masterCaptor.getValue()).singleElement()
                .satisfies(saved -> assertThat(saved.getStockQuantity()).isZero());
        Map<Long, ProductListingOption> saved = saved();
        assertThat(saved).containsOnlyKeys(1L, 2L, 3L);
        assertThat(saved.values()).allSatisfy(option -> {
            assertThat(option.getStockQuantity()).isZero();
            assertThat(option.getSalePause()).isNull();
        });
        verify(masterStockRecalculator).writeStockState(1L);
    }

    @Test
    void testPausesToZerosPartial() {
        MasterProductOption a = masterOption(100L, 5);
        givenChannelOptions(option(1L, a, true, null, SalePause.CHANNEL), option(2L, a, true, 3, null));

        writer.pausesToZeros(1L);

        verify(optionRepository, never()).saveAll(any());
        Map<Long, ProductListingOption> saved = saved();
        assertThat(saved).containsOnlyKeys(1L);
        assertThat(saved.get(1L).getStockQuantity()).isZero();
        assertThat(saved.get(1L).getSalePause()).isNull();
    }

    @Test
    void testChannelPausesToZerosKeepsMasterEmpty() {
        MasterProductOption a = masterOption(100L, null);
        givenChannelOptions(option(1L, a, true, null, SalePause.CHANNEL),
                option(2L, a, true, null, SalePause.MASTER_SOLD_OUT));

        writer.channelPausesToZeros(1L);

        Map<Long, ProductListingOption> saved = saved();
        assertThat(saved).containsOnlyKeys(1L);
        assertThat(saved.get(1L).getStockQuantity()).isZero();
        assertThat(saved.get(1L).getSalePause()).isNull();
        verify(optionRepository, never()).saveAll(any());
        verify(optionRepository, never()).save(any());
    }

    @Test
    void testFullyPausedIgnoresInactiveOptions() {
        MasterProductOption a = masterOption(100L, 5);
        givenChannelOptions(option(1L, a, true, null, SalePause.CHANNEL),
                option(2L, a, true, null, SalePause.MASTER_SOLD_OUT), option(3L, a, false, null, null));

        assertThat(writer.fullyPaused(1L)).isTrue();

        given(productListingOptionRepository.findByProductListingId(5L))
                .willReturn(List.of(option(3L, a, false, null, null)));

        assertThat(writer.fullyPaused(1L)).isFalse();
    }

    @Test
    void testPauseNewOptionsPausesSwitchedOffOptionToo() {
        MasterProductOption a = masterOption(100L, 5);
        given(productListingOptionRepository.findAllById(List.of(101L, 102L))).willReturn(List.of(
                option(101L, a, false, null, null), option(102L, a, true, null, SalePause.CHANNEL)));

        int changed = writer.pauseNewOptions(List.of(101L, 102L));

        assertThat(changed).isEqualTo(1);
        Map<Long, ProductListingOption> saved = saved();
        assertThat(saved).containsOnlyKeys(101L);
        assertThat(saved.get(101L).getSalePause()).isEqualTo(SalePause.MASTER_SOLD_OUT);
    }

    /** FEATURE_2612_17 / D20: a stopped master is not offered for selling again. */
    @Test
    void testPausedOptionsSkipsStoppedMaster() {
        given(masterProductRepository.findIdsBySaleStatus(List.of(1L), MasterSaleStatus.STOPPED))
                .willReturn(List.of(1L));

        assertThat(writer.pausedOptions(List.of(1L))).isEmpty();
        verify(productListingRepository, never()).findWithSellerByMasterProductIdIn(any());
    }
}
