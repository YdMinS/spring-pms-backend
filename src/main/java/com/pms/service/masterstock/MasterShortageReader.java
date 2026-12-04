package com.pms.service.masterstock;

import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterUnitShortage;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterUnitShortageRepository;
import com.pms.service.stock.OrderLineExpander;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reads the shortage records (FEATURE_2612_03 / D47 ② · D50 · D57 · R18 · R19).
 *
 * <p>A record belongs to the master its order line expands to ({@link #masterIdByLine}). Shipped lines no longer count
 * (D50): the queries keep lines whose status is empty or one of {@link #unshippedStatuses()}, and the Java side drops
 * full cancels with {@link #isShipped}. Reads are narrowed to the masters on screen (D57) — never the whole table.</p>
 *
 * <p>No {@code @Transactional}: joins the caller's transaction.</p>
 *
 * <p>❌ Do not filter shortages elsewhere with {@code effectiveStatus().isTerminal()} — call {@link #isShipped}. ❌ Do
 * not pass another status list to the shortage queries — use {@link #unshippedStatuses()}.</p>
 *
 * <pre>
 * Map&lt;Long, Map&lt;Long, Integer&gt;&gt; shortByMaster = reader.shortUnitsByMaster(pageMasterIds);
 * if (MasterShortageReader.isShipped(line)) { ... }
 * </pre>
 */
@Component
@RequiredArgsConstructor
public class MasterShortageReader {

    private final MasterUnitShortageRepository shortageRepository;
    private final OrderLineExpander orderLineExpander;
    private final MasterProductOptionRepository optionRepository;

    /** R19: the one 「shipped」 judgement for shortages on the server — a full cancel counts as shipped. */
    public static boolean isShipped(OrderLine line) {
        OrderStatus s = line.effectiveStatus();
        return s != null && s.isTerminal();
    }

    /** D57: the statuses before shipping ({@code isTerminal()} false). The only {@code :statuses} argument. */
    public static List<OrderStatus> unshippedStatuses() {
        return Arrays.stream(OrderStatus.values()).filter(status -> !status.isTerminal()).toList();
    }

    /** Line id → id of the master it expands to. A line that does not expand to a master option is left out. */
    public Map<Long, Long> masterIdByLine(Collection<OrderLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return Map.of();
        }
        Map<Long, OrderLine> distinct = new LinkedHashMap<>();
        lines.forEach(line -> distinct.put(line.getId(), line));
        Map<Long, Long> masterOptionByLine = new LinkedHashMap<>();
        orderLineExpander.expand(distinct.values(), line -> 1).values().stream()
                .filter(expansion -> !expansion.failed() && expansion.masterOptionId() != null)
                .forEach(expansion -> masterOptionByLine.put(expansion.orderLineId(), expansion.masterOptionId()));
        if (masterOptionByLine.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> masterByOption = new HashMap<>();
        for (MasterProductOption option : optionRepository.findAllById(Set.copyOf(masterOptionByLine.values()))) {
            masterByOption.put(option.getId(), option.getMasterProduct().getId());
        }
        Map<Long, Long> result = new LinkedHashMap<>();
        masterOptionByLine.forEach((lineId, optionId) -> {
            Long masterId = masterByOption.get(optionId);
            if (masterId != null) {
                result.put(lineId, masterId);
            }
        });
        return result;
    }

    /** Every unshipped shortage record, with line · order · account · seller · product loaded (alerts). */
    public List<MasterUnitShortage> unshipped() {
        return shortageRepository.findUnshippedWithLine(unshippedStatuses()).stream()
                .filter(shortage -> !isShipped(shortage.getOrderLine()))
                .toList();
    }

    /** Master id → product id → unshipped short units, for these masters only (D57). Empty ids = no query. */
    public Map<Long, Map<Long, Integer>> shortUnitsByMaster(Collection<Long> masterIds) {
        if (masterIds == null || masterIds.isEmpty()) {
            return Map.of();
        }
        List<OrderStatus> statuses = unshippedStatuses();
        List<MasterUnitShortage> rows = new ArrayList<>(shortageRepository.findUnshippedByMasterIds(statuses, masterIds));
        rows.addAll(shortageRepository.findUnshippedWithoutListingOption(statuses));
        List<MasterUnitShortage> open = rows.stream().filter(shortage -> !isShipped(shortage.getOrderLine())).toList();
        if (open.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> masterByLine = masterIdByLine(open.stream().map(MasterUnitShortage::getOrderLine).toList());
        Set<Long> wanted = Set.copyOf(masterIds);
        Map<Long, Map<Long, Integer>> result = new LinkedHashMap<>();
        for (MasterUnitShortage shortage : open) {
            Long masterId = masterByLine.get(shortage.getOrderLine().getId());
            if (masterId == null || !wanted.contains(masterId)) {
                continue;
            }
            result.computeIfAbsent(masterId, id -> new LinkedHashMap<>())
                    .merge(shortage.getProduct().getId(), shortage.getShortUnits(), Integer::sum);
        }
        return result;
    }

    /** D55: the records of these products on this master's lines (shipped lines included). Empty ids = no query. */
    public List<MasterUnitShortage> rowsOfMaster(Long masterId, Collection<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return List.of();
        }
        List<MasterUnitShortage> rows = shortageRepository.findByProductIdIn(productIds);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> masterByLine = masterIdByLine(rows.stream().map(MasterUnitShortage::getOrderLine).toList());
        return rows.stream()
                .filter(shortage -> masterId.equals(masterByLine.get(shortage.getOrderLine().getId())))
                .collect(Collectors.toList());
    }
}
