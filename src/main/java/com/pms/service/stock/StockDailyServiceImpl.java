package com.pms.service.stock;

import com.pms.domain.Product;
import com.pms.domain.PurchaseRecord;
import com.pms.domain.Seller;
import com.pms.domain.StockAllocation;
import com.pms.domain.StockMovement;
import com.pms.domain.StockMovementType;
import com.pms.dto.response.IntakeBarcodeView;
import com.pms.dto.response.StockDailyRowView;
import com.pms.dto.response.StockDailyView;
import com.pms.repository.ProductRepository;
import com.pms.repository.PurchaseRecordRepository;
import com.pms.repository.StockAllocationRepository;
import com.pms.repository.StockMovementDateEditRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.coupang.SyncWindow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** {@link StockDailyService} implementation (FEATURE_2610_19). */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class StockDailyServiceImpl implements StockDailyService {

    private final StockMovementRepository stockMovementRepository;
    private final PurchaseRecordRepository purchaseRecordRepository;
    private final StockAllocationRepository stockAllocationRepository;
    private final ProductRepository productRepository;
    private final LotLedgerService lotLedgerService;
    private final StockMovementDateEditRepository stockMovementDateEditRepository;
    private final PurchaseSettingService purchaseSettingService;

    @Override
    public StockDailyView daily(LocalDate date) {
        // FEATURE_2612_06 D2: a correction row is never a row of its own — it shows in the row it corrects.
        List<StockMovement> rows = stockMovementRepository.findByMovedOnOrderByIdAsc(date).stream()
                .filter(m -> !m.isCorrection()).toList();

        // D130: the owners of the day's undecided intake rows.
        List<Long> undecidedIds = rows.stream().filter(LotLedgerServiceImpl::isUndecided)
                .filter(LotLedgerServiceImpl::isLot).map(StockMovement::getId).toList();
        Map<Long, List<PurchaseRecord>> sharesByLot = new HashMap<>();
        if (!undecidedIds.isEmpty()) {
            for (PurchaseRecord share : purchaseRecordRepository.findBySourceMovementIdIn(undecidedIds)) {
                sharesByLot.computeIfAbsent(share.getSourceMovement().getId(), k -> new ArrayList<>()).add(share);
            }
        }
        // FEATURE_2612_06 D30 · D41: the pieces of the day's rows and their correction rows (R12).
        List<Long> dayIds = rows.stream().map(StockMovement::getId).toList();
        Map<Long, List<StockAllocation>> piecesByRow = new HashMap<>();
        Map<Long, List<StockMovement>> correctionsByRow = new HashMap<>();
        if (!dayIds.isEmpty()) {
            for (StockAllocation a : stockAllocationRepository.findByMovementIdInOrderByIdAsc(dayIds)) {
                piecesByRow.computeIfAbsent(a.getMovement().getId(), k -> new ArrayList<>()).add(a);
            }
            correctionsByRow.putAll(StockCorrections.byCorrectedRow(
                    stockMovementRepository.findByCorrectedMovementIdInOrderByIdAsc(dayIds)));
        }
        // FEATURE_2612_06 D44 · R21: what left the day's rows as their lot, per lot.
        Map<Long, List<StockAllocation>> usesByLot = new HashMap<>();
        if (!dayIds.isEmpty()) {
            for (StockAllocation a : stockAllocationRepository.findByLotMovementIdInOrderByIdAsc(dayIds)) {
                if (a.getQuantity() < 0) {
                    usesByLot.computeIfAbsent(a.getLotMovement().getId(), k -> new ArrayList<>()).add(a);
                }
            }
        }
        // D123 ② · D136 ③: purchase-price amounts of the outgoing rows, per product, with their unit prices
        // (FEATURE_2611_17 D16 · D22).
        Map<Long, LotLedgerService.OutgoingPrice> outPrices = new HashMap<>();
        rows.stream().filter(m -> m.getQuantity() < 0)
                .collect(Collectors.groupingBy(m -> m.getProduct().getId(), LinkedHashMap::new,
                        Collectors.mapping(StockMovement::getId, Collectors.toList())))
                .forEach((productId, ids) -> outPrices.putAll(lotLedgerService.outgoingPrices(productId, ids)));
        // FEATURE_2611_21 D24: the day corrections of the day's rows, newest first.
        Map<Long, List<StockDailyRowView.DateEdit>> editsByRow = rows.isEmpty() ? Map.of()
                : stockMovementDateEditRepository.findByStockMovementIdInOrderByIdDesc(
                        rows.stream().map(StockMovement::getId).toList()).stream()
                .collect(Collectors.groupingBy(e -> e.getStockMovement().getId(), LinkedHashMap::new,
                        Collectors.mapping(e -> new StockDailyRowView.DateEdit(e.getEditedAt(), e.getEditedBy(),
                                e.getOldMovedOn(), e.getNewMovedOn()), Collectors.toList())));
        // FEATURE_2611_22 D11 · D16 · D35: [입고로 채우기] only while the stock link is on.
        boolean linked = purchaseSettingService.isStockLinked();
        LocalDateTime linkedAt = linked ? purchaseSettingService.stockLinkedAt() : null;

        List<StockDailyRowView> views = new ArrayList<>();
        for (StockMovement m : rows) {
            boolean undecided = LotLedgerServiceImpl.isLot(m) && LotLedgerServiceImpl.isUndecided(m);
            List<String> owners = List.of();
            Integer undecidedLeft = null;
            List<StockDailyRowView.Share> shareViews = List.of();
            List<StockAllocation> pieces = piecesByRow.getOrDefault(m.getId(), List.of());
            List<StockMovement> corrections = correctionsByRow.getOrDefault(m.getId(), List.of());
            int combined = StockCorrections.effectiveQuantity(m, corrections);                 // FEATURE_2612_06 R3
            Priced priced = priced(m, combined, outPrices, pieces);
            BigDecimal amount = priced.amount();
            if (undecided) {
                List<PurchaseRecord> shares = sharesByLot.getOrDefault(m.getId(), List.of());
                Map<String, Integer> byOwner = new LinkedHashMap<>();
                shares.forEach(s -> byOwner.merge(s.getSeller().getSellerName(), s.getQuantity(), Integer::sum));
                // FEATURE_2611_18 D1 · D3: the seller cell shows each owner's name once, first-share order, with no
                // count — every share line below already reads 「└ {seller} {N}개 · …」.
                owners = List.copyOf(byOwner.keySet());
                undecidedLeft = combined - shares.stream().mapToInt(PurchaseRecord::getQuantity).sum();
                // FEATURE_2611_16 D8: every share is a line of its own (a 「매입가 넣기」 target); the 「영수증 없음」 ones
                // are also 「판매자 바꾸기」 targets (FEATURE_2611_01 D15).
                shareViews = shares.stream()
                        .map(s -> new StockDailyRowView.Share(s.getId(), s.getSeller().getId(),
                                s.getSeller().getSellerName(), s.getQuantity(), s.getTotalAmount(), s.receiptKind(),
                                s.getReceipt() == null ? null : s.getReceipt().getId(), s.isNoReceiptShare(),
                                s.getUnitPrice(), s.getUnitPrice() != null && s.isPriceFromBase(), s.getAmountBasis()))
                        .toList();
                amount = undecidedAmount(m, shares, undecidedLeft);
                priced = undecidedPriced(m, shares, undecidedLeft, amount);
            }
            String orderNumber = null;
            List<String> tags = List.of();
            Seller rowSeller = m.getSeller();
            if (m.getMovementType() == StockMovementType.STOCK_OUT && m.getOrderLine() != null) {
                Seller orderSeller = m.getOrderLine().getOrder().getMarketplaceAccount().getSeller();
                rowSeller = orderSeller;                                                     // D124
                orderNumber = m.getOrderLine().getOrder().getExternalOrderId();
                tags = tags(orderSeller, pieces);
            }
            // FEATURE_2611_16 D1 · D17: a decided purchase row is a 「매입가 넣기」 target through its record.
            PurchaseRecord record = m.isPriceRetypable() ? m.getPurchaseRecord() : null;
            // FEATURE_2611_21 D18 · D20 · D22: the lot an outgoing row came from and whether its value can be fixed —
            // FEATURE_2612_06 PLAN §3-1: the lot of its first pinned piece, else of its first piece.
            StockMovement source = m.getQuantity() < 0 ? sourceOf(pieces) : null;
            boolean sourcePriceEditable = source != null && sourcePriceEditable(source, pieces);
            // FEATURE_2612_06 R12: fillable while some of it is still empty.
            int empty = StockCorrections.emptyQuantity(m, corrections, pieces);
            boolean fillable = linked && m.isFillableOutbound(linkedAt) && empty >= 1;
            boolean filledLater = pieces.stream().anyMatch(StockAllocation::isPinned);
            // FEATURE_2612_06 D2 · D5 · D12 · D21 · D22 · D30 · D44: the correction, lot and use columns.
            boolean correctable = !(m.getPurchaseRecord() != null
                    && m.getPurchaseRecord().receiptKind() == PurchaseRecord.ReceiptKind.RECEIPT);
            views.add(new StockDailyRowView(m.getId(), m.getMovementType(), m.getReason(),
                    m.getProduct().getId(), m.getProduct().getProductName(), m.getProduct().getImageUrl(),
                    m.getQuantity(), rowSeller == null ? null : rowSeller.getId(),
                    rowSeller == null ? null : rowSeller.getSellerName(), owners,
                    undecidedLeft, orderNumber, tags, amount, m.isSellerChangeableWithoutReceipt(),
                    record == null ? null : record.getId(), record == null ? null : record.receiptKind(),
                    record == null || record.getReceipt() == null ? null : record.getReceipt().getId(),
                    shareViews, priced.unitPrices(), priced.priceFromBase(), m.isOpeningPriceEditable(),
                    source == null ? null : source.getId(), source == null ? null : source.getMovedOn(),
                    sourcePriceEditable, editsByRow.getOrDefault(m.getId(), List.of()),
                    fillable, filledLater, corrections.isEmpty() ? null : combined, correctionViews(corrections),
                    correctable, StockCorrectionServiceImpl.isAttachable(m, corrections), fillable ? empty : null,
                    allocations(pieces), lotUses(usesByLot.getOrDefault(m.getId(), List.of())),
                    record != null ? record.getAmountBasis() : m.getAmountBasis()));
        }

        // D147: products with an undecided quantity left among that day's purchases.
        List<StockDailyView.UnregisteredProduct> unregistered = new ArrayList<>();
        List<Object[]> sums = purchaseRecordRepository.sumUndecidedOfDay(date);
        Map<Long, Product> products = productRepository.findAllById(
                        sums.stream().map(r -> (Long) r[0]).toList()).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));
        for (Object[] sum : sums) {
            int left = ((Number) sum[1]).intValue();
            Product product = products.get((Long) sum[0]);
            if (left > 0 && product != null) {
                unregistered.add(new StockDailyView.UnregisteredProduct(product.getId(), product.getProductName(), left));
            }
        }
        unregistered.sort((a, b) -> a.productName().compareTo(b.productName()));
        return new StockDailyView(date, unregistered.size(), unregistered, views);
    }

    @Override
    public IntakeBarcodeView barcode(String barcode) {
        // Same lookup as the packing console (PackingServiceImpl.barcode) — no second rule.
        Product product = productRepository.findByBarcodeId(barcode == null ? "" : barcode.trim()).orElse(null);
        if (product == null) {
            return IntakeBarcodeView.notFound();
        }
        return new IntakeBarcodeView(true, product.getId(), product.getProductName(), product.getPrice(),
                product.getImageUrl());
    }

    /** FEATURE_2612_06 D2: the correction rows of a row, id order — their time on the KST wall clock. */
    private static List<StockDailyRowView.Correction> correctionViews(List<StockMovement> corrections) {
        return corrections.stream()
                .map(c -> new StockDailyRowView.Correction(c.getId(), c.getQuantity(), c.getCreatedBy(),
                        c.getCreatedAt() == null ? null : c.getCreatedAt().atZone(ZoneId.systemDefault())
                                .withZoneSameInstant(SyncWindow.KST).toLocalDateTime(),
                        c.getReasonNote()))
                .toList();
    }

    /**
     * FEATURE_2612_06 D30 · D37 · R8: the row's pieces merged per lot (count = Σ |quantity|, filled later = any pinned
     * piece), lot day then lot id.
     */
    private static List<StockDailyRowView.Allocation> allocations(List<StockAllocation> pieces) {
        Map<Long, StockDailyRowView.Allocation> byLot = new LinkedHashMap<>();
        for (StockAllocation a : pieces) {
            StockMovement lot = a.getLotMovement();
            StockDailyRowView.Allocation seen = byLot.get(lot.getId());
            byLot.put(lot.getId(), new StockDailyRowView.Allocation(lot.getId(), lot.getMovedOn(),
                    (seen == null ? 0 : seen.quantity()) + Math.abs(a.getQuantity()),
                    (seen != null && seen.filledLater()) || a.isPinned()));
        }
        return byLot.values().stream()
                .sorted(Comparator.comparing(StockDailyRowView.Allocation::lotMovedOn)
                        .thenComparing(StockDailyRowView.Allocation::lotId))
                .toList();
    }

    /**
     * FEATURE_2612_06 D44 · R21: the outgoing pieces of a lot merged per outgoing row (count = Σ |quantity|), its day
     * then its id — the order number and the order seller (R19: the row's seller) of an order outbound only.
     */
    private static List<StockDailyRowView.LotUse> lotUses(List<StockAllocation> uses) {
        Map<Long, StockMovement> outs = new LinkedHashMap<>();
        Map<Long, Integer> counts = new HashMap<>();
        for (StockAllocation a : uses) {
            outs.putIfAbsent(a.getMovement().getId(), a.getMovement());
            counts.merge(a.getMovement().getId(), Math.abs(a.getQuantity()), Integer::sum);
        }
        return outs.values().stream()
                .sorted(Comparator.comparing(StockMovement::getMovedOn).thenComparing(StockMovement::getId))
                .map(out -> {
                    boolean order = out.getOrderLine() != null;
                    return new StockDailyRowView.LotUse(out.getId(), out.getMovedOn(), out.getMovementType(),
                            out.getReason(), order ? out.getOrderLine().getOrder().getExternalOrderId() : null,
                            order && out.getSeller() != null ? out.getSeller().getSellerName() : null,
                            counts.get(out.getId()));
                })
                .toList();
    }

    /**
     * FEATURE_2611_21 D20: the lot has a value to fix in its window — a decided purchase, opening stock or 「기타」 intake
     * ({@link StockMovement#isPriceRetypable} · {@link StockMovement#isOpeningPriceEditable}), or an undecided lot of
     * which the outgoing row used at least one registered share.
     */
    private static boolean sourcePriceEditable(StockMovement lot, List<StockAllocation> pieces) {
        if (LotLedgerServiceImpl.isUndecided(lot)) {
            return pieces.stream().anyMatch(a -> a.getShareRecord() != null
                    && a.getLotMovement().getId().equals(lot.getId()));
        }
        return lot.isPriceRetypable() || lot.isOpeningPriceEditable();
    }

    /**
     * FEATURE_2612_06 PLAN §3-1: the lot of the row's first pinned piece (record order), else of its first piece by lot
     * day then lot id; null without pieces.
     */
    private static StockMovement sourceOf(List<StockAllocation> pieces) {
        return pieces.stream().filter(StockAllocation::isPinned).findFirst()
                .or(() -> pieces.stream().min(Comparator.comparing((StockAllocation a) -> a.getLotMovement().getMovedOn())
                        .thenComparing(a -> a.getLotMovement().getId())))
                .map(StockAllocation::getLotMovement)
                .orElse(null);
    }

    /** D124 · D128 · FEATURE_2612_06 D41: whose goods an outbound row used, when they are not the order seller's. */
    private List<String> tags(Seller orderSeller, List<StockAllocation> pieces) {
        Set<String> tags = new LinkedHashSet<>();
        for (StockAllocation piece : pieces) {
            if (piece.getOwnerSeller() == null) {
                tags.add("영수증 미등록 재고 사용");
            } else if (!Objects.equals(piece.getOwnerSeller().getId(), orderSeller.getId())) {
                tags.add(piece.getOwnerSeller().getSellerName() + " 재고 사용");
            }
        }
        return List.copyOf(tags);
    }

    /**
     * FEATURE_2611_16 D8: an undecided intake row = its shares' totals + what is left × the undecided unit price. A part
     * without an amount is left out; every part without one → null (「미기입」), as the receipt list sums its lines
     * (FEATURE_2610_18 D94).
     */
    private static BigDecimal undecidedAmount(StockMovement lot, List<PurchaseRecord> shares, int left) {
        List<BigDecimal> parts = new ArrayList<>();
        shares.stream().map(PurchaseRecord::getTotalAmount).filter(Objects::nonNull).forEach(parts::add);
        if (left > 0 && lot.getUnitPrice() != null) {
            parts.add(PurchaseRecord.totalOf(lot.getUnitPrice(), left));
        }
        return parts.isEmpty() ? null : parts.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * FEATURE_2611_17 D16 · D22: the unit prices behind an undecided intake row's amount — the shares with an amount,
     * then what is left × the undecided unit price — exactly the parts {@link #undecidedAmount} adds up.
     */
    private static Priced undecidedPriced(StockMovement lot, List<PurchaseRecord> shares, int left, BigDecimal amount) {
        if (amount == null) {
            return Priced.UNKNOWN;
        }
        List<StockDailyRowView.UnitCount> parts = new ArrayList<>();
        boolean fromBase = false;
        for (PurchaseRecord share : shares) {
            if (share.getTotalAmount() == null || share.getUnitPrice() == null) continue;
            parts.add(new StockDailyRowView.UnitCount(share.getUnitPrice(), share.getQuantity()));
            fromBase |= share.isPriceFromBase();
        }
        if (left > 0 && lot.getUnitPrice() != null) {
            parts.add(new StockDailyRowView.UnitCount(lot.getUnitPrice(), left));
            fromBase |= lot.isPriceFromBase();
        }
        return new Priced(amount, StockDailyRowView.UnitCount.merge(parts), fromBase);
    }

    /**
     * D123: incoming = the row's unit price × its combined count (FEATURE_2612_06 R3 — 0 = no unit price line); a
     * return with pieces = Σ each piece's unit price × count (FEATURE_2612_06 D37); outgoing = {@link LotLedgerService#outgoingPrices}. null = 「미기입」. An undecided intake row is
     * {@link #undecidedAmount} instead (FEATURE_2611_16 D8). FEATURE_2611_17 D16 · D22: with the unit prices behind
     * the amount and the 「미기입」 mark of a price filled from the registered price.
     */
    private Priced priced(StockMovement m, int combined, Map<Long, LotLedgerService.OutgoingPrice> outPrices,
                          List<StockAllocation> pieces) {
        if (m.getQuantity() < 0) {
            LotLedgerService.OutgoingPrice out = outPrices.getOrDefault(m.getId(), LotLedgerService.OutgoingPrice.UNKNOWN);
            return new Priced(out.amount(), out.unitPrices(), out.priceFromBase());
        }
        if (m.getMovementType() == StockMovementType.RETURN_IN && !pieces.isEmpty()) {
            List<StockDailyRowView.UnitCount> parts = new ArrayList<>();
            boolean fromBase = false;
            for (StockAllocation piece : pieces) {
                if (piece.debtUnitPrice() == null) {
                    return Priced.UNKNOWN;
                }
                parts.add(new StockDailyRowView.UnitCount(piece.debtUnitPrice(), Math.abs(piece.getQuantity())));
                fromBase |= piece.getLotMovement().isPriceFromBase();
            }
            return new Priced(StockDailyRowView.UnitCount.amountOf(parts), StockDailyRowView.UnitCount.merge(parts),
                    fromBase);
        }
        BigDecimal unit = m.getUnitPrice();
        if (unit == null) {
            return Priced.UNKNOWN;
        }
        return new Priced(PurchaseRecord.totalOf(unit, combined),
                combined == 0 ? List.of() : List.of(new StockDailyRowView.UnitCount(unit, combined)),
                m.isPriceFromBase());
    }

    /** One row's amount, the unit prices behind it (null with a null amount) and its 「미기입」 mark. */
    private record Priced(BigDecimal amount, List<StockDailyRowView.UnitCount> unitPrices, boolean priceFromBase) {
        static final Priced UNKNOWN = new Priced(null, null, false);
    }
}
