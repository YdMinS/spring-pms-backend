package com.pms.migration;

import com.pms.repository.ProductRepository;
import com.pms.security.TenantContext;
import com.pms.service.masterstock.ProductActualStockService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Deploy-time switch to product actual stock (FEATURE_2612_13 / D58 · D69 ② · D71 · R14): every component product of
 * an ACTUAL master is turned on as integrated stock, zeros become sale pauses, and the masters are recomputed and
 * pushed.
 *
 * <p><b>Gate</b>: {@code oclyx.migration.product-actual-stock-enabled} (default {@code false}). Turn the property on
 * for the deploy boot, then off. A field gate, not {@code @ConditionalOnProperty}, so "off does nothing" can be tested.
 * Every tenant is switched, whether its stock link is on or off (D71); no ledger row is written.
 *
 * <p>🔴 <b>Non-web context</b>: no JWT at boot, so {@link TenantContext} is set per tenant and cleared in
 * {@code finally} (backend CLAUDE.md §9, same pattern as {@link StockAllocationRebuildRunner}).
 *
 * <p><b>Idempotent</b>: a second run finds no product to turn on. Each tenant is its own transaction (the service's);
 * a failure is logged and the next tenant goes on.
 */
@Slf4j
@Component
public class ProductActualStockMigrationRunner implements ApplicationRunner {

    private final ProductRepository productRepository;
    private final ProductActualStockService productActualStockService;
    private final boolean enabled;

    public ProductActualStockMigrationRunner(ProductRepository productRepository,
                                             ProductActualStockService productActualStockService,
                                             @Value("${oclyx.migration.product-actual-stock-enabled:false}") boolean enabled) {
        this.productRepository = productRepository;
        this.productActualStockService = productActualStockService;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("product actual stock migration disabled");
            return;
        }
        for (Long tenantId : productRepository.findDistinctTenantIds()) {
            try {
                TenantContext.set(tenantId);
                int turnedOn = productActualStockService.migrateCurrentTenant();
                log.info("product actual stock migration: tenant {} turned on {} products", tenantId, turnedOn);
            } catch (RuntimeException e) {
                log.warn("product actual stock migration failed for tenant {}", tenantId, e);
            } finally {
                // ⚠️ thread-pool reuse — a leaked tenant id is cross-tenant data exposure.
                TenantContext.clear();
            }
        }
    }
}
