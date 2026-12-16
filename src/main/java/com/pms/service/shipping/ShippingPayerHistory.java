package com.pms.service.shipping;

import com.pms.domain.Seller;
import com.pms.domain.SellerShippingPayer;

import java.time.YearMonth;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The one reading of the 「배송비 대납」 history — the payer of a seller in a month (FEATURE_2612_10 R8 · D37).
 *
 * <p>A row holds from its start month until the next row of the same seller. Used by
 * {@code SellerShippingPayerServiceImpl} (D37 check) and {@code ShippingDebtCalculator}.
 *
 * <p>❌ Do not write another {@code floorEntry} over the payer history elsewhere — build this with {@link #of}.
 */
public final class ShippingPayerHistory {

    /** seller id → start month → payer ({@code Optional.empty()} = 「본인 부담」). */
    private final Map<Long, TreeMap<YearMonth, Optional<Seller>>> payersBySeller;
    /** seller id → the seller of its rows. */
    private final Map<Long, Seller> sellers;

    private ShippingPayerHistory(Map<Long, TreeMap<YearMonth, Optional<Seller>>> payersBySeller,
                                 Map<Long, Seller> sellers) {
        this.payersBySeller = payersBySeller;
        this.sellers = sellers;
    }

    /** Reads the rows once (seller and payer must be loaded). */
    public static ShippingPayerHistory of(Collection<SellerShippingPayer> rows) {
        Map<Long, TreeMap<YearMonth, Optional<Seller>>> payersBySeller = new HashMap<>();
        Map<Long, Seller> sellers = new HashMap<>();
        for (SellerShippingPayer row : rows) {
            Long sellerId = row.getSeller().getId();
            payersBySeller.computeIfAbsent(sellerId, id -> new TreeMap<>())
                    .put(YearMonth.from(row.getStartMonth()), Optional.ofNullable(row.getPayerSeller()));
            sellers.put(sellerId, row.getSeller());
        }
        return new ShippingPayerHistory(payersBySeller, sellers);
    }

    /**
     * The seller who pays {@code seller}'s shipping cost in {@code month} (R8): the row of the latest start month on
     * or before it. Null when there is no such row, the row is 「본인 부담」, or the payer is the seller itself.
     */
    public Seller payerOf(Seller seller, YearMonth month) {
        TreeMap<YearMonth, Optional<Seller>> history = payersBySeller.get(seller.getId());
        if (history == null) {
            return null;
        }
        Map.Entry<YearMonth, Optional<Seller>> entry = history.floorEntry(month);
        if (entry == null || entry.getValue().isEmpty()) {
            return null;
        }
        Seller payer = entry.getValue().get();
        return Objects.equals(payer.getId(), seller.getId()) ? null : payer;
    }

    /** The sellers with history rows whose payer in {@code month} is {@code payer}, by id ascending. */
    public List<Seller> payeesOf(Seller payer, YearMonth month) {
        return sellers.values().stream()
                .filter(seller -> !Objects.equals(seller.getId(), payer.getId()))
                .filter(seller -> {
                    Seller payerOfSeller = payerOf(seller, month);
                    return payerOfSeller != null && Objects.equals(payerOfSeller.getId(), payer.getId());
                })
                .sorted(Comparator.comparing(Seller::getId))
                .toList();
    }

    /** Every distinct start month of all rows, ascending. */
    public List<YearMonth> startMonths() {
        TreeSet<YearMonth> months = new TreeSet<>();
        payersBySeller.values().forEach(history -> months.addAll(history.keySet()));
        return List.copyOf(months);
    }

    /** The earliest start month of a row that has a payer (not 「본인 부담」); empty when none. */
    public Optional<YearMonth> firstPayerMonth() {
        return payersBySeller.values().stream()
                .flatMap(history -> history.entrySet().stream())
                .filter(entry -> entry.getValue().isPresent())
                .map(Map.Entry::getKey)
                .min(Comparator.naturalOrder());
    }
}
