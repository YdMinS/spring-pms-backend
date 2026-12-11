package com.pms.migration;

import com.pms.repository.ProductRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.stock.LotLedgerService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** StockAllocationRebuildRunner (FEATURE_2612_06 R17): the gate, the per-product failure skip and the stock link. */
@ExtendWith(MockitoExtension.class)
class StockAllocationRebuildRunnerTest {

    @Mock private ProductRepository productRepository;
    @Mock private StockMovementRepository stockMovementRepository;
    @Mock private PurchaseSettingService purchaseSettingService;
    @Mock private LotLedgerService lotLedgerService;

    private StockAllocationRebuildRunner runner(boolean enabled) {
        return new StockAllocationRebuildRunner(productRepository, stockMovementRepository, purchaseSettingService,
                lotLedgerService, enabled);
    }

    @Test
    void run_disabled_rebuildsNothing() {
        runner(false).run(null);

        verifyNoInteractions(lotLedgerService);
        verify(productRepository, never()).findDistinctTenantIds();
    }

    @Test
    void run_enabled_rebuildsEveryProductAndSkipsFailure() {
        given(productRepository.findDistinctTenantIds()).willReturn(List.of(1L));
        given(purchaseSettingService.isStockLinked()).willReturn(true);
        given(stockMovementRepository.findDistinctProductIds()).willReturn(List.of(7L, 8L));
        willThrow(new RuntimeException("boom")).given(lotLedgerService).rebuild(7L);

        assertThatCode(() -> runner(true).run(null)).doesNotThrowAnyException();

        verify(lotLedgerService, times(1)).rebuild(7L);
        verify(lotLedgerService, times(1)).rebuild(8L);
    }

    @Test
    void run_stockLinkOff_skipsTenant() {
        given(productRepository.findDistinctTenantIds()).willReturn(List.of(1L));
        given(purchaseSettingService.isStockLinked()).willReturn(false);

        runner(true).run(null);

        verify(stockMovementRepository, never()).findDistinctProductIds();
        verify(lotLedgerService, never()).rebuild(any());
    }
}
