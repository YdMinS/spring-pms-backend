package com.pms.service.masterstock;

import com.pms.domain.Product;
import com.pms.domain.ProductUnitStock;
import com.pms.dto.response.SellerStockLine;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.ProductUnitStockRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads the stored actual-stock numbers of products for the screens (FEATURE_2612_13 / D32 · D48 · D80 ②).
 *
 * <p>Read only — the numbers are computed and written by {@link ProductStockSync} alone. A switched-off product, or a
 * product of the other counting method, is absent from the returned map.</p>
 *
 * <pre>
 * Map&lt;Long, Integer&gt; integrated = productStockReader.integratedStocks(productIds);
 * Map&lt;Long, List&lt;SellerStockLine&gt;&gt; perSeller = productStockReader.sellerStocks(productIds);
 * </pre>
 *
 * <p>❌ Do not compute a number here.</p>
 */
@Component
@RequiredArgsConstructor
public class ProductStockReader {

    private final ProductUnitStockRepository productUnitStockRepository;
    private final MasterProductComponentRepository componentRepository;

    /** Integrated actual-stock product → its one number (the row without a seller). */
    public Map<Long, Integer> integratedStocks(Collection<Long> productIds) {
        Map<Long, Integer> result = new HashMap<>();
        if (productIds == null || productIds.isEmpty()) {
            return result;
        }
        for (ProductUnitStock row : productUnitStockRepository.findWithSellerByProductIdIn(productIds)) {
            Product product = row.getProduct();
            if (row.getSeller() == null && product.isActualStock() && !product.isStockPerSeller()) {
                result.put(product.getId(), row.getUnitStock());
            }
        }
        return result;
    }

    /**
     * Per-seller actual-stock product → the numbers of the sellers that have a listing on a master using the product
     * (D80 ②), seller id ascending.
     */
    public Map<Long, List<SellerStockLine>> sellerStocks(Collection<Long> productIds) {
        Map<Long, List<SellerStockLine>> result = new LinkedHashMap<>();
        if (productIds == null || productIds.isEmpty()) {
            return result;
        }
        List<ProductUnitStock> rows = productUnitStockRepository.findWithSellerByProductIdIn(productIds).stream()
                .filter(row -> row.getSeller() != null
                        && row.getProduct().isActualStock() && row.getProduct().isStockPerSeller())
                .toList();
        if (rows.isEmpty()) {
            return result;
        }
        Map<Long, Set<Long>> listingSellers = new HashMap<>();
        for (Object[] pair : componentRepository.findListingSellersByProductIdIn(productIds)) {
            listingSellers.computeIfAbsent((Long) pair[0], id -> new HashSet<>()).add((Long) pair[1]);
        }
        for (ProductUnitStock row : rows) {
            Long productId = row.getProduct().getId();
            if (listingSellers.getOrDefault(productId, Set.of()).contains(row.getSeller().getId())) {
                result.computeIfAbsent(productId, id -> new ArrayList<>()).add(new SellerStockLine(
                        row.getSeller().getId(), row.getSeller().getSellerName(), row.getUnitStock()));
            }
        }
        result.values().forEach(lines -> lines.sort(Comparator.comparing(SellerStockLine::sellerId)));
        return result;
    }
}
