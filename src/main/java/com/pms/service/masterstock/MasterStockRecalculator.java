package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterProductOptionItem;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.ProductUnitStock;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionItemRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.ProductUnitStockRepository;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Recomputes ACTUAL-mode option stocks from the product stocks (FEATURE_2612_13 / D9 · D73 · D77) and sends what moved.
 *
 * <p>Flow: {@link #snapshot} (market values before) → {@link #writeOptionStocks} (product stock → master and channel option stock through {@link UnitStockCalculator}) → {@link #changedSince} (what moved). Screen endpoints
 * push synchronously after their commit; order/ledger hooks and composition edits use {@link #pushAfterCommit}.</p>
 *
 * <p>🔴 {@link #lockComponents} is the master component lock (R1); the product stock lock belongs to {@link ProductStockSync}. Never call a marketplace while holding a lock — the push runs after the commit.</p>
 *
 * <p>No {@code @Transactional}: every method joins the caller's transaction.</p>
 *
 * <p>❌ Do not compute product stock → option stock anywhere else.</p>
 *
 * <pre>
 * recalculator.lockComponents(masterId);
 * ... save the composition ...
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
    private final ProductRepository productRepository;
    private final ProductUnitStockRepository productUnitStockRepository;
    /** Looked up on use — the push service reaches the channel adapters (same reason as MasterProductServiceImpl). */
    private final ObjectProvider<ChannelStockPushService> channelStockPushService;
    private final PlatformTransactionManager transactionManager;

    /** R17: pessimistic write lock on the master's component rows, product id ascending. Released at transaction end. */
    public List<MasterProductComponent> lockComponents(Long masterId) {
        return componentRepository.lockByMasterProductId(masterId);
    }

    /** R2: the master has at least one option and every option counts as 0 (D73). */
    public boolean isSoldOut(Long masterId) {
        return MasterStockState.of(optionStocks(masterId)) == MasterStockState.SOLD_OUT;
    }

    /**
     * FEATURE_2612_04 / D22 · R3: rewrites the master's sold-out state from its option stocks. FEATURE_2612_13 / D73: an
     * option whose linked active channel options are all paused counts as 0. Joins the caller's transaction.
     */
    public MasterStockState writeStockState(Long masterId) {
        MasterStockState state = MasterStockState.of(optionStocks(masterId));
        masterProductRepository.updateStockState(masterId, state.name());
        return state;
    }

    /** D73: the stock of every master option, 0 when every linked active channel option of it is paused. */
    private List<Integer> optionStocks(Long masterId) {
        List<MasterProductOption> options = optionRepository.findByMasterProductId(masterId);
        if (options.isEmpty()) {
            return List.of();
        }
        Map<Long, List<ProductListingOption>> activeLinked = new HashMap<>();
        productListingOptionRepository.findByMasterProductOption_IdIn(
                        options.stream().map(MasterProductOption::getId).toList()).stream()
                .filter(cellOption -> Boolean.TRUE.equals(cellOption.getActive()))
                .filter(cellOption -> cellOption.getMasterProductOption() != null)
                .forEach(cellOption -> activeLinked
                        .computeIfAbsent(cellOption.getMasterProductOption().getId(), id -> new ArrayList<>())
                        .add(cellOption));
        List<Integer> stocks = new ArrayList<>();
        for (MasterProductOption option : options) {
            List<ProductListingOption> linked = activeLinked.getOrDefault(option.getId(), List.of());
            boolean fullyPaused = !linked.isEmpty()
                    && linked.stream().allMatch(cellOption -> cellOption.getSalePause() != null);
            stocks.add(fullyPaused ? Integer.valueOf(0) : option.getStockQuantity());
        }
        return stocks;
    }

    /**
     * R11: {@code ACTUAL} when at least one component product keeps an actual stock, else {@code ALWAYS_STOCKED}.
     * Saves only when the value moved. The one writer of {@code master_product.stock_mode}.
     */
    public MasterStockMode refreshStockMode(Long masterId) {
        boolean actual = componentRepository.findWithProductByMasterProductIdIn(List.of(masterId)).stream()
                .anyMatch(component -> component.getProduct() != null && component.getProduct().isActualStock());
        MasterStockMode mode = actual ? MasterStockMode.ACTUAL : MasterStockMode.ALWAYS_STOCKED;
        masterProductRepository.findById(masterId)
                .filter(master -> master.getStockMode() != mode)
                .ifPresent(master -> masterProductRepository.save(master.toBuilder().stockMode(mode).build()));
        return mode;
    }

    /**
     * R12: the master became ALWAYS_STOCKED — empties every master option stock and every linked channel option stock
     * (only the ones that differ are saved), then rewrites the sold-out state.
     */
    public void clearOptionStocks(Long masterId) {
        List<MasterProductOption> options = optionRepository.findByMasterProductId(masterId);
        List<MasterProductOption> masterChanged = options.stream()
                .filter(option -> option.getStockQuantity() != null)
                .map(option -> option.toBuilder().stockQuantity(null).build())
                .toList();
        if (!masterChanged.isEmpty()) {
            optionRepository.saveAll(masterChanged);
        }
        List<ProductListingOption> channelChanged = new ArrayList<>();
        for (ProductListing cell : productListingRepository.findByMasterProductId(masterId)) {
            productListingOptionRepository.findByProductListingId(cell.getId()).stream()
                    .filter(cellOption -> cellOption.getMasterProductOption() != null)
                    .filter(cellOption -> cellOption.getStockQuantity() != null)
                    .forEach(cellOption -> channelChanged.add(cellOption.toBuilder().stockQuantity(null).build()));
        }
        if (!channelChanged.isEmpty()) {
            productListingOptionRepository.saveAll(channelChanged);
        }
        writeStockState(masterId);
    }

    /**
     * Market value of every active channel option of the master, by listing id → option id. The sale status is queried,
     * not read from the entity: this also runs outside a transaction and right after the column changed (FEATURE_2612_17).
     */
    public Map<Long, Map<Long, Integer>> snapshot(Long masterId) {
        MasterSaleStatus saleStatus = masterProductRepository
                .findIdsBySaleStatus(List.of(masterId), MasterSaleStatus.STOPPED).isEmpty()
                ? MasterSaleStatus.SELLING : MasterSaleStatus.STOPPED;
        return MasterChannelStocks.allMarketStocks(productListingRepository, productListingOptionRepository,
                masterId, optionRepository.findByMasterProductId(masterId), saleStatus);
    }

    /**
     * R3 · R4: the master option value for {@code quantityByProduct} from this master's actual-stock components. null =
     * none of the option's products is actual (D77 · D80 ④).
     */
    public Integer masterOptionStock(Long masterId, Map<Long, Integer> quantityByProduct) {
        Numbers numbers = loadNumbers(quantityByProduct == null ? Set.of() : quantityByProduct.keySet());
        if (numbers.actual().isEmpty()) {
            return null;
        }
        return masterValue(numbers, quantityByProduct, listingSellerIds(productListingRepository.findByMasterProductId(masterId)));
    }

    /**
     * ACTUAL masters only (FEATURE_2612_13 / R3 · R4): writes the computed value into every master option and every linked
     * channel option whose stored value differs. All-integrated option = master value, channel numbers emptied; an option
     * with a per-seller product = per seller (channel = its seller's value, master = the sum over the channels' sellers).
     * The sale pause is read-only here. ALWAYS_STOCKED (or a missing master) = 0, nothing written.
     *
     * @return number of master options + channel options saved
     */
    public int writeOptionStocks(Long masterId) {
        Optional<MasterProduct> master = masterProductRepository.findById(masterId);
        if (master.isEmpty() || master.get().getStockMode() != MasterStockMode.ACTUAL) {
            return 0;
        }
        List<MasterProductOption> options = optionRepository.findByMasterProductId(masterId);
        int saved = 0;
        if (!options.isEmpty()) {
            Map<Long, Map<Long, Integer>> vectorByOption = optionItemRepository
                    .findByOptionIdIn(options.stream().map(MasterProductOption::getId).toList()).stream()
                    .collect(Collectors.groupingBy(item -> item.getOption().getId(),
                            Collectors.toMap(item -> item.getProduct().getId(), MasterProductOptionItem::getQuantity)));
            Set<Long> productIds = new LinkedHashSet<>();
            vectorByOption.values().forEach(vector -> productIds.addAll(vector.keySet()));
            Numbers numbers = loadNumbers(productIds);
            List<ProductListing> cells = productListingRepository.findByMasterProductId(masterId);
            Set<Long> sellerIds = listingSellerIds(cells);
            Map<Long, Integer> masterValues = new HashMap<>();
            Map<Long, Boolean> perSellerByOption = new HashMap<>();
            for (MasterProductOption option : options) {
                Map<Long, Integer> vector = vectorByOption.getOrDefault(option.getId(), Map.of());
                Integer value = hasActual(numbers, vector) ? masterValue(numbers, vector, sellerIds) : null;
                masterValues.put(option.getId(), value);
                perSellerByOption.put(option.getId(), perSeller(numbers, vector));
                if (!Objects.equals(option.getStockQuantity(), value)) {
                    optionRepository.save(option.toBuilder().stockQuantity(value).build());
                    saved++;
                }
            }
            List<ProductListingOption> channelChanged = new ArrayList<>();
            for (ProductListing cell : cells) {
                Long sellerId = cell.getSeller() == null ? null : cell.getSeller().getId();
                for (ProductListingOption cellOption : productListingOptionRepository.findByProductListingId(cell.getId())) {
                    MasterProductOption linked = cellOption.getMasterProductOption();
                    if (linked == null || !masterValues.containsKey(linked.getId())) {
                        continue;
                    }
                    Map<Long, Integer> vector = vectorByOption.getOrDefault(linked.getId(), Map.of());
                    Integer value = Boolean.TRUE.equals(perSellerByOption.get(linked.getId()))
                            ? sellerValue(numbers, vector, sellerId)
                            : null;
                    if (!Objects.equals(cellOption.getStockQuantity(), value)) {
                        channelChanged.add(cellOption.toBuilder().stockQuantity(value).build());
                    }
                }
            }
            if (!channelChanged.isEmpty()) {
                productListingOptionRepository.saveAll(channelChanged);
                saved += channelChanged.size();
            }
        }
        writeStockState(masterId);
        return saved;
    }

    /** The actual-stock products among {@code productIds} and their stock rows. */
    private record Numbers(Map<Long, Product> actual, Map<Long, Integer> integrated,
                           Map<Long, Map<Long, Integer>> bySeller) {
    }

    private Numbers loadNumbers(Collection<Long> productIds) {
        Map<Long, Product> actual = new HashMap<>();
        if (!productIds.isEmpty()) {
            productRepository.findAllById(productIds).stream()
                    .filter(Product::isActualStock)
                    .forEach(product -> actual.put(product.getId(), product));
        }
        Map<Long, Integer> integrated = new HashMap<>();
        Map<Long, Map<Long, Integer>> bySeller = new HashMap<>();
        if (!actual.isEmpty()) {
            for (ProductUnitStock row : productUnitStockRepository.findByProductIdIn(actual.keySet())) {
                Long productId = row.getProduct().getId();
                if (row.getSeller() == null) {
                    integrated.put(productId, row.getUnitStock());
                } else {
                    bySeller.computeIfAbsent(productId, id -> new HashMap<>())
                            .put(row.getSeller().getId(), row.getUnitStock());
                }
            }
        }
        return new Numbers(actual, integrated, bySeller);
    }

    private static boolean hasActual(Numbers numbers, Map<Long, Integer> vector) {
        return vector.keySet().stream().anyMatch(numbers.actual()::containsKey);
    }

    /** R3: at least one actual product of the option is per seller. */
    private static boolean perSeller(Numbers numbers, Map<Long, Integer> vector) {
        return vector.keySet().stream()
                .map(numbers.actual()::get)
                .anyMatch(product -> product != null && product.isStockPerSeller());
    }

    /** R3 · R4: integrated = the integrated value; per seller = the sum of the sellers' values (no seller = 0). */
    private static Integer masterValue(Numbers numbers, Map<Long, Integer> vector, Set<Long> sellerIds) {
        if (!perSeller(numbers, vector)) {
            return UnitStockCalculator.optionStock(sellerNumbers(numbers, vector, null), vector);
        }
        int sum = 0;
        for (Long sellerId : sellerIds) {
            Integer value = sellerValue(numbers, vector, sellerId);
            sum += value == null ? 0 : value;
        }
        return sum;
    }

    private static Integer sellerValue(Numbers numbers, Map<Long, Integer> vector, Long sellerId) {
        return UnitStockCalculator.optionStock(sellerNumbers(numbers, vector, sellerId), vector);
    }

    /** R3: product id → number for this seller (an integrated product gives its one number; a missing row = 0). */
    private static Map<Long, Integer> sellerNumbers(Numbers numbers, Map<Long, Integer> vector, Long sellerId) {
        Map<Long, Integer> result = new HashMap<>();
        for (Long productId : vector.keySet()) {
            Product product = numbers.actual().get(productId);
            if (product == null) {
                continue;
            }
            int number = product.isStockPerSeller()
                    ? numbers.bySeller().getOrDefault(productId, Map.of()).getOrDefault(sellerId, 0)
                    : numbers.integrated().getOrDefault(productId, 0);
            result.put(productId, number);
        }
        return result;
    }

    private static Set<Long> listingSellerIds(List<ProductListing> cells) {
        Set<Long> sellerIds = new LinkedHashSet<>();
        cells.stream().filter(cell -> cell.getSeller() != null).forEach(cell -> sellerIds.add(cell.getSeller().getId()));
        return sellerIds;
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
