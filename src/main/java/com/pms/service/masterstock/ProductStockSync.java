package com.pms.service.masterstock;

import com.pms.domain.MasterUnitShortage;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.Product;
import com.pms.domain.ProductUnitStock;
import com.pms.domain.SalePause;
import com.pms.domain.Seller;
import com.pms.dto.response.StockBalanceView;
import com.pms.dto.response.StockOutSumView;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterUnitShortageRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.ProductUnitStockRepository;
import com.pms.repository.SellerRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.stock.OrderLineExpander;
import com.pms.service.stock.StockLedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The one place that computes the stock number of an actual-stock product (FEATURE_2612_13 / D1 · D2 · D11 · D12 · D13 ·
 * D36 · D37 · D40 · D42 · D65 · D66 · R1 · R2 · R5 · R7 · R8).
 *
 * <p>Number = ledger balance (sellers' positive rows only) − order share, never below 0 — the missing units become
 * shortage records on the latest unshipped lines. Order share = every line created since the product was switched on:
 * (before shipping = ordered − cancelled · after shipping = ordered) × the option's quantity of the product − what was
 * already confirmed out for that line, never below 0. Integrated = one number for every seller; per seller = one number
 * per seller (the line's seller = its order account's seller).</p>
 *
 * <p>Flow: lock the product stock rows (R1 — after any master component lock the caller holds) → compute → save the
 * rows that moved → rewrite the shortage records → recompute every ACTUAL master using the products and push after the
 * commit. A rise (R5) clears the 「마스터 품절」 pause of a fully paused master (D65); a human save also collects the
 * pauses still left for the response (D66 · R7).</p>
 *
 * <p>Callers: {@code LotLedgerServiceImpl.rebuild} (every ledger save, human) and {@code MasterUnitStockAdjuster}
 * (new order line · cancel quantity, not human). No {@code @Transactional}: joins the caller's transaction.</p>
 *
 * <pre>
 * productStockSync.recompute(List.of(productId), true);   // a ledger save from a screen
 * productStockSync.recompute(lineProductIds, false);      // order sync / cancel
 * </pre>
 *
 * <p>❌ Do not compute a product stock number anywhere else. ❌ Do not take the master component lock here (R1). ❌ Do
 * not inject {@code StockLedgerService} directly or depend on {@code LotLedgerService} — that is a cycle.</p>
 */
@Component
@RequiredArgsConstructor
public class ProductStockSync {

    private final ProductRepository productRepository;
    private final ProductUnitStockRepository productUnitStockRepository;
    private final SellerRepository sellerRepository;
    private final StockMovementRepository stockMovementRepository;
    /** Looked up on use — StockLedgerServiceImpl → LotLedgerService → ProductStockSync would be a cycle. */
    private final ObjectProvider<StockLedgerService> stockLedgerService;
    private final OrderLineRepository orderLineRepository;
    private final OrderLineExpander orderLineExpander;
    private final MasterProductComponentRepository componentRepository;
    private final MasterUnitShortageRepository shortageRepository;
    private final MasterStockRecalculator masterStockRecalculator;
    private final SalePauseWriter salePauseWriter;
    private final PausedOptionCollector pausedOptionCollector;

    /** One stock row key: seller null = integrated. */
    private record Key(Long productId, Long sellerId) {
    }

    /** One order line's share of one product. */
    private record LineShare(OrderLine line, Long sellerId, int share) {
    }

    /** A computed number and the shortage records it leaves. */
    private record Settled(int number, List<MasterUnitShortage> shortages) {
    }

    /**
     * Recomputes the numbers of the actual-stock products among {@code productIds} and every ACTUAL master using them.
     *
     * @param human true = a screen save (ledger) — paused options left after a rise go to the response (R7)
     */
    public void recompute(Collection<Long> productIds, boolean human) {
        if (productIds == null || productIds.isEmpty()) {
            return;
        }
        List<Product> products = productRepository.findAllById(new TreeSet<>(productIds)).stream()
                .filter(Product::isActualStock)
                .sorted(Comparator.comparing(Product::getId))
                .toList();
        if (products.isEmpty()) {
            return;
        }
        List<Long> actualIds = products.stream().map(Product::getId).toList();

        // R1: lock first — the old numbers are read only from the locked rows
        Map<Key, ProductUnitStock> oldRows = new LinkedHashMap<>();
        for (ProductUnitStock row : productUnitStockRepository.lockByProductIdIn(actualIds)) {
            oldRows.put(new Key(row.getProduct().getId(), row.getSeller() == null ? null : row.getSeller().getId()), row);
        }
        List<Seller> sellers = products.stream().anyMatch(Product::isStockPerSeller)
                ? sellerRepository.findAll(Sort.by("id"))
                : List.of();

        Map<Key, Integer> newValues = new LinkedHashMap<>();
        Map<Long, List<MasterUnitShortage>> shortagesByProduct = new LinkedHashMap<>();
        for (Product product : products) {
            List<MasterUnitShortage> productShortages = shortagesByProduct.computeIfAbsent(product.getId(),
                    id -> new ArrayList<>());
            Map<Long, Long> balanceBySeller = balances(product.getId());
            List<LineShare> shares = lineShares(product);
            if (product.isStockPerSeller()) {
                for (Seller seller : sellers) {
                    long balance = balanceBySeller.getOrDefault(seller.getId(), 0L);
                    List<LineShare> sellerShares = shares.stream()
                            .filter(share -> seller.getId().equals(share.sellerId()))
                            .toList();
                    Settled settled = settle(product, balance, sellerShares);
                    newValues.put(new Key(product.getId(), seller.getId()), settled.number());
                    productShortages.addAll(settled.shortages());
                }
            } else {
                long balance = balanceBySeller.values().stream().mapToLong(Long::longValue).sum();
                Settled settled = settle(product, balance, shares);
                newValues.put(new Key(product.getId(), null), settled.number());
                productShortages.addAll(settled.shortages());
            }
        }

        saveRows(products, sellers, oldRows, newValues);
        writeShortages(shortagesByProduct);

        // R5: a rise = the same key before and after, with a larger new value
        Set<Long> risen = new TreeSet<>();
        newValues.forEach((key, value) -> {
            ProductUnitStock old = oldRows.get(key);
            if (old != null && value > old.getUnitStock()) {
                risen.add(key.productId());
            }
        });
        Set<Long> risenMasters = risen.isEmpty()
                ? Set.of()
                : new HashSet<>(componentRepository.findMasterIdsContainingAny(risen));

        for (Long masterId : new TreeSet<>(componentRepository.findMasterIdsContainingAny(actualIds))) {
            Map<Long, Map<Long, Integer>> before = masterStockRecalculator.snapshot(masterId);
            if (risenMasters.contains(masterId) && salePauseWriter.fullyPaused(masterId)) {
                salePauseWriter.clearMaster(masterId, EnumSet.of(SalePause.MASTER_SOLD_OUT));   // D65
            }
            masterStockRecalculator.writeOptionStocks(masterId);
            masterStockRecalculator.pushAfterCommit(masterStockRecalculator.changedSince(before, masterId));
        }

        if (human && !risenMasters.isEmpty()) {
            pausedOptionCollector.add(salePauseWriter.pausedOptions(new ArrayList<>(new TreeSet<>(risenMasters))));
        }
    }

    /** R2: seller id → positive balance (the same path as 2612_03 D31 — the unassigned seller and negatives left out). */
    private Map<Long, Long> balances(Long productId) {
        Map<Long, Long> bySeller = new LinkedHashMap<>();
        for (StockBalanceView view : stockLedgerService.getObject().balances(productId, null, null)) {
            if (view.sellerId() != null && view.onHand() > 0) {
                bySeller.merge(view.sellerId(), view.onHand(), Long::sum);
            }
        }
        return bySeller;
    }

    /** R2: every line created since the switch-on time that uses the product, with its share (never below 0). */
    private List<LineShare> lineShares(Product product) {
        LocalDateTime since = product.getActualStockSince();
        if (since == null) {
            return List.of();
        }
        Map<Long, OrderLine> lines = new LinkedHashMap<>();
        orderLineRepository.findCreatedSinceUsingProduct(product.getId(), since)
                .forEach(line -> lines.put(line.getId(), line));
        orderLineRepository.findUnlinkedCreatedSince(since).forEach(line -> lines.putIfAbsent(line.getId(), line));
        if (lines.isEmpty()) {
            return List.of();
        }
        Map<Long, OrderLineExpander.LineExpansion> expansions = orderLineExpander.expand(lines.values(), line -> 1);
        Map<Long, Integer> perUnitByLine = new LinkedHashMap<>();
        for (OrderLine line : lines.values()) {
            OrderLineExpander.LineExpansion expansion = expansions.get(line.getId());
            if (expansion == null || expansion.failed()) {
                continue;
            }
            int perUnit = 0;
            boolean found = false;
            for (OrderLineExpander.ExpandedProduct expanded : expansion.products()) {
                if (product.getId().equals(expanded.productId())) {
                    perUnit += expanded.quantity();
                    found = true;
                }
            }
            if (found) {
                perUnitByLine.put(line.getId(), perUnit);
            }
        }
        if (perUnitByLine.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> confirmedByLine = new HashMap<>();
        for (StockOutSumView sum : stockMovementRepository.findStockOutSums(perUnitByLine.keySet())) {
            if (product.getId().equals(sum.productId())) {
                confirmedByLine.merge(sum.orderLineId(), -sum.quantity(), Long::sum);
            }
        }
        List<LineShare> shares = new ArrayList<>();
        perUnitByLine.forEach((lineId, perUnit) -> {
            OrderLine line = lines.get(lineId);
            boolean shipped = line.getStatus() != null && line.getStatus().isTerminal();
            int count = shipped ? qty(line.getOrderQty()) : qty(line.getOrderQty()) - qty(line.getCancelQty());
            long share = Math.max(0L, (long) count * perUnit - confirmedByLine.getOrDefault(lineId, 0L));
            shares.add(new LineShare(line, sellerOf(line), (int) share));
        });
        return shares;
    }

    /**
     * D37: number = max(0, balance − shares). Below 0 = the missing units become shortage records (R8) on the unshipped
     * lines, latest market order first (null last), then line id descending, each line up to its share.
     */
    private Settled settle(Product product, long balance, List<LineShare> shares) {
        long total = shares.stream().mapToLong(LineShare::share).sum();
        long missing = total - balance;
        List<MasterUnitShortage> shortages = new ArrayList<>();
        if (missing > 0) {
            List<LineShare> open = shares.stream()
                    .filter(share -> !MasterShortageReader.isShipped(share.line()))
                    .sorted(Comparator
                            .comparing((LineShare share) -> orderedAt(share.line()),
                                    Comparator.nullsLast(Comparator.reverseOrder()))
                            .thenComparing(share -> share.line().getId(), Comparator.reverseOrder()))
                    .toList();
            long remaining = missing;
            for (LineShare share : open) {
                if (remaining <= 0) {
                    break;
                }
                int units = (int) Math.min(remaining, share.share());
                if (units <= 0) {
                    continue;
                }
                shortages.add(MasterUnitShortage.builder()
                        .orderLine(share.line()).product(product).shortUnits(units).build());
                remaining -= units;
            }
        }
        return new Settled((int) Math.max(0L, balance - total), shortages);
    }

    /** New key = new row · a moved value = saved · an old key no longer computed = deleted. */
    private void saveRows(List<Product> products, List<Seller> sellers, Map<Key, ProductUnitStock> oldRows,
                          Map<Key, Integer> newValues) {
        Map<Long, Product> productById = new HashMap<>();
        products.forEach(product -> productById.put(product.getId(), product));
        Map<Long, Seller> sellerById = new HashMap<>();
        sellers.forEach(seller -> sellerById.put(seller.getId(), seller));
        List<ProductUnitStock> stale = oldRows.entrySet().stream()
                .filter(entry -> !newValues.containsKey(entry.getKey()))
                .map(Map.Entry::getValue)
                .toList();
        if (!stale.isEmpty()) {
            productUnitStockRepository.deleteAll(stale);
            // uq_product_unit_stock_product_seller: the deletes must reach the database before any insert
            productUnitStockRepository.flush();
        }
        newValues.forEach((key, value) -> {
            ProductUnitStock old = oldRows.get(key);
            if (old == null) {
                productUnitStockRepository.save(ProductUnitStock.builder()
                        .product(productById.get(key.productId()))
                        .seller(key.sellerId() == null ? null : sellerById.get(key.sellerId()))
                        .unitStock(value)
                        .build());
            } else if (old.getUnitStock() != value) {
                productUnitStockRepository.save(old.toBuilder().unitStock(value).build());
            }
        });
    }

    /** R8: every shortage record of the recomputed products is deleted, then the new ones are stored. */
    private void writeShortages(Map<Long, List<MasterUnitShortage>> shortagesByProduct) {
        List<MasterUnitShortage> existing = shortageRepository.findByProductIdIn(shortagesByProduct.keySet());
        if (!existing.isEmpty()) {
            shortageRepository.deleteAll(existing);
        }
        // uq_mus_line_product: the deletes must reach the database before the inserts
        shortageRepository.flush();
        shortagesByProduct.values().forEach(rows -> rows.forEach(shortageRepository::save));
    }

    private static Long sellerOf(OrderLine line) {
        Order order = line.getOrder();
        if (order == null || order.getMarketplaceAccount() == null || order.getMarketplaceAccount().getSeller() == null) {
            return null;
        }
        return order.getMarketplaceAccount().getSeller().getId();
    }

    private static LocalDateTime orderedAt(OrderLine line) {
        Order order = line.getOrder();
        return order == null ? null : order.getOrderedAt();
    }

    private static int qty(Integer value) {
        return value == null ? 0 : value;
    }
}
