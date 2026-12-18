package com.pms.service.masterstock;

import com.pms.domain.MasterStockMode;

import java.util.List;
import java.util.Map;

/**
 * What {@link ProductActualStockService#beforeMerge} took before a product merge, handed back to
 * {@link ProductActualStockService#afterMerge} (FEATURE_2612_13 / R13 · D76).
 *
 * <p>{@code actual} = either product was on actual stock; {@code masterIds} = the masters using either product, master
 * id ascending (locked by {@code beforeMerge}); {@code modesBefore} = their stock mode before the merge. No stock
 * snapshot — the one push is {@link ProductStockSync#recompute}'s (R9).</p>
 */
public record MergeStockPlan(boolean actual, List<Long> masterIds, Map<Long, MasterStockMode> modesBefore) {

    /** Neither product is on actual stock — {@code afterMerge} does nothing. */
    public static final MergeStockPlan NONE = new MergeStockPlan(false, List.of(), Map.of());
}
