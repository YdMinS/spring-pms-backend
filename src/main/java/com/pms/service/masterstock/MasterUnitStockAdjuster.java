package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterUnitShortage;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.domain.Product;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterUnitShortageRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.service.stock.OrderLineExpander;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Moves the unit stock and the shortage records of an ACTUAL-mode master when orders and the stock ledger move
 * (FEATURE_2612_03 / D32 · D35 · D37 · D40~D43 · D46 · D48~D51 · D57 · R12 · R17 · R19).
 *
 * <p>The only place that changes {@code master_product_component.unit_stock} and {@code master_unit_shortage} from
 * orders and the ledger. Callers: the 6 cancel sites ({@code OrderUpserter} ×2 · {@code ElevenstCancelRequestUpserter}
 * · {@code LotteonCancelRequestUpserter} · {@code CoupangReturnSyncServiceImpl} · {@code CoupangOrderCancelAdapter}),
 * the 3 new-line sites ({@code OrderUpserter} · {@code ElevenstOrderUpserter} · {@code LotteonOrderUpserter}) and
 * {@code StockLedgerServiceImpl.record} (return intake · exchange shipment) and
 * {@code StockCorrectionServiceImpl.correct} (their corrections, FEATURE_2612_06 D23).</p>
 *
 * <p>One unit of work per master (D46): lock → read unit stock and shortage → compute → save. The lock is
 * {@link MasterStockRecalculator#lockComponents}; nothing is read before it. Unit stock never goes below 0 — the
 * missing units become shortage, attached to the latest unshipped orders (D48 · D51). Returned units fill the
 * shortage first (D49). Shipped lines' records are neither counted nor moved (D50).</p>
 *
 * <p>No exception is caught: every method joins the caller's transaction. The market push runs after the commit
 * ({@link MasterStockRecalculator#pushAfterCommit}) — never inside the lock (D34).</p>
 *
 * <p>❌ Do not change {@code unitStock} or the shortage records from orders or the ledger in any other class.
 * ❌ Do not add a 「subtracted quantity」 column to {@code order_line} (D37) — cancels are judged from the arguments.</p>
 *
 * <pre>
 * OrderStatus statusBefore = line.getStatus();
 * int cancelBefore = line.getCancelQty() == null ? 0 : line.getCancelQty();
 * orderLineRepository.save(line.toBuilder().cancelQty(cancel).build());
 * masterUnitStockAdjuster.onCancelQtyChanged(line.getId(), statusBefore, cancelBefore, cancel);
 *
 * masterUnitStockAdjuster.onLineCreated(savedLine);
 * masterUnitStockAdjuster.onClaimStockRecorded(orderClaim.getOrderLine(), product.getId(), signed);
 * </pre>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MasterUnitStockAdjuster {

    private final OrderLineExpander orderLineExpander;
    private final OrderLineRepository orderLineRepository;
    private final MasterProductOptionRepository optionRepository;
    private final MasterProductComponentRepository componentRepository;
    private final MasterUnitShortageRepository shortageRepository;
    private final MasterShortageReader masterShortageReader;
    private final MasterStockRecalculator masterStockRecalculator;

    /** A new order line: before shipping it takes what is left after cancels, after shipping the full quantity. */
    @Transactional
    public void onLineCreated(OrderLine saved) {
        boolean shipped = saved.getStatus() != null && saved.getStatus().isTerminal();
        int count = shipped ? qty(saved.getOrderQty()) : qty(saved.getOrderQty()) - qty(saved.getCancelQty());
        if (count <= 0) {
            return;
        }
        apply(saved, count, -1);
    }

    /**
     * A cancel quantity changed. The status and the cancel quantity before the save come as arguments — the saved
     * entity already carries the new values (D40 · D43).
     */
    @Transactional
    public void onCancelQtyChanged(Long orderLineId, OrderStatus statusBefore, int cancelQtyBefore, int newCancelQty) {
        if (statusBefore != null && statusBefore.isTerminal()) {
            return;
        }
        int diff = newCancelQty - cancelQtyBefore;
        if (diff == 0) {
            return;
        }
        OrderLine line = orderLineRepository.findById(orderLineId).orElse(null);
        if (line == null) {
            return;
        }
        if (diff > 0) {
            apply(line, diff, +1);
        } else {
            apply(line, -diff, -1);
        }
    }

    /** A return intake (+) or an exchange shipment (−) of one product against a claim line (D40 · D42). */
    @Transactional
    public void onClaimStockRecorded(OrderLine claimLine, Long productId, int signedQuantity) {
        if (claimLine == null || signedQuantity == 0) {
            return;
        }
        OrderLineExpander.LineExpansion expansion =
                orderLineExpander.expand(List.of(claimLine), line -> 1).get(claimLine.getId());
        if (expansion == null || expansion.failed() || expansion.masterOptionId() == null) {
            return;
        }
        Long masterOptionId = expansion.masterOptionId();
        MasterProduct master = optionRepository.findById(masterOptionId)
                .orElseThrow(() -> new ResourceNotFoundException("MasterProductOption", masterOptionId))
                .getMasterProduct();
        change(master, Map.of(productId, signedQuantity), claimLine);
    }

    private void apply(OrderLine line, int count, int sign) {
        OrderLineExpander.LineExpansion expansion =
                orderLineExpander.expand(List.of(line), l -> count).get(line.getId());
        if (expansion == null || expansion.failed() || expansion.masterOptionId() == null) {
            return;
        }
        Long masterOptionId = expansion.masterOptionId();
        MasterProduct master = optionRepository.findById(masterOptionId)
                .orElseThrow(() -> new ResourceNotFoundException("MasterProductOption", masterOptionId))
                .getMasterProduct();
        Map<Long, Integer> deltaByProduct = new LinkedHashMap<>();
        for (OrderLineExpander.ExpandedProduct product : expansion.products()) {
            deltaByProduct.merge(product.productId(), sign * product.quantity(), Integer::sum);
        }
        change(master, deltaByProduct, line);
    }

    private void change(MasterProduct master, Map<Long, Integer> deltaByProduct, OrderLine changedLine) {
        if (master.getStockMode() != MasterStockMode.ACTUAL) {
            return;
        }
        Long masterId = master.getId();
        // R17: lock first — unit stock and shortage are read only after this line
        List<MasterProductComponent> locked = masterStockRecalculator.lockComponents(masterId);
        boolean changed = false;
        for (MasterProductComponent component : locked) {
            Long productId = component.getProduct().getId();
            Integer delta = deltaByProduct.get(productId);
            if (delta == null || delta == 0) {
                continue;
            }
            List<Candidate> productCandidates = candidates(masterId, productId);
            int unitStock = component.getUnitStock() == null ? 0 : component.getUnitStock();
            Set<Long> lineIds = recordLineIds(productCandidates, changedLine);
            int shortage = lineIds.isEmpty() ? 0
                    : shortageRepository.findByProductIdAndOrderLineIdIn(productId, lineIds).stream()
                            .mapToInt(MasterUnitShortage::getShortUnits).sum();

            int newUnitStock;
            int newShortage;
            if (delta > 0) {
                int fill = Math.min(delta, shortage);
                newUnitStock = unitStock + delta - fill;
                newShortage = shortage - fill;
            } else if (unitStock >= -delta) {
                newUnitStock = unitStock + delta;
                newShortage = shortage;
            } else {
                newUnitStock = 0;
                newShortage = shortage + (-delta - unitStock);
            }

            if (newUnitStock != unitStock) {
                componentRepository.save(component.toBuilder().unitStock(newUnitStock).build());
                changed = true;
            }
            if (newShortage != shortage) {
                reattach(productId, newShortage, productCandidates, changedLine);
                changed = true;
            }
        }
        if (changed) {
            masterStockRecalculator.pushAfterCommit(masterStockRecalculator.recalculate(masterId));
        }
    }

    /** One candidate line × one product. {@code cap} = the most short units this line can carry (D51). */
    private record Candidate(OrderLine line, Long productId, int cap) {
    }

    /**
     * R19 · D57: the unshipped lines of this master that use this product, latest order first (a null order time
     * last), then line id descending.
     */
    private List<Candidate> candidates(Long masterId, Long productId) {
        List<OrderStatus> statuses = MasterShortageReader.unshippedStatuses();
        Map<Long, OrderLine> lines = new LinkedHashMap<>();
        orderLineRepository.findUnshippedForMasterProduct(statuses, masterId, productId)
                .forEach(line -> lines.put(line.getId(), line));
        List<OrderLine> unlinked = orderLineRepository.findUnshippedUnlinkedWithOrder(statuses);
        if (!unlinked.isEmpty()) {
            Map<Long, Long> masterByLine = masterShortageReader.masterIdByLine(unlinked);
            for (OrderLine line : unlinked) {
                if (masterId.equals(masterByLine.get(line.getId()))) {
                    lines.putIfAbsent(line.getId(), line);
                }
            }
        }
        List<OrderLine> open = lines.values().stream().filter(line -> !MasterShortageReader.isShipped(line)).toList();
        if (open.isEmpty()) {
            return List.of();
        }
        Map<Long, OrderLineExpander.LineExpansion> expansions = orderLineExpander.expand(open, line -> 1);
        List<Candidate> result = new ArrayList<>();
        for (OrderLine line : open) {
            OrderLineExpander.LineExpansion expansion = expansions.get(line.getId());
            if (expansion == null || expansion.failed()) {
                continue;
            }
            int perUnit = 0;
            boolean found = false;
            for (OrderLineExpander.ExpandedProduct product : expansion.products()) {
                if (productId.equals(product.productId())) {
                    perUnit += product.quantity();
                    found = true;
                }
            }
            if (found) {
                result.add(new Candidate(line, productId,
                        (qty(line.getOrderQty()) - qty(line.getCancelQty())) * perUnit));
            }
        }
        result.sort(Comparator
                .comparing((Candidate candidate) -> orderedAt(candidate.line()),
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(candidate -> candidate.line().getId(), Comparator.reverseOrder()));
        return result;
    }

    /**
     * Deletes this product's records on the candidate lines (and the changed line while it is unshipped), then puts
     * {@code total} back in candidate order, each line up to its cap. What does not fit is not stored (D51).
     */
    private void reattach(Long productId, int total, List<Candidate> productCandidates, OrderLine changedLine) {
        Set<Long> lineIds = recordLineIds(productCandidates, changedLine);
        if (!lineIds.isEmpty()) {
            shortageRepository.deleteAll(shortageRepository.findByProductIdAndOrderLineIdIn(productId, lineIds));
        }
        // uq_mus_line_product: the deletes must reach the database before the inserts
        shortageRepository.flush();
        // the component row's product, referenced by id (the row itself is managed by the lock above)
        Product product = Product.builder().id(productId).build();
        int remaining = total;
        for (Candidate candidate : productCandidates) {
            if (remaining <= 0) {
                break;
            }
            int units = Math.min(remaining, candidate.cap());
            if (units <= 0) {
                continue;
            }
            shortageRepository.save(MasterUnitShortage.builder()
                    .orderLine(candidate.line())
                    .product(product)
                    .shortUnits(units)
                    .build());
            remaining -= units;
        }
    }

    /** Candidate line ids + the changed line while its stored status is empty or before shipping (D49 · D50). */
    private static Set<Long> recordLineIds(List<Candidate> productCandidates, OrderLine changedLine) {
        Set<Long> ids = new LinkedHashSet<>();
        productCandidates.forEach(candidate -> ids.add(candidate.line().getId()));
        if (changedLine.getStatus() == null || !changedLine.getStatus().isTerminal()) {
            ids.add(changedLine.getId());
        }
        return ids;
    }

    private static LocalDateTime orderedAt(OrderLine line) {
        Order order = line.getOrder();
        return order == null ? null : order.getOrderedAt();
    }

    private static int qty(Integer value) {
        return value == null ? 0 : value;
    }
}
