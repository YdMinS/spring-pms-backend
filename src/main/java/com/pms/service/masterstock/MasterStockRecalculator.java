package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterProductOptionItem;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionItemRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.service.listing.ChannelStockPushService;
import com.pms.service.listing.StockPushLine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Recomputes ACTUAL-mode option stocks from unit stock and sends what moved (FEATURE_2612_03 / D26 · D32 · R10 · R11).
 *
 * <p>Flow: {@link #snapshot} (market values before) → {@link #writeOptionStocks} (unit stock → option stock through
 * {@link UnitStockCalculator}, clamping the linked channels) → {@link #changedSince} (what moved). Screen endpoints
 * push synchronously after their commit; order/ledger hooks and composition edits use {@link #pushAfterCommit}.</p>
 *
 * <p>🔴 {@link #lockComponents} is the only lock on unit stock (D46 · R17): every change of unit stock or shortage takes
 * it first, masters in id order. Never call a marketplace while holding it — the push runs after the commit.</p>
 *
 * <p>No {@code @Transactional}: every method joins the caller's transaction.</p>
 *
 * <p>❌ Do not compute unit stock → option stock anywhere else.</p>
 *
 * <pre>
 * recalculator.lockComponents(masterId);
 * ... save unit stock ...
 * recalculator.pushAfterCommit(recalculator.recalculate(masterId));
 * </pre>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MasterStockRecalculator {

    private final MasterProductRepository masterProductRepository;
    private final MasterProductComponentRepository componentRepository;
    private final MasterProductOptionRepository optionRepository;
    private final MasterProductOptionItemRepository optionItemRepository;
    private final ProductListingRepository productListingRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    /** Looked up on use — the push service reaches the channel adapters (same reason as MasterProductServiceImpl). */
    private final ObjectProvider<ChannelStockPushService> channelStockPushService;
    private final PlatformTransactionManager transactionManager;

    /** R17: pessimistic write lock on the master's component rows, product id ascending. Released at transaction end. */
    public List<MasterProductComponent> lockComponents(Long masterId) {
        return componentRepository.lockByMasterProductId(masterId);
    }

    /** Product id → unit stock of the master's components (a null unit stock is left out). */
    public Map<Long, Integer> unitsByProduct(Long masterId) {
        Map<Long, Integer> units = new LinkedHashMap<>();
        for (MasterProductComponent component : componentRepository.findByMasterProductId(masterId)) {
            if (component.getUnitStock() != null) {
                units.put(component.getProduct().getId(), component.getUnitStock());
            }
        }
        return units;
    }

    /** R2: the master has at least one option and every option stock is 0. */
    public boolean isSoldOut(Long masterId) {
        return MasterStockState.of(optionStocks(masterId)) == MasterStockState.SOLD_OUT;
    }

    /**
     * FEATURE_2612_04 / D22 · R3: rewrites the master's sold-out state from its option stocks. Joins the caller's
     * transaction.
     */
    public MasterStockState writeStockState(Long masterId) {
        MasterStockState state = MasterStockState.of(optionStocks(masterId));
        masterProductRepository.updateStockState(masterId, state.name());
        return state;
    }

    private List<Integer> optionStocks(Long masterId) {
        return optionRepository.findByMasterProductId(masterId).stream()
                .map(MasterProductOption::getStockQuantity)
                .toList();
    }

    /** Market value of every active channel option of the master, by listing id → option id. */
    public Map<Long, Map<Long, Integer>> snapshot(Long masterId) {
        return MasterChannelStocks.allMarketStocks(productListingRepository, productListingOptionRepository,
                masterId, optionRepository.findByMasterProductId(masterId));
    }

    /**
     * ACTUAL masters only: writes the computed stock into every option whose stored value differs, and clamps the
     * linked channels to it. ALWAYS_STOCKED (or a missing master) = 0, nothing written.
     *
     * @return number of options saved
     */
    public int writeOptionStocks(Long masterId) {
        Optional<MasterProduct> master = masterProductRepository.findById(masterId);
        if (master.isEmpty() || master.get().getStockMode() != MasterStockMode.ACTUAL) {
            return 0;
        }
        List<MasterProductOption> options = optionRepository.findByMasterProductId(masterId);
        if (options.isEmpty()) {
            return 0;
        }
        Map<Long, Integer> units = unitsByProduct(masterId);
        Map<Long, Map<Long, Integer>> vectorByOption = optionItemRepository
                .findByOptionIdIn(options.stream().map(MasterProductOption::getId).toList()).stream()
                .collect(Collectors.groupingBy(item -> item.getOption().getId(),
                        Collectors.toMap(item -> item.getProduct().getId(), MasterProductOptionItem::getQuantity)));
        int saved = 0;
        for (MasterProductOption option : options) {
            int stock = UnitStockCalculator.optionStock(units, vectorByOption.getOrDefault(option.getId(), Map.of()));
            if (Objects.equals(option.getStockQuantity(), stock)) {
                continue;
            }
            MasterProductOption updated = optionRepository.save(option.toBuilder().stockQuantity(stock).build());
            MasterChannelStocks.clampChannelStocks(productListingRepository, productListingOptionRepository,
                    masterId, updated);
            saved++;
        }
        if (saved > 0) {
            writeStockState(masterId);
        }
        return saved;
    }

    /** {@link #snapshot} → {@link #writeOptionStocks} → {@link #changedSince}. */
    public Map<Long, List<Long>> recalculate(Long masterId) {
        Map<Long, Map<Long, Integer>> before = snapshot(masterId);
        writeOptionStocks(masterId);
        return changedSince(before, masterId);
    }

    /** The channel options whose market value moved since {@code before}, by listing id. */
    public Map<Long, List<Long>> changedSince(Map<Long, Map<Long, Integer>> before, Long masterId) {
        return MasterChannelStocks.changedStocks(before, snapshot(masterId));
    }

    /**
     * Sends {@code targets} after the current transaction commits (right away when no synchronization is active), in
     * a new transaction. A market failure is logged only — never thrown (D34).
     */
    public void pushAfterCommit(Map<Long, List<Long>> targets) {
        if (targets == null || targets.isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    pushQuietly(targets);
                }
            });
        } else {
            pushQuietly(targets);
        }
    }

    private void pushQuietly(Map<Long, List<Long>> targets) {
        try {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            List<StockPushLine> lines = template.execute(status -> channelStockPushService.getObject().push(targets));
            log.info("master stock push: {} line(s) for listings {}", lines == null ? 0 : lines.size(), targets.keySet());
        } catch (RuntimeException e) {
            log.warn("master stock push failed for listings {}: {}", targets.keySet(), e.getMessage());
        }
    }
}
