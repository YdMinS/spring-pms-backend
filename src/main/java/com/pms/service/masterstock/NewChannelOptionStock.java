package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterStockMode;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Stock and sale pause of the channel options born on an ACTUAL master (FEATURE_2612_13 / D81 · D82): call {@link #before} ahead of creating them and {@link #after} once they exist. The push goes through {@link MasterStockRecalculator#pushAfterCommit} like the composition edit (R12). ❌ Do not call it from the composition edit — D78 clears every pause there.
 *
 * <pre>
 * NewChannelOptionStock.Baseline baseline = newChannelOptionStock.before(masterId);
 * ... create the channel options ...
 * newChannelOptionStock.after(baseline, reusedOptionIds);
 * </pre>
 *
 * <p>No {@code @Transactional}: joins the caller's transaction. {@link #before} takes no lock (R17).</p>
 */
@Component
@RequiredArgsConstructor
public class NewChannelOptionStock {

    private final MasterProductRepository masterProductRepository;
    private final ProductListingRepository productListingRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    private final MasterStockRecalculator masterStockRecalculator;
    private final SalePauseWriter salePauseWriter;

    /**
     * The state before the channel options are created.
     *
     * @param actual      the master is ACTUAL — false = {@link #after} does nothing
     * @param fullyPaused D64 before the new options exist
     * @param optionIds   every channel option id of the master before
     * @param stocks      {@link MasterStockRecalculator#snapshot} before
     */
    public record Baseline(Long masterId, boolean actual, boolean fullyPaused, Set<Long> optionIds,
                           Map<Long, Map<Long, Integer>> stocks) {
    }

    /** R17: reads the state before the options are created. No lock is taken. */
    public Baseline before(Long masterId) {
        Optional<MasterProduct> master = masterProductRepository.findById(masterId);
        if (master.isEmpty() || master.get().getStockMode() != MasterStockMode.ACTUAL) {
            return new Baseline(masterId, false, false, Set.of(), Map.of());
        }
        boolean fullyPaused = salePauseWriter.fullyPaused(masterId);
        Set<Long> optionIds = new LinkedHashSet<>();
        optionsOf(masterId).forEach(option -> optionIds.add(option.getId()));
        return new Baseline(masterId, true, fullyPaused, optionIds, masterStockRecalculator.snapshot(masterId));
    }

    /**
     * D81 · D82: the newly attached linked options (reused ones included) take the master's numbers and are pushed after
     * the commit; on a master that was fully paused before, the new ones (not {@code keptOptionIds}) are paused first.
     *
     * @param keptOptionIds reused options — they keep their pause (D82)
     */
    public void after(Baseline baseline, Collection<Long> keptOptionIds) {
        if (!baseline.actual()) {
            return;
        }
        Long masterId = baseline.masterId();
        List<Long> attached = new ArrayList<>();
        for (ProductListingOption option : optionsOf(masterId)) {
            if (option.getMasterProductOption() != null && !baseline.optionIds().contains(option.getId())) {
                attached.add(option.getId());
            }
        }
        if (attached.isEmpty()) {
            return;
        }
        List<Long> fresh = attached.stream().filter(id -> !keptOptionIds.contains(id)).toList();
        // the pause goes first so writeOptionStocks counts the sold-out state with it (D73)
        if (baseline.fullyPaused() && !fresh.isEmpty()) {
            salePauseWriter.pauseNewOptions(fresh);
        }
        masterStockRecalculator.writeOptionStocks(masterId);
        masterStockRecalculator.pushAfterCommit(masterStockRecalculator.changedSince(baseline.stocks(), masterId));
    }

    private List<ProductListingOption> optionsOf(Long masterId) {
        List<ProductListingOption> options = new ArrayList<>();
        for (ProductListing cell : productListingRepository.findByMasterProductId(masterId)) {
            options.addAll(productListingOptionRepository.findByProductListingId(cell.getId()));
        }
        return options;
    }
}
