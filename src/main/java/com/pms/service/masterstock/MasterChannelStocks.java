package com.pms.service.masterstock;

import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.service.listing.ListingStockPolicy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The market stock of a master's channel options — compare before/after and clamp (FEATURE_2611_19 / D27 · 102/D5,
 * moved here from {@code MasterProductServiceImpl} by FEATURE_2612_03 so the master stock endpoints share it).
 *
 * <p>Market value = {@link ListingStockPolicy#resolve} (0 for a stopped master, else channel ?? master ?? 9999). Only
 * <b>active</b> channel options are compared; a value that stayed the same is not sent (D10). Channel stock never exceeds the master's (102/D5).</p>
 *
 * <p>❌ Do not re-implement these comparisons in a private method — the one channel stock comparison lives here.</p>
 */
public final class MasterChannelStocks {

    private MasterChannelStocks() {
    }

    /**
     * Is this cell option linked to that master option (2609_22/D1)? ⚠️ Reads the FK's id only — safe on a
     * LAZY proxy, so no extra query per option.
     */
    public static boolean linkedTo(ProductListingOption cellOption, Long masterOptionId) {
        MasterProductOption linked = cellOption.getMasterProductOption();
        return linked != null && linked.getId().equals(masterOptionId);
    }

    /**
     * FEATURE_2611_19 / D27: the market stock ({@link ListingStockPolicy#resolve} — 0 for a stopped master, else
     * channel ?? master ?? 9999) of every <b>active</b> channel option linked to {@code masterOption}, by listing id → option id.
     */
    public static Map<Long, Map<Long, Integer>> marketStocks(ProductListingRepository listings,
                                                             ProductListingOptionRepository listingOptions,
                                                             Long masterId, MasterProductOption masterOption,
                                                             MasterSaleStatus saleStatus) {
        Map<Long, Map<Long, Integer>> byListing = new LinkedHashMap<>();
        for (ProductListing cell : listings.findByMasterProductId(masterId)) {
            Map<Long, Integer> stocks = new LinkedHashMap<>();
            listingOptions.findByProductListingId(cell.getId()).stream()
                    .filter(cellOption -> linkedTo(cellOption, masterOption.getId()))
                    .filter(cellOption -> Boolean.TRUE.equals(cellOption.getActive()))
                    .forEach(cellOption -> stocks.put(cellOption.getId(),
                            ListingStockPolicy.resolve(cellOption, masterOption, saleStatus)));
            if (!stocks.isEmpty()) {
                byListing.put(cell.getId(), stocks);
            }
        }
        return byListing;
    }

    /**
     * FEATURE_2612_03: the market stock of <b>every active</b> channel option of the master (linked and channel-only),
     * by listing id → option id. A linked option resolves against its master option from {@code masterOptions}; a
     * channel-only option (or one whose master option is not in the list) resolves against null. A stopped master gives 0
     * for every option (FEATURE_2612_17 / D10).
     */
    public static Map<Long, Map<Long, Integer>> allMarketStocks(ProductListingRepository listings,
                                                                ProductListingOptionRepository listingOptions,
                                                                Long masterId, List<MasterProductOption> masterOptions,
                                                                MasterSaleStatus saleStatus) {
        Map<Long, MasterProductOption> masterOptionById = new LinkedHashMap<>();
        masterOptions.forEach(option -> masterOptionById.put(option.getId(), option));
        Map<Long, Map<Long, Integer>> byListing = new LinkedHashMap<>();
        for (ProductListing cell : listings.findByMasterProductId(masterId)) {
            Map<Long, Integer> stocks = new LinkedHashMap<>();
            listingOptions.findByProductListingId(cell.getId()).stream()
                    .filter(cellOption -> Boolean.TRUE.equals(cellOption.getActive()))
                    .forEach(cellOption -> {
                        MasterProductOption linked = cellOption.getMasterProductOption();
                        MasterProductOption master = linked == null ? null : masterOptionById.get(linked.getId());
                        stocks.put(cellOption.getId(), ListingStockPolicy.resolve(cellOption, master, saleStatus));
                    });
            if (!stocks.isEmpty()) {
                byListing.put(cell.getId(), stocks);
            }
        }
        return byListing;
    }

    /** FEATURE_2611_19 / D27: the options whose market stock moved (a stock that stayed the same is not sent). */
    public static Map<Long, List<Long>> changedStocks(Map<Long, Map<Long, Integer>> before,
                                                      Map<Long, Map<Long, Integer>> after) {
        Map<Long, List<Long>> changed = new LinkedHashMap<>();
        after.forEach((listingId, stocks) -> {
            Map<Long, Integer> old = before.getOrDefault(listingId, Map.of());
            List<Long> moved = stocks.entrySet().stream()
                    .filter(e -> !Objects.equals(old.get(e.getKey()), e.getValue()))
                    .map(Map.Entry::getKey)
                    .toList();
            if (!moved.isEmpty()) {
                changed.put(listingId, moved);
            }
        });
        return changed;
    }

    /**
     * 102/D5: a channel's stock may never exceed the master's, so lowering the master pulls every channel
     * option that sits above the new ceiling down to it. Returns how many channel options were lowered.
     *
     * <p>FEATURE_2611_19 / D10: the lowered stock is sent to the market by MasterProductServiceImpl#updateOption after
     * the save commits (with every other changed one — D27); the count travels back in the response. The matching axis
     * is {@code master_product_option_id} (2609_22/D1) — the same one MasterProductServiceImpl#resyncChannels uses; do
     * not invent a second one.</p>
     */
    public static int clampChannelStocks(ProductListingRepository listings,
                                         ProductListingOptionRepository listingOptions,
                                         Long masterId, MasterProductOption updated) {
        int ceiling = ListingStockPolicy.ceiling(updated);
        List<ProductListingOption> clamped = new ArrayList<>();
        for (ProductListing cell : listings.findByMasterProductId(masterId)) {
            listingOptions.findByProductListingId(cell.getId()).stream()
                    .filter(cellOption -> linkedTo(cellOption, updated.getId()))
                    .filter(cellOption -> cellOption.getStockQuantity() != null
                            && cellOption.getStockQuantity() > ceiling)
                    .forEach(cellOption -> clamped.add(cellOption.toBuilder().stockQuantity(ceiling).build()));
        }
        if (clamped.isEmpty()) {
            return 0;   // nothing above the ceiling → no save at all
        }
        listingOptions.saveAll(clamped);
        return clamped.size();
    }
}
