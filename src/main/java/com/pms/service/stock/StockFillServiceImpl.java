package com.pms.service.stock;

import com.pms.domain.Seller;
import com.pms.domain.StockAllocation;
import com.pms.domain.StockMovement;
import com.pms.dto.request.StockFillRequest;
import com.pms.dto.response.FillCandidateView;
import com.pms.dto.response.FillLotView;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.StockAllocationRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.PurchaseSettingService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** {@link StockFillService} implementation (FEATURE_2611_22). */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class StockFillServiceImpl implements StockFillService {

    private final StockMovementRepository stockMovementRepository;
    private final StockAllocationRepository stockAllocationRepository;
    private final LotLedgerService lotLedgerService;
    private final PurchaseSettingService purchaseSettingService;

    @Override
    public List<FillCandidateView> candidates(List<Long> lotIds) {
        if (lotIds == null || lotIds.isEmpty() || !purchaseSettingService.isStockLinked()) {
            return List.of();
        }
        LocalDateTime linkedAt = purchaseSettingService.stockLinkedAt();
        Map<Long, StockMovement> byId = stockMovementRepository.findAllById(
                        lotIds.stream().filter(Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(StockMovement::getId, m -> m));
        Map<Long, List<StockMovement>> lotsByProduct = new LinkedHashMap<>();
        for (Long id : lotIds) {
            StockMovement lot = id == null ? null : byId.get(id);
            if (lot == null || !lot.isFillLot()) continue;
            List<StockMovement> group = lotsByProduct.computeIfAbsent(lot.getProduct().getId(), k -> new ArrayList<>());
            if (!group.contains(lot)) group.add(lot);
        }
        List<FillCandidateView> views = new ArrayList<>();
        lotsByProduct.forEach((productId, lots) -> {
            List<StockMovement> fillable = stockMovementRepository.findEmptyOutbound(productId).stream()
                    .filter(m -> m.isFillableOutbound(linkedAt)).toList();
            Map<Long, Integer> empty = emptyQuantities(fillable);
            List<StockMovement> rows = fillable.stream().filter(m -> empty.get(m.getId()) >= 1).toList();
            if (rows.isEmpty()) return;
            Map<Long, Integer> left = lotLedgerService.fillLots(productId).stream()
                    .collect(Collectors.toMap(l -> l.lot().getId(), LotLedgerService.LotLeft::left));
            // D32: what an earlier lot of this save checked is no longer there for the next one.
            Map<Long, Integer> open = new HashMap<>();
            rows.forEach(m -> open.put(m.getId(), empty.get(m.getId())));
            List<FillCandidateView.Lot> lotViews = new ArrayList<>();
            for (StockMovement lot : lots) {
                Integer lotLeft = left.get(lot.getId());
                if (lotLeft == null) continue;
                int budget = lotLeft;
                List<FillCandidateView.Row> rowViews = new ArrayList<>();
                for (StockMovement row : fillOrder(rows, lot)) {
                    // D23: checked at first in D17 order until the lot's quantity is used up.
                    int checked = Math.min(budget, open.get(row.getId()));
                    budget -= checked;
                    open.merge(row.getId(), -checked, Integer::sum);
                    rowViews.add(new FillCandidateView.Row(row.getId(),
                            row.getOrderLine().getOrder().getExternalOrderId(), row.getMovedOn(),
                            orderSeller(row).getSellerName(), empty.get(row.getId()), checked));
                }
                lotViews.add(new FillCandidateView.Lot(lot.getId(), lot.getMovedOn(), sellerName(lot), lotLeft,
                        rowViews));
            }
            if (lotViews.isEmpty()) return;
            views.add(new FillCandidateView(productId, lots.get(0).getProduct().getProductName(), rows.size(),
                    rows.stream().mapToInt(m -> empty.get(m.getId())).sum(), lotViews));
        });
        return views;
    }

    @Override
    public List<FillLotView> lots(Long movementId) {
        StockMovement row = fillableRow(movementId, linkedAtOrThrow());
        if (emptyQuantities(List.of(row)).get(row.getId()) < 1) {
            throw new IllegalArgumentException("채울 수 없는 줄입니다.");
        }
        return lotLedgerService.fillLots(row.getProduct().getId()).stream()
                .map(l -> new FillLotView(l.lot().getId(), l.lot().getMovedOn(), sellerName(l.lot()), l.left()))
                .toList();
    }

    @Override
    @Transactional
    public void fill(StockFillRequest request) {
        LocalDateTime linkedAt = linkedAtOrThrow();
        if (request == null || request.fills() == null || request.fills().isEmpty()
                || request.fills().stream().anyMatch(f -> f == null || f.lines() == null || f.lines().isEmpty())) {
            throw new IllegalArgumentException("채울 출고를 고르세요.");
        }
        if (request.fills().stream().flatMap(f -> f.lines().stream())
                .anyMatch(l -> l == null || l.quantity() == null || l.quantity() < 1)) {
            throw new IllegalArgumentException("수량은 0보다 커야 합니다");
        }
        // Every check before any write: the lots, the rows, then the counts (D15 · D23).
        Map<Long, StockMovement> lots = new LinkedHashMap<>();
        Map<Long, StockMovement> rows = new LinkedHashMap<>();
        for (StockFillRequest.Fill fill : request.fills()) {
            StockMovement lot = stockMovementRepository.findById(fill.lotId())
                    .orElseThrow(() -> new ResourceNotFoundException("StockMovement", fill.lotId()));
            if (!lot.isFillLot()) {
                throw new IllegalArgumentException("채울 수 없는 입고입니다.");
            }
            lots.put(lot.getId(), lot);
            for (StockFillRequest.Line line : fill.lines()) {
                StockMovement row = rows.containsKey(line.movementId()) ? rows.get(line.movementId())
                        : fillableRow(line.movementId(), linkedAt);
                if (!row.getProduct().getId().equals(lot.getProduct().getId())) {
                    throw new IllegalArgumentException("채울 수 없는 줄입니다.");
                }
                rows.put(row.getId(), row);
            }
        }
        Map<Long, Integer> left = new HashMap<>();
        lots.values().stream().map(l -> l.getProduct().getId()).distinct()
                .forEach(productId -> lotLedgerService.fillLots(productId)
                        .forEach(l -> left.put(l.lot().getId(), l.left())));
        Map<Long, Integer> byLot = new LinkedHashMap<>();
        Map<Long, Integer> byRow = new LinkedHashMap<>();
        for (StockFillRequest.Fill fill : request.fills()) {
            for (StockFillRequest.Line line : fill.lines()) {
                byLot.merge(fill.lotId(), line.quantity(), Integer::sum);
                byRow.merge(line.movementId(), line.quantity(), Integer::sum);
            }
        }
        for (Map.Entry<Long, Integer> entry : byLot.entrySet()) {
            int lotLeft = left.getOrDefault(entry.getKey(), 0);
            if (entry.getValue() > lotLeft) {
                throw new IllegalArgumentException("남은 입고 수량(" + lotLeft + "개)보다 많습니다.");
            }
        }
        Map<Long, Integer> emptyOf = emptyQuantities(rows.values());
        for (Map.Entry<Long, Integer> entry : byRow.entrySet()) {
            int empty = emptyOf.get(entry.getKey());
            if (entry.getValue() > empty) {
                throw new IllegalArgumentException("빈 출고 수량(" + empty + "개)보다 많습니다.");
            }
        }

        // FEATURE_2612_06 D33 · D36 · R8: one pinned piece per line, no split row; the rebuild keeps it first.
        LocalDateTime now = LocalDateTime.now();
        String user = currentUsername();
        Set<Long> productIds = new LinkedHashSet<>();
        List<StockAllocation> pinned = new ArrayList<>();
        for (StockFillRequest.Fill fill : request.fills()) {
            StockMovement lot = lots.get(fill.lotId());
            for (StockFillRequest.Line line : fill.lines()) {
                StockMovement row = rows.get(line.movementId());
                pinned.add(StockAllocation.builder()
                        .product(row.getProduct())
                        .movement(row)
                        .lotMovement(lot)
                        .shareRecord(null)
                        // An undecided lot: null — the rebuild splits it over its shares (01 §3-3 ③).
                        .ownerSeller(lot.getSeller())
                        .quantity(-line.quantity())
                        .unitPrice(lot.getUnitPrice())
                        .filledAt(now)
                        .filledBy(user)
                        .build());
                productIds.add(row.getProduct().getId());
            }
        }
        stockAllocationRepository.saveAll(pinned);
        // D25 · D5 · D13: the pieces, debts and order costs follow — no notice.
        for (Long productId : productIds) {
            lotLedgerService.rebuild(productId);
        }
    }

    /** R12: the empty count of each row ({@link StockCorrections#emptyQuantity}), per row id. */
    private Map<Long, Integer> emptyQuantities(Collection<StockMovement> rows) {
        Map<Long, Integer> empty = new HashMap<>();
        if (rows.isEmpty()) return empty;
        List<Long> ids = rows.stream().map(StockMovement::getId).toList();
        Map<Long, List<StockMovement>> corrections =
                StockCorrections.byCorrectedRow(stockMovementRepository.findByCorrectedMovementIdInOrderByIdAsc(ids));
        Map<Long, List<StockAllocation>> pieces = new HashMap<>();
        for (StockAllocation a : stockAllocationRepository.findByMovementIdInOrderByIdAsc(ids)) {
            pieces.computeIfAbsent(a.getMovement().getId(), k -> new ArrayList<>()).add(a);
        }
        for (StockMovement row : rows) {
            empty.put(row.getId(), StockCorrections.emptyQuantity(row,
                    corrections.getOrDefault(row.getId(), List.of()), pieces.getOrDefault(row.getId(), List.of())));
        }
        return empty;
    }

    /** D17: the lot owner's rows first, then the others — each part keeps day then record order. */
    private static List<StockMovement> fillOrder(List<StockMovement> rows, StockMovement lot) {
        List<StockMovement> ordered = new ArrayList<>(rows);
        ordered.sort(Comparator.comparingInt(m -> sameSeller(orderSeller(m), lot.getSeller()) ? 0 : 1));
        return ordered;
    }

    private LocalDateTime linkedAtOrThrow() {
        if (!purchaseSettingService.isStockLinked()) {
            throw new IllegalArgumentException("재고 연동이 꺼져 있습니다.");
        }
        return purchaseSettingService.stockLinkedAt();
    }

    private StockMovement fillableRow(Long movementId, LocalDateTime linkedAt) {
        StockMovement row = stockMovementRepository.findById(movementId)
                .orElseThrow(() -> new ResourceNotFoundException("StockMovement", movementId));
        if (!row.isFillableOutbound(linkedAt)) {
            throw new IllegalArgumentException("채울 수 없는 줄입니다.");
        }
        return row;
    }

    private static String sellerName(StockMovement lot) {
        return lot.getSeller() == null ? null : lot.getSeller().getSellerName();
    }

    private static Seller orderSeller(StockMovement out) {
        return out.getOrderLine().getOrder().getMarketplaceAccount().getSeller();
    }

    private static boolean sameSeller(Seller a, Seller b) {
        return a != null && b != null && Objects.equals(a.getId(), b.getId());
    }

    /** Same source as StockLedgerServiceImpl.currentUsername() (PLAN 2609_28 D9). */
    private String currentUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth == null) ? null : auth.getName();
    }
}
