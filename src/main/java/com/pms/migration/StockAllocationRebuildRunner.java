package com.pms.migration;

import com.pms.repository.ProductRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.security.TenantContext;
import com.pms.service.PurchaseSettingService;
import com.pms.service.stock.LotLedgerService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Deploy-time rebuild of every product's pieces (FEATURE_2612_06 D38 · D42 · R17): changeset 140 copies the old
 * sources into {@code stock_allocation}; this runner then calls {@link LotLedgerService#rebuild} for every product of
 * every tenant whose stock link is on (D32).
 *
 * <p><b>Gate</b>: {@code oclyx.migration.stock-allocation-rebuild-enabled} (default {@code false}). Turn the property on
 * for the deploy boot, then off. A field gate, not {@code @ConditionalOnProperty}, so "off does nothing" can be tested.
 *
 * <p>🔴 <b>Non-web context</b>: no JWT at boot, so {@link TenantContext} is set per tenant and cleared in
 * {@code finally} (backend CLAUDE.md §9, same pattern as {@link OrderAmountBackfillRunner}).
 *
 * <p><b>Idempotent</b>: a second run writes the same pieces. Each product is its own transaction (the service's); a
 * failure is logged and the next product goes on.
 */
@Slf4j
@Component
public class StockAllocationRebuildRunner implements ApplicationRunner {

    private final ProductRepository productRepository;
    private final StockMovementRepository stockMovementRepository;
    private final PurchaseSettingService purchaseSettingService;
    private final LotLedgerService lotLedgerService;
    private final boolean enabled;

    public StockAllocationRebuildRunner(ProductRepository productRepository,
                                        StockMovementRepository stockMovementRepository,
                                        PurchaseSettingService purchaseSettingService,
                                        LotLedgerService lotLedgerService,
                                        @Value("${oclyx.migration.stock-allocation-rebuild-enabled:false}") boolean enabled) {
        this.productRepository = productRepository;
        this.stockMovementRepository = stockMovementRepository;
        this.purchaseSettingService = purchaseSettingService;
        this.lotLedgerService = lotLedgerService;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("stock allocation rebuild disabled");
            return;
        }
        for (Long tenantId : productRepository.findDistinctTenantIds()) {
            try {
                TenantContext.set(tenantId);
                if (!purchaseSettingService.isStockLinked()) {
                    continue;                                                   // D32
                }
                int rebuilt = 0;
                int failed = 0;
                for (Long id : stockMovementRepository.findDistinctProductIds()) {
                    try {
                        lotLedgerService.rebuild(id);
                        rebuilt++;
                    } catch (RuntimeException e) {
                        failed++;
                        log.warn("stock allocation rebuild failed for product {}", id, e);
                    }
                }
                log.info("stock allocation rebuild: tenant {} rebuilt {} products, {} failed", tenantId, rebuilt, failed);
            } finally {
                // ⚠️ thread-pool reuse — a leaked tenant id is cross-tenant data exposure.
                TenantContext.clear();
            }
        }
    }
}
