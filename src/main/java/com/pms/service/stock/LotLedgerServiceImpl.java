package com.pms.service.stock;

import com.pms.domain.OrderLine;
import com.pms.domain.Product;
import com.pms.domain.PurchaseRecord;
import com.pms.domain.Seller;
import com.pms.domain.SellerDebt;
import com.pms.domain.StockAllocation;
import com.pms.domain.StockMovement;
import com.pms.domain.StockMovementType;
import com.pms.dto.response.SellerSalesResponse;
import com.pms.dto.response.StockBalanceView;
import com.pms.dto.response.StockDailyRowView;
import com.pms.repository.LotShareUsageRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.PurchaseRecordRepository;
import com.pms.repository.SellerDebtRepository;
import com.pms.repository.StockAllocationRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.cost.CostBasisResolver;
import com.pms.service.masterstock.ProductStockSync;
import com.pms.service.sales.SalesStatsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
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

/**
 * {@link LotLedgerService} implementation (FEATURE_2610_19).
 *
 * <p>Every calculation reads one product's whole ledger in record order ({@code id}, D107) into a {@link Ledger} and
 * works in memory — a lot's remaining quantity is derived, never stored (2609_28 D14). Pieces are written by
 * {@link #rebuild} only (FEATURE_2612_06 D24).
 * <pre>
 *   lot remaining   = combined quantity + Σ quantity of its pieces in stock_allocation   (outgoing −, returns +)
 *   share remaining = assigned quantity + Σ quantity of that share's pieces
 *   undecided part  = combined quantity − Σ assigned quantity + Σ quantity of the undecided pieces
 * </pre>
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LotLedgerServiceImpl implements LotLedgerService {

    private final StockMovementRepository stockMovementRepository;
    private final PurchaseRecordRepository purchaseRecordRepository;
    private final LotShareUsageRepository lotShareUsageRepository;
    private final SellerDebtRepository sellerDebtRepository;
    private final PurchaseSettingService purchaseSettingService;
    private final SalesStatsService salesStatsService;
    private final StockAllocationRepository stockAllocationRepository;
    private final OrderLineRepository orderLineRepository;
    private final OrderLineExpander orderLineExpander;
    private final CostBasisResolver costBasisResolver;
    private final ProductStockSync productStockSync;

    // ------------------------------------------------------------------ remaining

    @Override
    public int ownLeft(Product product, Seller seller) {
        return ownPieces(load(product.getId()), seller).stream().mapToInt(Piece::available).sum();
    }

    @Override
    public List<LotLeft> fillLots(Long productId) {
        Ledger ledger = load(productId);
        Map<Long, Integer> flow = new HashMap<>();
        for (StockAllocation a : ledger.allocations) {
            flow.merge(a.getLotMovement().getId(), a.getQuantity(), Integer::sum);
        }
        List<LotLeft> lots = new ArrayList<>();
        for (StockMovement lot : ledger.rows) {
            int left = lot.isFillLot() ? ledger.combined(lot) + flow.getOrDefault(lot.getId(), 0) : 0;
            if (left >= 1) lots.add(new LotLeft(lot, left));
        }
        lots.sort(Comparator.comparing((LotLeft l) -> l.lot().getMovedOn()).thenComparing(l -> l.lot().getId()));
        return lots;
    }

    // ------------------------------------------------------------------ after writes

    @Override
    public Map<Long, List<String>> notices(Long productId, Collection<Long> outRowIds) {
        Map<Long, List<String>> notices = new LinkedHashMap<>();
        if (outRowIds.isEmpty()) return notices;
        for (SellerDebt debt : sellerDebtRepository.findByOutMovementIdInOrderByIdAsc(outRowIds)) {
            if (!Objects.equals(debt.getProduct().getId(), productId)) continue;
            notices.computeIfAbsent(debt.getOutMovement().getId(), k -> new ArrayList<>()).add(notice(debt));
        }
        return notices;
    }

    @Override
    @Transactional
    public void moveOwner(Collection<StockMovement> lots, Collection<PurchaseRecord> shares, Seller newOwner) {
        Set<Long> productIds = new LinkedHashSet<>();
        List<PurchaseRecord> records = new ArrayList<>();
        Set<Long> recordIds = new LinkedHashSet<>();
        for (PurchaseRecord share : shares) {
            if (recordIds.add(share.getId())) records.add(share.toBuilder().seller(newOwner).build());
            productIds.add(share.getProduct().getId());
        }
        if (!lots.isEmpty()) {
            Set<Long> lotIds = new LinkedHashSet<>();
            lots.forEach(l -> lotIds.add(l.getId()));
            List<StockMovement> moved = new ArrayList<>();
            for (StockMovement row : lots) moved.add(row.toBuilder().seller(newOwner).build());
            // R2 · D41: the correction rows of those lots and their purchase records follow the lot.
            for (StockMovement correction : stockMovementRepository.findByCorrectedMovementIdInOrderByIdAsc(lotIds)) {
                if (lotIds.contains(correction.getId())) continue;
                moved.add(correction.toBuilder().seller(newOwner).build());
                PurchaseRecord record = correction.getPurchaseRecord();
                if (record != null && recordIds.add(record.getId())) {
                    records.add(record.toBuilder().seller(newOwner).build());
                }
            }
            stockMovementRepository.saveAll(moved);
            lots.forEach(l -> productIds.add(l.getProduct().getId()));
        }
        if (!records.isEmpty()) purchaseRecordRepository.saveAll(records);
        // R19: the rows that used those lots keep their (order) seller — the rebuild rewrites the pieces.
        for (Long id : productIds) {
            rebuild(id);
        }
    }

    // ------------------------------------------------------------------ rebuild (FEATURE_2612_06)

    @Override
    @Transactional
    public void rebuild(Long productId) {
        rebuildLots(productId);
        // FEATURE_2612_13 / R6 · D36: every ledger save recomputes the product stock, even when the lots are skipped.
        productStockSync.recompute(List.of(productId), true);
    }

    private void rebuildLots(Long productId) {
        if (!purchaseSettingService.isStockLinked()) return;                                          // ① D32
        stockMovementRepository.flush();
        List<StockMovement> all = stockMovementRepository.findByProductIdOrderByIdAsc(productId);
        Map<Long, List<StockMovement>> correctionsOf =
                StockCorrections.byCorrectedRow(all.stream().filter(StockMovement::isCorrection).toList());
        // ② D26 · D29: day, then record order; a correction row is never a row of its own (R4).
        List<StockMovement> rows = new ArrayList<>(all.stream().filter(m -> !m.isCorrection()).toList());
        rows.sort(Comparator.comparing(StockMovement::getMovedOn).thenComparing(StockMovement::getId));
        Map<Long, StockMovement> byId = new HashMap<>();
        Map<Long, Integer> effective = new HashMap<>();
        for (StockMovement row : rows) {
            byId.put(row.getId(), row);
            effective.put(row.getId(),
                    StockCorrections.effectiveQuantity(row, correctionsOf.getOrDefault(row.getId(), List.of())));
        }
        Map<Long, List<PurchaseRecord>> sharesByLot = new HashMap<>();
        for (PurchaseRecord share : purchaseRecordRepository.findSharesOfProduct(productId)) {
            if (share.getQuantity() > 0) {
                sharesByLot.computeIfAbsent(share.getSourceMovement().getId(), k -> new ArrayList<>()).add(share);
            }
        }
        LocalDateTime linkedAt = purchaseSettingService.stockLinkedAt();
        Map<YearMonth, Map<Long, BigDecimal>> ranks = new HashMap<>();

        // What each lot piece holds before anything is taken (§3-2), keyed like debtKey(lot id, share).
        Map<String, Integer> supply = new HashMap<>();
        for (StockMovement row : rows) {
            int eff = effective.get(row.getId());
            if (eff <= 0 || (row.getMovementType() != StockMovementType.STOCK_IN
                    && row.getMovementType() != StockMovementType.ADJUST)) continue;
            if (!isUndecided(row)) {
                supply.put(debtKey(row.getId(), null), eff);
                continue;
            }
            int assigned = 0;
            for (PurchaseRecord share : sharesByLot.getOrDefault(row.getId(), List.of())) {
                supply.put(debtKey(row.getId(), share), share.getQuantity());
                assigned += share.getQuantity();
            }
            supply.put(debtKey(row.getId(), null), eff - assigned);
        }

        // ③ D33: the pieces a person filled are set aside first.
        Map<String, Pin> pinGroups = new LinkedHashMap<>();
        for (StockAllocation a : stockAllocationRepository.findByProductIdOrderByIdAsc(productId)) {
            if (!a.isPinned()) continue;
            StockMovement row = byId.get(a.getMovement().getId());
            StockMovement lot = byId.get(a.getLotMovement().getId());
            if (row == null || lot == null || row.getQuantity() == null) continue;
            if (linkedAt != null && row.getCreatedAt() != null && row.getCreatedAt().isBefore(linkedAt)) continue;
            pinGroups.merge(row.getId() + ":" + lot.getId(),
                    new Pin(row, lot, Math.abs(a.getQuantity()), a.getId(), a.getFilledAt(), a.getFilledBy()),
                    (p, q) -> new Pin(p.row(), p.lot(), p.quantity() + q.quantity(), Math.min(p.firstId(), q.firstId()),
                            q.filledAt().isBefore(p.filledAt()) ? q.filledAt() : p.filledAt(),
                            q.filledAt().isBefore(p.filledAt()) ? q.filledBy() : p.filledBy()));
        }
        List<Pin> pins = new ArrayList<>(pinGroups.values());
        // A row's pins never exceed what the row took out — the latest pin gives way first.
        Map<Long, List<Pin>> pinsOfRow = new LinkedHashMap<>();
        pins.forEach(p -> pinsOfRow.computeIfAbsent(p.row().getId(), k -> new ArrayList<>()).add(p));
        pins.clear();
        for (List<Pin> rowPins : pinsOfRow.values()) {
            int over = rowPins.stream().mapToInt(Pin::quantity).sum()
                    - Math.max(-effective.get(rowPins.get(0).row().getId()), 0);
            rowPins.sort(Comparator.comparingLong(Pin::firstId).reversed());
            for (Pin pin : rowPins) {
                int cut = Math.min(Math.max(over, 0), pin.quantity());
                over -= cut;
                if (pin.quantity() - cut > 0) {
                    pins.add(new Pin(pin.row(), pin.lot(), pin.quantity() - cut, pin.firstId(), pin.filledAt(),
                            pin.filledBy()));
                }
            }
        }
        pins.sort(Comparator.comparing((Pin p) -> p.row().getMovedOn()).thenComparing(p -> p.row().getId())
                .thenComparingLong(Pin::firstId));
        Map<String, Integer> reserved = new HashMap<>();
        Map<Long, List<StockAllocation>> pinnedOf = new HashMap<>();
        Map<Long, Integer> pinnedQty = new HashMap<>();
        for (Pin pin : pins) {
            StockMovement row = pin.row();
            StockMovement lot = pin.lot();
            Seller borrower = row.getOrderLine() != null ? orderSeller(row) : row.getSeller();
            List<Piece> lotPieces = new ArrayList<>();
            if (!isUndecided(lot)) {
                lotPieces.add(new Piece(lot, null, lot.getSeller(), lot.getUnitPrice(), left(supply, reserved,
                        debtKey(lot.getId(), null))));
            } else {
                List<Piece> mine = new ArrayList<>();
                List<Piece> theirs = new ArrayList<>();
                for (PurchaseRecord share : sharesByLot.getOrDefault(lot.getId(), List.of())) {
                    Piece piece = new Piece(lot, share, share.getSeller(), share.getUnitPrice(),
                            left(supply, reserved, debtKey(lot.getId(), share)));
                    if (sameSeller(share.getSeller(), borrower)) mine.add(piece); else theirs.add(piece);
                }
                theirs.add(new Piece(lot, null, null, lot.getUnitPrice(),
                        left(supply, reserved, debtKey(lot.getId(), null))));
                List<Piece> atPin = new ArrayList<>(mine);
                atPin.addAll(theirs);
                mine.sort(Comparator.comparingLong(Piece::shareId));
                LocalDate day = row.getMovedOn();
                theirs.sort(othersOrder(atPin, ranks.computeIfAbsent(YearMonth.from(day), k -> salesRank(day))));
                lotPieces.addAll(mine);
                lotPieces.addAll(theirs);
            }
            int need = pin.quantity();
            for (Piece piece : lotPieces) {
                if (need == 0) break;
                int qty = Math.min(need, piece.available());
                if (qty <= 0) continue;
                need -= qty;
                reserved.merge(debtKey(lot.getId(), piece.share()), qty, Integer::sum);
                pinnedQty.merge(row.getId(), qty, Integer::sum);
                pinnedOf.computeIfAbsent(row.getId(), k -> new ArrayList<>()).add(StockAllocation.builder()
                        .product(row.getProduct()).movement(row).lotMovement(lot).shareRecord(piece.share())
                        .ownerSeller(piece.owner()).quantity(-qty).unitPrice(piece.unitPrice())
                        .filledAt(pin.filledAt()).filledBy(pin.filledBy()).build());
            }
        }

        // ② ④ ~ ⑩: one pass in day order.
        List<Piece> pieces = new ArrayList<>();
        List<StockAllocation> written = new ArrayList<>();
        Map<Long, List<StockAllocation>> allocsOf = new HashMap<>();
        Map<String, BigDecimal> debtUnit = new HashMap<>();
        Map<Long, Integer> returnedOf = new HashMap<>();
        List<StockMovement> outsDone = new ArrayList<>();
        for (StockMovement row : rows) {
            int eff = effective.get(row.getId());
            if (eff == 0) continue;                                                                   // D17
            StockMovementType type = row.getMovementType();
            boolean preLink = linkedAt != null && row.getCreatedAt() != null
                    && row.getCreatedAt().isBefore(linkedAt);                                         // ⑨ R18
            if (eff > 0 && (type == StockMovementType.STOCK_IN || type == StockMovementType.ADJUST)) {
                if (!isUndecided(row)) {
                    pieces.add(new Piece(row, null, row.getSeller(), row.getUnitPrice(),
                            left(supply, reserved, debtKey(row.getId(), null))));
                    continue;
                }
                for (PurchaseRecord share : sharesByLot.getOrDefault(row.getId(), List.of())) {
                    pieces.add(new Piece(row, share, share.getSeller(), share.getUnitPrice(),
                            left(supply, reserved, debtKey(row.getId(), share))));
                }
                pieces.add(new Piece(row, null, null, row.getUnitPrice(),
                        left(supply, reserved, debtKey(row.getId(), null))));
                continue;
            }
            List<Piece> before = List.copyOf(pieces);
            boolean outbound = type == StockMovementType.STOCK_OUT && eff < 0;
            boolean ownOut = (type == StockMovementType.DISPOSAL || type == StockMovementType.ADJUST) && eff < 0;
            if (outbound || ownOut) {
                if (outbound) outsDone.add(row);
                if (preLink) continue;                                                                // ⑨
                List<StockAllocation> rowAllocs = allocsOf.computeIfAbsent(row.getId(), k -> new ArrayList<>());
                for (StockAllocation pin : pinnedOf.getOrDefault(row.getId(), List.of())) {
                    rowAllocs.add(pin.getUnitPrice() != null ? pin
                            : pin.toBuilder().fallbackUnitPrice(maxPricedBefore(before, pin.getOwnerSeller())).build());
                }
                int need = -eff - pinnedQty.getOrDefault(row.getId(), 0);
                List<Integer> order = new ArrayList<>();
                if (outbound) {
                    // ④ D26: the order seller's own pieces oldest first, then the others (D34 · D116).
                    Seller borrower = row.getOrderLine() != null ? orderSeller(row) : row.getSeller();
                    List<Integer> others = new ArrayList<>();
                    for (int i = 0; i < pieces.size(); i++) {
                        if (pieces.get(i).available() <= 0) continue;
                        if (sameSeller(pieces.get(i).owner(), borrower)) order.add(i); else others.add(i);
                    }
                    order.sort(Comparator.comparing((Integer i) -> pieces.get(i).lot().getMovedOn())
                            .thenComparing(i -> pieces.get(i).lot().getId())
                            .thenComparing(i -> pieces.get(i).shareId()));
                    if (!others.isEmpty()) {
                        LocalDate day = row.getMovedOn();
                        Comparator<Piece> cmp = othersOrder(before,
                                ranks.computeIfAbsent(YearMonth.from(day), k -> salesRank(day)));
                        others.sort((x, y) -> cmp.compare(pieces.get(x), pieces.get(y)));
                    }
                    order.addAll(others);
                } else if (row.getSeller() != null) {
                    // ⑤ D50: the row seller's own decided pieces only, oldest first.
                    for (int i = 0; i < pieces.size(); i++) {
                        Piece piece = pieces.get(i);
                        if (piece.available() > 0 && !isUndecided(piece.lot()) && sameSeller(piece.owner(), row.getSeller())) {
                            order.add(i);
                        }
                    }
                    order.sort(Comparator.comparing((Integer i) -> pieces.get(i).lot().getMovedOn())
                            .thenComparing(i -> pieces.get(i).lot().getId()));
                }
                for (Integer i : order) {
                    if (need <= 0) break;                                                             // ⑧ D29
                    Piece piece = pieces.get(i);
                    int qty = Math.min(need, piece.available());
                    if (qty <= 0) continue;
                    need -= qty;
                    pieces.set(i, new Piece(piece.lot(), piece.share(), piece.owner(), piece.unitPrice(),
                            piece.available() - qty));
                    rowAllocs.add(StockAllocation.builder()
                            .product(row.getProduct()).movement(row).lotMovement(piece.lot()).shareRecord(piece.share())
                            .ownerSeller(piece.owner()).quantity(-qty).unitPrice(piece.unitPrice())
                            .fallbackUnitPrice(piece.unitPrice() != null ? null
                                    : maxPricedBefore(before, piece.owner()))                         // ⑩ D136 ①
                            .build());
                }
                for (StockAllocation a : rowAllocs) {
                    if (a.getShareRecord() != null) debtUnit.put(debtKey(row.getId(), a.getShareRecord()), a.debtUnitPrice());
                }
                written.addAll(rowAllocs);
                continue;
            }
            if (type != StockMovementType.RETURN_IN || eff < 0) continue;
            OrderLine line = row.getOrderClaim() == null ? null : row.getOrderClaim().getOrderLine();
            List<ReturnPiece> back = new ArrayList<>();
            Seller owner = row.getSeller();
            int left = eff;
            if (!preLink && line != null) {
                // ⑥ D37 · 2610_19 D139 · D142: follow what the order line's outbound rows took.
                Seller orderSeller = line.getOrder().getMarketplaceAccount().getSeller();
                owner = orderSeller;
                for (StockMovement out : outsDone) {
                    if (out.getOrderLine() == null || !out.getOrderLine().getId().equals(line.getId())) continue;
                    List<StockAllocation> outAllocs = allocsOf.getOrDefault(out.getId(), List.of());
                    List<StockAllocation> undecided = new ArrayList<>();
                    for (StockAllocation a : outAllocs) {
                        StockMovement lot = a.getLotMovement();
                        if (isUndecided(lot)) {
                            undecided.add(a);
                        } else if (sameSeller(a.getOwnerSeller(), orderSeller)) {
                            back.add(new ReturnPiece(lot, out, lot, a.getUnitPrice(), -a.getQuantity(), 0));
                        } else {
                            back.add(new ReturnPiece(lot, out, null, a.debtUnitPrice(), -a.getQuantity(), 0));
                        }
                    }
                    undecided.sort(Comparator.comparing((StockAllocation a) -> returnUnit(a.getShareRecord(), out,
                                            orderSeller, row.getUnitPrice(), debtUnit),
                                    Comparator.nullsLast(Comparator.reverseOrder()))
                            .thenComparing(a -> shareOrder(a.getShareRecord(), orderSeller)));
                    int index = 0;
                    for (StockAllocation a : undecided) {
                        back.add(new ReturnPiece(a.getLotMovement(), out, null, returnUnit(a.getShareRecord(), out,
                                orderSeller, row.getUnitPrice(), debtUnit), -a.getQuantity(), index++));
                    }
                    int empty = StockCorrections.emptyQuantity(out, correctionsOf.getOrDefault(out.getId(), List.of()),
                            outAllocs);
                    if (empty > 0) back.add(new ReturnPiece(null, out, null, row.getUnitPrice(), empty, 0));
                }
                back.sort(Comparator.comparing((ReturnPiece p) -> p.lot() == null ? null : p.lot().getUnitPrice(),
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(p -> p.lot() == null ? LocalDate.MAX : p.lot().getMovedOn())
                        .thenComparing(p -> p.lot() == null ? Long.MAX_VALUE : p.lot().getId())
                        .thenComparing(p -> p.out().getId())
                        .thenComparingInt(ReturnPiece::index));
                int skip = returnedOf.getOrDefault(line.getId(), 0);
                returnedOf.merge(line.getId(), eff, Integer::sum);
                for (ReturnPiece piece : back) {
                    int usable = piece.quantity();
                    if (skip > 0) {
                        int skipped = Math.min(skip, usable);
                        skip -= skipped;
                        usable -= skipped;
                    }
                    if (usable <= 0 || left == 0) continue;
                    int qty = Math.min(usable, left);
                    left -= qty;
                    StockMovement target = piece.target() == null ? row : piece.target();
                    written.add(StockAllocation.builder()
                            .product(row.getProduct()).movement(row).lotMovement(target).ownerSeller(orderSeller)
                            .quantity(qty).unitPrice(piece.unitPrice())
                            .fallbackUnitPrice(piece.unitPrice() != null ? null : maxPricedBefore(before, orderSeller))
                            .build());
                    int at = -1;
                    for (int i = 0; piece.target() != null && i < pieces.size(); i++) {
                        Piece p = pieces.get(i);
                        if (p.lot().getId().equals(target.getId()) && p.share() == null
                                && (at < 0 || Objects.equals(p.unitPrice(), piece.unitPrice()))) {
                            at = i;
                        }
                    }
                    if (at >= 0) {
                        Piece p = pieces.get(at);
                        pieces.set(at, new Piece(p.lot(), p.share(), p.owner(), p.unitPrice(), p.available() + qty));
                    } else {
                        pieces.add(new Piece(row, null, orderSeller, piece.unitPrice(), qty));
                    }
                }
            }
            if (left > 0) {
                // ⑦ ⑨ · more came back than went out: a new lot at the return row's price.
                written.add(StockAllocation.builder()
                        .product(row.getProduct()).movement(row).lotMovement(row).ownerSeller(owner)
                        .quantity(left).unitPrice(row.getUnitPrice())
                        .fallbackUnitPrice(row.getUnitPrice() != null ? null : maxPricedBefore(before, owner))
                        .build());
                pieces.add(new Piece(row, null, owner, row.getUnitPrice(), left));
            }
        }

        // ⑪ D30 · D41: write the pieces, drop the old undecided splits, the order seller owns the outbound row (R19).
        stockAllocationRepository.deleteByProductId(productId);
        stockAllocationRepository.saveAll(written);
        for (StockMovement row : rows) {
            if (isUndecided(row)) lotShareUsageRepository.deleteByInMovementId(row.getId());
        }
        List<StockMovement> resold = new ArrayList<>();
        for (StockMovement row : rows) {
            if (row.getMovementType() != StockMovementType.STOCK_OUT || row.getOrderLine() == null) continue;
            Seller orderSeller = orderSeller(row);
            if (orderSeller == null || sameSeller(row.getSeller(), orderSeller)) continue;
            resold.add(row.toBuilder().seller(orderSeller).build());
            for (StockMovement correction : correctionsOf.getOrDefault(row.getId(), List.of())) {
                resold.add(correction.toBuilder().seller(orderSeller).build());
            }
        }
        if (!resold.isEmpty()) stockMovementRepository.saveAll(resold);

        // ⑫ D24 · 2610_19 D132: one debt per borrowed piece of an order outbound row.
        sellerDebtRepository.deleteByProductId(productId);
        List<SellerDebt> debts = new ArrayList<>();
        for (StockAllocation a : written) {
            StockMovement out = a.getMovement();
            if (out.getMovementType() != StockMovementType.STOCK_OUT || out.getOrderLine() == null
                    || a.getOwnerSeller() == null) continue;
            Seller borrower = orderSeller(out);
            if (sameSeller(a.getOwnerSeller(), borrower)) continue;
            debts.add(debt(out, a.getLotMovement(), a.getShareRecord(), borrower, a.getOwnerSeller(), -a.getQuantity(),
                    a.debtUnitPrice()));
        }
        sellerDebtRepository.saveAll(debts);

        // ⑬ D28 · D35 · D42: the order lines are costed again from their pieces.
        Set<Long> lineIds = new LinkedHashSet<>();
        for (StockMovement row : rows) {
            boolean preLink = linkedAt != null && row.getCreatedAt() != null && row.getCreatedAt().isBefore(linkedAt);
            if (row.getMovementType() == StockMovementType.STOCK_OUT && row.getOrderLine() != null && !preLink) {
                lineIds.add(row.getOrderLine().getId());
            }
        }
        if (lineIds.isEmpty()) return;
        List<OrderLine> lines = orderLineRepository.findWithListingOptionByIdIn(lineIds);
        Map<Long, OrderLineExpander.LineExpansion> expansions = orderLineExpander.expand(lines, OrderLine::getOrderQty);
        Map<Long, List<StockMovement>> outsOfLine = new LinkedHashMap<>();
        List<Long> outIds = new ArrayList<>();
        for (OrderLine line : lines) {
            OrderLineExpander.LineExpansion expansion = expansions == null ? null : expansions.get(line.getId());
            if (expansion == null || expansion.failed()) continue;
            List<StockMovement> outs = stockMovementRepository
                    .findByOrderLineIdAndMovementTypeOrderByIdAsc(line.getId(), StockMovementType.STOCK_OUT);
            outsOfLine.put(line.getId(), outs);
            outs.forEach(o -> outIds.add(o.getId()));
        }
        Map<Long, List<StockAllocation>> piecesOfRow = new HashMap<>();
        if (!outIds.isEmpty()) {
            for (StockAllocation a : stockAllocationRepository.findByMovementIdInOrderByIdAsc(outIds)) {
                piecesOfRow.computeIfAbsent(a.getMovement().getId(), k -> new ArrayList<>()).add(a);
            }
        }
        for (OrderLine line : lines) {
            List<StockMovement> outs = outsOfLine.get(line.getId());
            if (outs == null) continue;
            Map<Long, List<CostBasisResolver.FilledPiece>> filled = new LinkedHashMap<>();
            Map<Long, Integer> undecidedQty = new LinkedHashMap<>();
            for (StockMovement out : outs) {
                Long outProductId = out.getProduct().getId();
                for (StockAllocation a : piecesOfRow.getOrDefault(out.getId(), List.of())) {
                    if (a.getOwnerSeller() == null && a.getShareRecord() == null) {
                        undecidedQty.merge(outProductId, Math.abs(a.getQuantity()), Integer::sum);
                    } else {
                        filled.computeIfAbsent(outProductId, k -> new ArrayList<>())
                                .add(new CostBasisResolver.FilledPiece(a.getUnitPrice(), false, Math.abs(a.getQuantity())));
                    }
                }
            }
            costBasisResolver.recost(line, expansions.get(line.getId()).products(), filled, undecidedQty);
        }
    }

    /** What is left of one lot piece once the filled pieces were set aside (③). */
    private static int left(Map<String, Integer> supply, Map<String, Integer> reserved, String key) {
        return supply.getOrDefault(key, 0) - reserved.getOrDefault(key, 0);
    }

    /** ③: the pieces a person filled for one (row, lot), merged. */
    private record Pin(StockMovement row, StockMovement lot, int quantity, long firstId, LocalDateTime filledAt,
                       String filledBy) {
    }

    @Override
    public Map<Long, BigDecimal> outgoingAmounts(Long productId, Collection<Long> outRowIds) {
        Map<Long, BigDecimal> amounts = new HashMap<>();
        outgoingPrices(productId, outRowIds).forEach((rowId, price) -> amounts.put(rowId, price.amount()));
        return amounts;
    }

    @Override
    public Map<Long, OutgoingPrice> outgoingPrices(Long productId, Collection<Long> outRowIds) {
        Ledger ledger = load(productId);
        Map<Long, List<StockAllocation>> piecesOfRow = new HashMap<>();
        for (StockAllocation a : ledger.allocations) {
            piecesOfRow.computeIfAbsent(a.getMovement().getId(), k -> new ArrayList<>()).add(a);
        }
        Map<Long, OutgoingPrice> prices = new HashMap<>();
        for (Long rowId : outRowIds) {
            StockMovement out = ledger.byId.get(rowId);
            List<StockAllocation> rowPieces = piecesOfRow.getOrDefault(rowId, List.of());
            // R12: a row without pieces, or with an empty part left, has no known amount.
            if (out == null || rowPieces.isEmpty()
                    || StockCorrections.emptyQuantity(out, ledger.correctionsOf(out), rowPieces) >= 1) {
                prices.put(rowId, OutgoingPrice.UNKNOWN);
                continue;
            }
            List<StockDailyRowView.UnitCount> parts = new ArrayList<>();
            boolean fromBase = false;
            boolean unknown = false;
            for (StockAllocation a : rowPieces) {
                BigDecimal unit = a.debtUnitPrice();
                if (unit == null) {
                    unknown = true;
                    break;
                }
                parts.add(new StockDailyRowView.UnitCount(unit, Math.abs(a.getQuantity())));
                // FEATURE_2611_17 D22: the piece's lot (or share) price came from the registered price.
                fromBase |= a.getShareRecord() != null ? a.getShareRecord().isPriceFromBase()
                        : a.getLotMovement().isPriceFromBase();
            }
            prices.put(rowId, unknown ? OutgoingPrice.UNKNOWN : new OutgoingPrice(
                    StockDailyRowView.UnitCount.merge(parts), fromBase, StockDailyRowView.UnitCount.amountOf(parts)));
        }
        return prices;
    }

    @Override
    public Map<StockBalanceView, BigDecimal> stockAmounts(Collection<StockBalanceView> lines) {
        Map<Long, List<StockBalanceView>> byProduct = new LinkedHashMap<>();
        for (StockBalanceView line : lines) {
            byProduct.computeIfAbsent(line.productId(), k -> new ArrayList<>()).add(line);
        }
        Map<StockBalanceView, BigDecimal> amounts = new HashMap<>();
        byProduct.forEach((productId, productLines) -> {
            Ledger ledger = load(productId);
            List<Piece> pieces = ledger.pieces(null);
            for (StockBalanceView line : productLines) {
                amounts.put(line, stockAmount(ledger, pieces, line.sellerId(), line.onHand()));
            }
        });
        return amounts;
    }

    // ------------------------------------------------------------------ helpers

    /** FEATURE_2611_02 D30 · D31 · D32 · D25: one 「재고 조회」 line's purchase-price amount; null = 「미기입」. */
    private BigDecimal stockAmount(Ledger ledger, List<Piece> pieces, Long sellerId, long onHand) {
        if (onHand < 0) return null;                                                       // D25
        if (onHand == 0) return BigDecimal.ZERO.setScale(2);                               // D31
        BigDecimal total = BigDecimal.ZERO;
        long left = 0;
        for (Piece piece : pieces) {
            Long owner = piece.owner == null ? null : piece.owner.getId();
            if (piece.available <= 0 || !Objects.equals(owner, sellerId)) continue;        // D30 ①
            BigDecimal unit = effectivePrice(ledger, piece, null);                         // D30 ② · D32
            if (unit == null) return null;
            total = total.add(unit.multiply(BigDecimal.valueOf(piece.available)));         // D30 ③
            left += piece.available;
        }
        if (left == 0) return null;                                                        // D30 ⑥
        if (left == onHand) return total.setScale(2, RoundingMode.HALF_UP);                // D30 ④ ⑤
        return total.multiply(BigDecimal.valueOf(onHand))
                .divide(BigDecimal.valueOf(left), 2, RoundingMode.HALF_UP);                // D30 ④ ⑤
    }

    /** D116 ③ · D131: a seller's own pieces of decided lots, oldest first — a disposal never uses an undecided lot. */
    private List<Piece> ownPieces(Ledger ledger, Seller seller) {
        List<Piece> own = new ArrayList<>();
        for (Piece piece : ledger.pieces(null)) {
            if (piece.available > 0 && !isUndecided(piece.lot) && sameSeller(piece.owner, seller)) own.add(piece);
        }
        own.sort(Comparator.comparing((Piece p) -> p.lot.getMovedOn()).thenComparing(p -> p.lot.getId()));
        return own;
    }

    /**
     * D34 · D116 ① ⑦ · D136 ③: dearest first, decided before undecided, seller rank, then D108 order — over the given
     * pieces (FEATURE_2612_06 — a rebuild passes the pieces of that moment).
     */
    private Comparator<Piece> othersOrder(List<Piece> pieces, Map<Long, BigDecimal> rank) {
        return Comparator.comparing((Piece p) -> effectivePrice(pieces, p),
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(p -> p.owner == null ? 1 : 0)
                .thenComparing(p -> rankOf(rank, p.owner))
                .thenComparing(p -> p.lot.getMovedOn())
                .thenComparing(p -> p.lot.getId())
                .thenComparing(Piece::shareId);
    }

    private BigDecimal effectivePrice(Ledger ledger, Piece piece, Long cutoff) {
        return effectivePrice(ledger.pieces(cutoff), piece);
    }

    private BigDecimal effectivePrice(List<Piece> pieces, Piece piece) {
        if (piece.unitPrice != null) return piece.unitPrice;
        return piece.owner == null ? null : maxPricedBefore(pieces, piece.owner);
    }

    /** D136 ①: the dearest priced piece of {@code owner} among {@code pieces} with at least one piece left. */
    private BigDecimal maxPricedBefore(List<Piece> pieces, Seller owner) {
        BigDecimal max = null;
        for (Piece piece : pieces) {
            if (piece.available >= 1 && piece.unitPrice != null && sameSeller(piece.owner, owner)
                    && (max == null || piece.unitPrice.compareTo(max) > 0)) {
                max = piece.unitPrice;
            }
        }
        return max;
    }

    /** D44 · D116 ⑦: gross sales of the month before {@code movedOn}, per seller id. */
    private Map<Long, BigDecimal> salesRank(LocalDate movedOn) {
        LocalDate day = movedOn == null ? LocalDate.now() : movedOn;
        LocalDate from = day.withDayOfMonth(1).minusMonths(1);
        LocalDate to = from.withDayOfMonth(from.lengthOfMonth());
        Map<Long, BigDecimal> rank = new HashMap<>();
        for (SellerSalesResponse row : salesStatsService.summary(from, to, null, false)) {
            rank.put(row.sellerId(), row.grossSales() == null ? BigDecimal.ZERO : row.grossSales());
        }
        return rank;
    }

    /** Sort key: larger sales first, then the smaller seller id; an undecided owner sorts last. */
    private RankKey rankOf(Map<Long, BigDecimal> rank, Seller seller) {
        if (seller == null) return new RankKey(BigDecimal.valueOf(Long.MIN_VALUE), Long.MAX_VALUE);
        return new RankKey(rank.getOrDefault(seller.getId(), BigDecimal.ZERO), seller.getId());
    }

    private record RankKey(BigDecimal sales, Long sellerId) implements Comparable<RankKey> {
        @Override
        public int compareTo(RankKey other) {
            int bySales = other.sales.compareTo(sales);
            return bySales != 0 ? bySales : sellerId.compareTo(other.sellerId);
        }
    }

    private BigDecimal returnUnit(PurchaseRecord share, StockMovement out, Seller orderSeller, BigDecimal undecidedUnit,
                                  Map<String, BigDecimal> debtUnit) {
        if (share == null) return undecidedUnit;                                          // D142 ⑤ (c)
        if (sameSeller(share.getSeller(), orderSeller)) return share.getUnitPrice();       // D142 ⑤ (b)
        return debtUnit.get(debtKey(out.getId(), share));                                  // D142 ⑤ (a)
    }

    /** D142 ⑥ tie order = D131: the order seller's share, then the other owners, then the undecided part. */
    private int shareOrder(PurchaseRecord share, Seller orderSeller) {
        if (share == null) return 2;
        return sameSeller(share.getSeller(), orderSeller) ? 0 : 1;
    }

    private String debtKey(Long outId, PurchaseRecord share) {
        return outId + ":" + (share == null ? "-" : share.getId());
    }

    private SellerDebt debt(StockMovement out, StockMovement lot, PurchaseRecord share, Seller borrower, Seller lender,
                            int quantity, BigDecimal unit) {
        BigDecimal amount = unit == null ? null
                : unit.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
        return SellerDebt.builder()
                .product(out.getProduct()).borrower(borrower).lender(lender)
                .outMovement(out).sourceMovement(lot).shareRecord(share)
                .quantity(quantity).unitPrice(unit).amount(amount).movedOn(out.getMovedOn())
                .build();
    }

    /** D49 · D137: 「○○ 재고 N개 사용(채무 ₩M)」 or 「… (채무 미기입)」. One line per debt row. */
    static String notice(SellerDebt debt) {
        String money = debt.getAmount() == null ? "채무 미기입"
                : "채무 ₩" + String.format("%,d", debt.getAmount().setScale(0, RoundingMode.HALF_UP).longValue());
        return debt.getLender().getSellerName() + " 재고 " + debt.getQuantity() + "개 사용(" + money + ")";
    }

    static boolean isUndecided(StockMovement lot) {
        return lot.getSeller() == null && lot.getMovementType() == StockMovementType.STOCK_IN;
    }

    private static boolean sameSeller(Seller a, Seller b) {
        return a != null && b != null && Objects.equals(a.getId(), b.getId());
    }

    private static Seller orderSeller(StockMovement out) {
        return out.getOrderLine().getOrder().getMarketplaceAccount().getSeller();
    }

    private Ledger load(Long productId) {
        List<StockMovement> rows = stockMovementRepository.findByProductIdOrderByIdAsc(productId);
        List<PurchaseRecord> shares = purchaseRecordRepository.findSharesOfProduct(productId);
        List<StockAllocation> allocations = stockAllocationRepository.findByProductIdOrderByIdAsc(productId);
        return new Ledger(rows, shares, allocations);
    }

    /**
     * A lot = a stock-in or adjust + that is not a return into another lot (D50 · D139), and not a correction row
     * (FEATURE_2612_06 R4). A return row's own pieces live in {@code stock_allocation} (FEATURE_2612_06 D37).
     */
    static boolean isLot(StockMovement m) {
        return m.getQuantity() > 0 && m.getSourceMovement() == null
                && (m.getMovementType() == StockMovementType.STOCK_IN
                || m.getMovementType() == StockMovementType.ADJUST)
                && m.getCorrectedMovement() == null;
    }

    /** One takeable part of a lot: the whole lot, or one owner's share / the undecided part of an undecided lot. */
    private record Piece(StockMovement lot, PurchaseRecord share, Seller owner, BigDecimal unitPrice, int available) {
        long shareId() {
            return share == null ? Long.MAX_VALUE : share.getId();
        }
    }

    private record ReturnPiece(StockMovement lot, StockMovement out, StockMovement target, BigDecimal unitPrice,
                               int quantity, int index) {
    }

    /** One product's ledger in record order, with its correction rows and its pieces ({@code stock_allocation}). */
    private static final class Ledger {
        final List<StockMovement> rows;
        final Map<Long, StockMovement> byId = new HashMap<>();
        final Map<Long, List<PurchaseRecord>> sharesByLot = new HashMap<>();
        final Map<Long, List<StockMovement>> correctionsOf;
        final List<StockAllocation> allocations;

        Ledger(List<StockMovement> rows, List<PurchaseRecord> shares, List<StockAllocation> allocations) {
            this.rows = rows;
            rows.forEach(r -> byId.put(r.getId(), r));
            for (PurchaseRecord share : shares) {
                if (share.getQuantity() > 0) {
                    sharesByLot.computeIfAbsent(share.getSourceMovement().getId(), k -> new ArrayList<>()).add(share);
                }
            }
            this.correctionsOf = StockCorrections.byCorrectedRow(rows.stream().filter(StockMovement::isCorrection).toList());
            this.allocations = allocations;
        }

        List<StockMovement> correctionsOf(StockMovement row) {
            return correctionsOf.getOrDefault(row.getId(), List.of());
        }

        /** The row's quantity with its corrections (R3). */
        int combined(StockMovement row) {
            return StockCorrections.effectiveQuantity(row, correctionsOf(row));
        }

        /**
         * Every piece with what was left just before row {@code cutoff} (null = now): its own count + Σ quantity of the
         * pieces of the same lot, share and owner, sign as stored (FEATURE_2612_06 §3-1).
         */
        List<Piece> pieces(Long cutoff) {
            Map<String, Integer> flow = new HashMap<>();
            for (StockAllocation a : allocations) {
                if (cutoff != null && a.getMovement().getId() >= cutoff) continue;
                flow.merge(pieceKey(a.getLotMovement().getId(), a.getShareRecord(), a.getOwnerSeller()),
                        a.getQuantity(), Integer::sum);
            }
            List<Piece> pieces = new ArrayList<>();
            for (StockMovement lot : rows) {
                if (cutoff != null && lot.getId() >= cutoff) continue;
                if (lot.getMovementType() == StockMovementType.RETURN_IN) {
                    // D37: the positive pieces a return row put into itself are its own lot pieces.
                    Map<String, Piece> own = new LinkedHashMap<>();
                    for (StockAllocation a : allocations) {
                        if (a.getQuantity() <= 0 || !a.getMovement().getId().equals(lot.getId())
                                || !a.getLotMovement().getId().equals(lot.getId())) continue;
                        String key = pieceKey(lot.getId(), a.getShareRecord(), a.getOwnerSeller());
                        own.putIfAbsent(key, new Piece(lot, a.getShareRecord(), a.getOwnerSeller(), a.getUnitPrice(),
                                flow.getOrDefault(key, 0)));
                    }
                    pieces.addAll(own.values());
                    continue;
                }
                if (!isLot(lot)) continue;
                int combined = combined(lot);
                if (!isUndecided(lot)) {
                    pieces.add(new Piece(lot, null, lot.getSeller(), lot.getUnitPrice(),
                            combined + flow.getOrDefault(pieceKey(lot.getId(), null, lot.getSeller()), 0)));
                    continue;
                }
                int assigned = 0;
                for (PurchaseRecord share : sharesByLot.getOrDefault(lot.getId(), List.of())) {
                    assigned += share.getQuantity();
                    pieces.add(new Piece(lot, share, share.getSeller(), share.getUnitPrice(), share.getQuantity()
                            + flow.getOrDefault(pieceKey(lot.getId(), share, share.getSeller()), 0)));
                }
                pieces.add(new Piece(lot, null, null, lot.getUnitPrice(),
                        combined - assigned + flow.getOrDefault(pieceKey(lot.getId(), null, null), 0)));
            }
            return pieces;
        }

        private static String pieceKey(Long lotId, PurchaseRecord share, Seller owner) {
            return lotId + ":" + (share == null ? "-" : share.getId()) + ":" + (owner == null ? "-" : owner.getId());
        }
    }
}
