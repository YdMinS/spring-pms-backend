package com.pms.migration;

import com.pms.repository.ProductRepository;
import com.pms.security.TenantContext;
import com.pms.service.masterstock.ProductActualStockService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** ProductActualStockMigrationRunner (FEATURE_2612_13 R14): the gate and the per-tenant failure skip. */
@ExtendWith(MockitoExtension.class)
class ProductActualStockMigrationRunnerTest {

    @Mock private ProductRepository productRepository;
    @Mock private ProductActualStockService productActualStockService;

    private ProductActualStockMigrationRunner runner(boolean enabled) {
        return new ProductActualStockMigrationRunner(productRepository, productActualStockService, enabled);
    }

    @Test
    void run_disabled_migratesNothing() {
        runner(false).run(null);

        verify(productRepository, never()).findDistinctTenantIds();
        verify(productActualStockService, never()).migrateCurrentTenant();
    }

    @Test
    void run_enabled_migratesEveryTenantAndSkipsFailure() {
        given(productRepository.findDistinctTenantIds()).willReturn(List.of(1L, 2L));
        given(productActualStockService.migrateCurrentTenant())
                .willThrow(new RuntimeException("boom"))
                .willReturn(3);

        assertThatCode(() -> runner(true).run(null)).doesNotThrowAnyException();

        verify(productActualStockService, times(2)).migrateCurrentTenant();
        assertThat(TenantContext.get()).isNull();
    }
}
