package com.pms.service.masterstock;

import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockState;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.dto.response.SoldOutChannelLine;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.service.listing.ListingStockPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the computed sold-out state of masters and their sold-out channels (FEATURE_2612_16 / D6 · D9 · D18 · D20).
 *
 * <p>Read only. The state rule lives in the JPQL constants of {@link MasterProductRepository} — this class only asks
 * it. Both reads are queries, so they see the database and not a stale managed entity.</p>
 *
 * <pre>
 * Map&lt;Long, MasterStockState&gt; states = masterStockStateReader.states(masterIds);
 * Map&lt;Long, List&lt;SoldOutChannelLine&gt;&gt; channels = masterStockStateReader.soldOutChannels(partialMasterIds);
 * </pre>
 *
 * <p>❌ Do not read the stored state of the {@code MasterProduct} entity for a response or a release check.</p>
 */
@Component
@RequiredArgsConstructor
public class MasterStockStateReader {

    private final MasterProductRepository masterProductRepository;
    private final ProductListingOptionRepository productListingOptionRepository;

    /**
     * Master id → state, one value for every given id: STOPPED first (FEATURE_2612_17 / D8), then SOLD_OUT, PARTIAL,
     * else IN_STOCK.
     */
    public Map<Long, MasterStockState> states(Collection<Long> masterIds) {
        Map<Long, MasterStockState> result = new HashMap<>();
        if (masterIds == null || masterIds.isEmpty()) {
            return result;
        }
        masterIds.forEach(id -> result.put(id, MasterStockState.IN_STOCK));
        masterProductRepository.findIdsByStockState(masterIds, MasterStockState.PARTIAL.name())
                .forEach(id -> result.put(id, MasterStockState.PARTIAL));
        masterProductRepository.findIdsByStockState(masterIds, MasterStockState.SOLD_OUT.name())
                .forEach(id -> result.put(id, MasterStockState.SOLD_OUT));
        masterProductRepository.findIdsByStockState(masterIds, MasterStockState.STOPPED.name())
                .forEach(id -> result.put(id, MasterStockState.STOPPED));
        return result;
    }

    /**
     * Master id → its channels with at least one sold-out option, listing id ascending. A master without one is absent
     * from the map.
     */
    public Map<Long, List<SoldOutChannelLine>> soldOutChannels(Collection<Long> masterIds) {
        Map<Long, List<SoldOutChannelLine>> result = new HashMap<>();
        if (masterIds == null || masterIds.isEmpty()) {
            return result;
        }
        Map<Long, List<ProductListingOption>> byListing = new LinkedHashMap<>();
        for (ProductListingOption option : productListingOptionRepository.findCountedByMasterIdIn(masterIds)) {
            byListing.computeIfAbsent(option.getProductListing().getId(), id -> new ArrayList<>()).add(option);
        }
        for (List<ProductListingOption> options : byListing.values()) {
            int soldOut = (int) options.stream()
                    .filter(option -> ListingStockPolicy.resolve(option, option.getMasterProductOption(),
                            MasterSaleStatus.SELLING) == 0)
                    .count();
            if (soldOut == 0) {
                continue;
            }
            ProductListing listing = options.get(0).getProductListing();
            result.computeIfAbsent(listing.getMasterProduct().getId(), id -> new ArrayList<>())
                    .add(new SoldOutChannelLine(listing.getId(), listing.getPlatform().name(),
                            listing.getSeller().getSellerName(), options.size(), soldOut));
        }
        return result;
    }
}
