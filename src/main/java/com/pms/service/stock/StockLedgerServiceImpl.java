package com.pms.service.stock;

import com.pms.domain.AmountBasis;
import com.pms.domain.ClaimType;
import com.pms.domain.OrderClaim;
import com.pms.domain.Product;
import com.pms.domain.PurchaseRecord;
import com.pms.domain.Seller;
import com.pms.domain.StockAllocation;
import com.pms.domain.StockMovement;
import com.pms.domain.StockMovementType;
import com.pms.domain.StockReason;
import com.pms.dto.request.StockMovementRequest;
import com.pms.dto.response.AllocationTransfer;
import com.pms.dto.response.PurchaseCandidateView;
import com.pms.dto.response.ReturnCandidateView;
import com.pms.dto.response.StockBalanceView;
import com.pms.dto.response.StockMovementView;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.OrderClaimRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.PurchaseRecordRepository;
import com.pms.repository.SellerRepository;
import com.pms.repository.StockAllocationRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.masterstock.MasterUnitStockAdjuster;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@link StockLedgerService} implementation.
 *
 * <p>All per-type rules live in {@link #validate} — one place, so a second screen (mobile, bulk
 * import) cannot invent its own variant of "is a reason required here".
 *
 * <p>Class default is readOnly; {@link #record} and {@link #recordUndecidedIntake} override with a
 * write transaction.
 * Entities have no setters — nothing is mutated, rows are only appended.
 *
 * <p>FEATURE_2612_06 D30: {@link #record} writes one row and rebuilds the product ({@link LotLedgerService#rebuild}) —
 * which lots the row used lives in {@code stock_allocation}.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class StockLedgerServiceImpl implements StockLedgerService {

    /** Default history window when the caller gives no dates. */
    private static final int DEFAULT_HISTORY_DAYS = 30;

    private final StockMovementRepository stockMovementRepository;
    private final ProductRepository productRepository;
    private final PurchaseRecordRepository purchaseRecordRepository;
    private final OrderClaimRepository orderClaimRepository;
    private final SellerRepository sellerRepository;
    private final PurchaseSettingService purchaseSettingService;
    private final LotLedgerService lotLedgerService;
    private final StockAllocationRepository stockAllocationRepository;
    private final MasterUnitStockAdjuster masterUnitStockAdjuster;

    @Override
    @Transactional
    public StockMovementView record(StockMovementRequest request) {
        StockMovementType type = request.movementType();
        validate(request, type);

        Product product = productRepository.findById(request.productId())
                .orElseThrow(() -> new ResourceNotFoundException("Product", request.productId()));
        PurchaseRecord purchaseRecord = resolvePurchaseRecord(request, type);
        OrderClaim orderClaim = resolveOrderClaim(request, type);
        Seller seller = resolveSeller(request, type, orderClaim, purchaseRecord);
        int signed = signedQuantity(type, request.quantity());

        if (type == StockMovementType.DISPOSAL || (type == StockMovementType.ADJUST && signed < 0)) {
            // FEATURE_2611_22 D34 · D35 · D36: with the stock link on, never below the seller's on-hand balance or what
            // is left of the seller's decided lots, whichever is smaller.
            if (purchaseSettingService.isStockLinked()) {
                long limit = ownStockLimit(product, seller);
                if (Math.abs(signed) > limit) {
                    throw new IllegalArgumentException("남은 재고 수량(" + limit + "개)보다 많습니다.");
                }
            }
        }

        // FEATURE_2611_17 D25: an 「기타」 intake without an amount carries the registered price, marked 「미기입」.
        LocalDateTime priceFromBaseAt = isEtcFilledFromBase(request, type, product) ? LocalDateTime.now() : null;
        BigDecimal lotUnit = resolveUnitPrice(request, type, product, purchaseRecord, signed);
        // FEATURE_2612_06 D30: one row; which lots it used is written by the rebuild below (D24 · D25).
        StockMovement saved = stockMovementRepository.save(StockMovement.builder()
                .product(product)
                .seller(seller)
                .movementType(type)
                .quantity(signed)
                .location(StockLocationPolicy.resolve(product))
                .reason(request.reason())
                .reasonNote(request.reasonNote())
                .unitPrice(lotUnit)
                .amountBasis(openingBasis(type, request.reason(), lotUnit))
                .priceFromBaseAt(priceFromBaseAt)
                .orderClaim(orderClaim)
                .purchaseRecord(purchaseRecord)
                .movedOn(request.movedOn())
                .createdBy(currentUsername())
                .build());
        stockMovementRepository.flush();
        lotLedgerService.rebuild(product.getId());
        // FEATURE_2612_03 / D40 · D42: a return intake or an exchange shipment moves the claim line's master unit stock.
        if ((type == StockMovementType.RETURN_IN
                || (type == StockMovementType.DISPOSAL && request.reason() == StockReason.EXCHANGE_SHIP))
                && orderClaim != null) {
            masterUnitStockAdjuster.onClaimStockRecorded(orderClaim.getOrderLine(), product.getId(), signed);
        }
        return toView(saved);
    }

    @Override
    public long ownStockLimit(Product product, Seller seller) {
        long onHand = balances(product.getId(), seller.getId(), null).stream()
                .mapToLong(StockBalanceView::onHand).sum();
        return Math.min(onHand, lotLedgerService.ownLeft(product, seller));
    }

    /**
     * An undecided intake row (FEATURE_2610_19 D105 · D117 ⑥): the stock row of an intake-work purchase whose seller
     * is not decided yet. Same row as a purchase check-in, without a seller; the unit price comes from the record.
     */
    @Override
    @Transactional
    public StockMovementView recordUndecidedIntake(PurchaseRecord record) {
        StockMovement saved = stockMovementRepository.save(StockMovement.builder()
                .product(record.getProduct())
                .seller(null)
                .movementType(StockMovementType.STOCK_IN)
                .quantity(record.getQuantity())
                .location(StockLocationPolicy.resolve(record.getProduct()))
                .reason(StockReason.PURCHASE)
                .unitPrice(record.getUnitPrice())
                .purchaseRecord(record)
                .movedOn(record.getPurchasedOn())
                .createdBy(currentUsername())
                .build());
        lotLedgerService.rebuild(record.getProduct().getId());
        return toView(saved);
    }

    @Override
    public List<StockBalanceView> balances(Long productId, Long sellerId, String keyword) {
        // Blank -> null: "%%" would look like a broken filter and is indistinguishable from
        // "user typed only spaces", which then gets reported as a bug.
        // The (product × seller) grouping itself lives in the JPQL (2609_29 D5).
        // FEATURE_2610_19 D131: an assigned share of an undecided row belongs to its owner — move each whole share from
        // the 「판매자 미정」 row (seller null) to the owner's row; FEATURE_2612_06 R15 · D41: then every piece moves from
        // the row seller to the piece owner; then apply the seller filter.
        // FEATURE_2611_02 D1 · D10: before that filter, drop a 「판매자 미정」 row at 0 whose product has no undecided
        // purchase left (everything went to sellers). D33: the purchase-price amount comes last, for the rows shown.
        List<StockBalanceView> rows = stockMovementRepository.findBalances(productId, null, blankToNull(keyword));
        Map<String, StockBalanceView> byKey = new LinkedHashMap<>();
        rows.forEach(r -> byKey.put(r.productId() + ":" + r.sellerId(), r));
        Set<Long> shownProducts = rows.stream().map(StockBalanceView::productId).collect(Collectors.toSet());
        List<PurchaseRecord> shares = purchaseRecordRepository.findAllShares().stream()
                .filter(s -> shownProducts.contains(s.getProduct().getId())).toList();
        for (PurchaseRecord share : shares) {
            long left = share.getQuantity();
            Long product = share.getProduct().getId();
            StockBalanceView undecided = byKey.get(product + ":null");
            String productName = undecided != null ? undecided.productName() : share.getProduct().getProductName();
            String imageUrl = undecided != null ? undecided.imageUrl() : share.getProduct().getImageUrl();
            byKey.put(product + ":null", new StockBalanceView(product, productName, imageUrl, null, null,
                    (undecided == null ? 0 : undecided.onHand()) - left));
            StockBalanceView owner = byKey.get(product + ":" + share.getSeller().getId());
            byKey.put(product + ":" + share.getSeller().getId(), new StockBalanceView(product, productName, imageUrl,
                    share.getSeller().getId(), share.getSeller().getSellerName(),
                    (owner == null ? 0 : owner.onHand()) + left));
        }
        moveAllocations(byKey, shownProducts);
        // D5: the undecided purchase quantity left per product — a product missing from the result has 0.
        Map<Long, Long> undecidedLeft = new HashMap<>();
        if (!shownProducts.isEmpty()) {
            for (Object[] sum : purchaseRecordRepository.sumUndecidedByProduct(shownProducts, null)) {
                undecidedLeft.put((Long) sum[0], ((Number) sum[1]).longValue());
            }
        }
        List<StockBalanceView> shown = byKey.values().stream()
                .filter(r -> !(r.sellerId() == null && r.onHand() == 0
                        && undecidedLeft.getOrDefault(r.productId(), 0L) == 0L))
                .filter(r -> sellerId == null || sellerId.equals(r.sellerId()))
                .toList();
        Map<StockBalanceView, BigDecimal> amounts = lotLedgerService.stockAmounts(shown);
        return shown.stream()
                .map(r -> r.withAmount(amounts.get(r)))
                .sorted(Comparator.comparing(StockBalanceView::productName)
                        .thenComparing(StockBalanceView::sellerName, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    /**
     * R15 · D41: each piece's quantity moves from the row seller's line to the piece owner's line — only for the shown
     * products; a missing (product, seller) line starts at 0.
     */
    private void moveAllocations(Map<String, StockBalanceView> byKey, Set<Long> shownProducts) {
        List<AllocationTransfer> transfers = stockAllocationRepository.findOwnerTransfers().stream()
                .filter(t -> shownProducts.contains(t.productId()))
                .filter(t -> !Objects.equals(t.ownerSellerId(), t.rowSellerId()))
                .toList();
        if (transfers.isEmpty()) return;
        Set<Long> newSellerIds = new LinkedHashSet<>();
        for (AllocationTransfer t : transfers) {
            for (Long id : new Long[]{t.ownerSellerId(), t.rowSellerId()}) {
                if (id != null && !byKey.containsKey(t.productId() + ":" + id)) newSellerIds.add(id);
            }
        }
        Map<Long, String> names = new HashMap<>();
        if (!newSellerIds.isEmpty()) {
            sellerRepository.findAllById(newSellerIds).forEach(s -> names.put(s.getId(), s.getSellerName()));
        }
        for (AllocationTransfer t : transfers) {
            addOnHand(byKey, names, t.productId(), t.ownerSellerId(), t.quantity());
            addOnHand(byKey, names, t.productId(), t.rowSellerId(), -t.quantity());
        }
    }

    private static void addOnHand(Map<String, StockBalanceView> byKey, Map<Long, String> names, Long productId,
                                  Long sellerId, long delta) {
        String key = productId + ":" + sellerId;
        StockBalanceView line = byKey.get(key);
        if (line == null) {
            StockBalanceView first = byKey.values().stream()
                    .filter(r -> r.productId().equals(productId)).findFirst().orElseThrow();
            line = new StockBalanceView(productId, first.productName(), first.imageUrl(), sellerId,
                    sellerId == null ? null : names.get(sellerId), 0);
        }
        byKey.put(key, new StockBalanceView(productId, line.productName(), line.imageUrl(), line.sellerId(),
                line.sellerName(), line.onHand() + delta));
    }

    @Override
    public List<StockMovementView> history(Long productId, Long sellerId, LocalDate from, LocalDate to) {
        LocalDate end = (to != null) ? to : LocalDate.now();
        LocalDate start = (from != null) ? from : end.minusDays(DEFAULT_HISTORY_DAYS);
        List<StockMovement> rows = stockMovementRepository.findHistory(productId, sellerId, start, end);
        if (sellerId == null) {
            // R20 · D46 ①: an order outbound row once, with its corrections merged; every other row as stored.
            List<Long> outIds = rows.stream()
                    .filter(m -> !m.isCorrection() && m.getMovementType() == StockMovementType.STOCK_OUT)
                    .map(StockMovement::getId).toList();
            Map<Long, List<StockMovement>> correctionsOf = outIds.isEmpty() ? Map.of()
                    : StockCorrections.byCorrectedRow(stockMovementRepository.findByCorrectedMovementIdInOrderByIdAsc(outIds));
            Set<Long> merged = new HashSet<>();
            correctionsOf.values().forEach(list -> list.forEach(c -> merged.add(c.getId())));
            List<StockMovementView> views = new ArrayList<>();
            for (StockMovement m : rows) {
                if (merged.contains(m.getId())) continue;
                if (m.getMovementType() != StockMovementType.STOCK_OUT) {
                    views.add(toView(m));
                    continue;
                }
                List<StockMovement> corrections = correctionsOf.getOrDefault(m.getId(), List.of());
                views.add(toView(m, sellerIdOf(m), sellerNameOf(m),
                        StockCorrections.effectiveQuantity(m, corrections), null, null, null,
                        mergedRowsOf(m, corrections)));
            }
            return views;
        }

        // R20 · D45 · D46 · D47 · D48: one row per ledger row with its corrections merged, seen from seller S.
        List<StockMovement> shown = rows.stream().filter(m -> !m.isCorrection()).toList();
        Map<Long, List<StockMovement>> correctionsOf = shown.isEmpty() ? Map.of()
                : StockCorrections.byCorrectedRow(stockMovementRepository.findByCorrectedMovementIdInOrderByIdAsc(
                shown.stream().map(StockMovement::getId).toList()));
        List<Long> outIds = shown.stream().filter(m -> m.getMovementType() == StockMovementType.STOCK_OUT)
                .map(StockMovement::getId).toList();
        Map<Long, List<StockAllocation>> piecesOf = new HashMap<>();
        if (!outIds.isEmpty()) {
            for (StockAllocation a : stockAllocationRepository.findByMovementIdInOrderByIdAsc(outIds)) {
                piecesOf.computeIfAbsent(a.getMovement().getId(), k -> new ArrayList<>()).add(a);
            }
        }
        List<StockMovementView> views = new ArrayList<>();
        for (StockMovement m : shown) {
            List<StockMovement> corrections = correctionsOf.getOrDefault(m.getId(), List.of());
            int combined = StockCorrections.effectiveQuantity(m, corrections);
            List<StockMovementView.MergedRow> mergedRows = mergedRowsOf(m, corrections);
            if (m.getMovementType() != StockMovementType.STOCK_OUT) {
                // ③ D46 ⑤ ⑥ · D47 ①
                views.add(toView(m, sellerIdOf(m), sellerNameOf(m), combined, combined, null, null, mergedRows));
                continue;
            }
            List<StockAllocation> pieces = piecesOf.getOrDefault(m.getId(), List.of());
            String orderNote = (m.getOrderLine() == null ? "" : "주문 " + m.getOrderLine().getOrder().getExternalOrderId()
                    + " · ") + (-combined) + "개";
            if (m.getSeller() != null && sellerId.equals(m.getSeller().getId())) {
                // ① the order seller's row: what it borrowed, grouped by counterpart in first-piece order.
                Map<String, Integer> borrowed = new LinkedHashMap<>();
                int b = 0;
                for (StockAllocation piece : pieces) {
                    String counterpart = counterpartName(piece, sellerId);
                    if (counterpart == null) continue;
                    int count = Math.abs(piece.getQuantity());
                    b += count;
                    borrowed.merge(counterpart, count, Integer::sum);
                }
                String shareNote = null;
                if (b > 0) {
                    String counterparts = borrowed.size() == 1 ? borrowed.keySet().iterator().next()
                            : borrowed.entrySet().stream().map(e -> e.getKey() + " " + e.getValue())
                            .collect(Collectors.joining(" · "));
                    shareNote = "빌림 " + b + " (" + counterparts + ")";
                }
                views.add(toView(m, sellerId, m.getSeller().getSellerName(), combined, combined + b, shareNote,
                        orderNote, mergedRows));
                continue;
            }
            // ② another seller's order outbound row that took S's goods.
            int lent = 0;
            String ownerName = null;
            for (StockAllocation piece : pieces) {
                if (piece.getOwnerSeller() == null || !sellerId.equals(piece.getOwnerSeller().getId())) continue;
                lent += Math.abs(piece.getQuantity());
                if (ownerName == null) ownerName = piece.getOwnerSeller().getSellerName();
            }
            String shareNote = m.getSeller() == null ? "빌려줌 " + lent
                    : "빌려줌 " + lent + " (" + m.getSeller().getSellerName() + ")";
            views.add(toView(m, sellerId, ownerName, combined, -lent, shareNote, orderNote, mergedRows));
        }
        return views;
    }

    /** Who an order outbound piece was borrowed from in the history of sellerId — null = the seller's own stock; an undecided lot counts as 「영수증 미등록」 even for the seller's own share (FEATURE_2612_06 D46 ③ · D47). */
    private static String counterpartName(StockAllocation piece, Long sellerId) {
        boolean own = piece.getOwnerSeller() != null && sellerId.equals(piece.getOwnerSeller().getId());
        if (piece.getOwnerSeller() == null || (own && LotLedgerServiceImpl.isUndecided(piece.getLotMovement()))) {
            return "영수증 미등록";
        }
        return own ? null : piece.getOwnerSeller().getSellerName();
    }

    /** The ledger rows a history row merged — the row and its corrections, each on its own day; empty without corrections (FEATURE_2612_06 D49). */
    private static List<StockMovementView.MergedRow> mergedRowsOf(StockMovement row, List<StockMovement> corrections) {
        if (corrections.isEmpty()) return List.of();
        List<StockMovement> all = new ArrayList<>(corrections);
        all.add(row);
        all.sort(Comparator.comparing(StockMovement::getMovedOn).thenComparing(StockMovement::getId));
        return all.stream()
                .map(m -> new StockMovementView.MergedRow(m.getId(), m.getMovedOn(), m.getMovementType(), m.getReason(),
                        m.getQuantity()))
                .toList();
    }

    private static Long sellerIdOf(StockMovement m) {
        return m.getSeller() == null ? null : m.getSeller().getId();
    }

    private static String sellerNameOf(StockMovement m) {
        return m.getSeller() == null ? null : m.getSeller().getSellerName();
    }

    @Override
    public List<PurchaseCandidateView> purchaseCandidates(Long productId) {
        return stockMovementRepository.findPurchaseCandidates(productId);
    }

    @Override
    public List<ReturnCandidateView> returnCandidates() {
        return stockMovementRepository.findReturnCandidates();
    }

    /**
     * Every combination rule for the ledger (prompt 04 Step 4).
     *
     * <table>
     *   <tr><th>type</th><th>quantity</th><th>reason</th><th>required ref</th><th>forbidden ref</th></tr>
     *   <tr><td>STOCK_IN</td><td>&gt; 0</td><td>required</td><td>PURCHASE -&gt; purchaseRecordId (while the stock link is on)</td><td>claim</td></tr>
     *   <tr><td>RETURN_IN</td><td>&gt; 0</td><td>none</td><td>orderClaimId</td><td>purchaseRecord</td></tr>
     *   <tr><td>DISPOSAL</td><td>&gt; 0 (stored negative)</td><td>required</td><td>-</td><td>all (EXCHANGE_SHIP: orderClaimId required, exchange only)</td></tr>
     *   <tr><td>ADJUST</td><td>!= 0</td><td>required</td><td>-</td><td>all</td></tr>
     *   <tr><td>STOCK_OUT</td><td colspan="4">rejected here — outbound starts from an order</td></tr>
     * </table>
     *
     * @throws IllegalArgumentException any rule violation (-> 400 via GlobalExceptionHandler)
     */
    private void validate(StockMovementRequest request, StockMovementType type) {
        if (type == StockMovementType.STOCK_OUT) {
            throw new IllegalArgumentException("출고는 이 화면에서 기록할 수 없습니다");
        }

        int quantity = request.quantity();
        if (type == StockMovementType.ADJUST) {
            if (quantity == 0) {
                throw new IllegalArgumentException("조정 수량은 0일 수 없습니다");
            }
        } else if (quantity <= 0) {
            // Disposal is entered as "3 discarded"; the server flips the sign (never the client).
            throw new IllegalArgumentException("수량은 0보다 커야 합니다");
        }

        StockReason reason = request.reason();
        boolean reasonRequired = type == StockMovementType.STOCK_IN
                || type == StockMovementType.DISPOSAL
                || type == StockMovementType.ADJUST;
        if (reasonRequired && reason == null) {
            throw new IllegalArgumentException("사유를 선택하세요");
        }
        if (reason != null && !reason.allowedFor(type)) {
            // Covers RETURN_IN too: no reason belongs to it, so any value is rejected.
            throw new IllegalArgumentException("선택한 사유는 이 이동 유형에 사용할 수 없습니다");
        }
        if (reason == StockReason.ETC && isBlank(request.reasonNote())) {
            throw new IllegalArgumentException("기타 사유는 설명을 입력해야 합니다");
        }

        if (type == StockMovementType.RETURN_IN) {
            if (request.orderClaimId() == null) {
                throw new IllegalArgumentException("반품 건을 선택하세요");
            }
            if (request.purchaseRecordId() != null) {
                throw new IllegalArgumentException("반품 입고는 구매기록을 참조할 수 없습니다");
            }
            return;
        }

        // FEATURE_2611_34 D40: 「교환 발송」 is the one disposal tied to a claim
        if (type == StockMovementType.DISPOSAL && reason == StockReason.EXCHANGE_SHIP) {
            if (request.orderClaimId() == null) {
                throw new IllegalArgumentException("교환 건을 선택하세요");
            }
            if (request.purchaseRecordId() != null) {
                throw new IllegalArgumentException("이 이동 유형은 구매기록을 참조할 수 없습니다");
            }
            return;
        }

        // STOCK_IN / DISPOSAL / ADJUST never belong to a single order (D6) — except DISPOSAL 「교환 발송」, handled
        // above (FEATURE_2611_34 D40): one delivery is consumed by many orders, so tying an inbound row to one of them
        // is structurally wrong.
        if (request.orderClaimId() != null) {
            throw new IllegalArgumentException("이 이동 유형은 주문·클레임을 참조할 수 없습니다");
        }
        if (type == StockMovementType.STOCK_IN) {
            // FEATURE_2610_09 D71 (round 12): with the stock link off, a PURCHASE check-in here is the
            // stock screen's own entry and needs no purchase record. With it on, the record stays mandatory.
            if (reason == StockReason.PURCHASE && request.purchaseRecordId() == null
                    && purchaseSettingService.isStockLinked()) {
                throw new IllegalArgumentException("구매기록을 선택하세요");
            }
        } else if (request.purchaseRecordId() != null) {
            throw new IllegalArgumentException("이 이동 유형은 구매기록을 참조할 수 없습니다");
        }
    }

    /** STOCK_IN/RETURN_IN add, DISPOSAL subtracts, ADJUST keeps the sign the user typed. */
    private int signedQuantity(StockMovementType type, int quantity) {
        return type.sign() == 0 ? quantity : Math.abs(quantity) * type.sign();
    }

    /**
     * Unit price per reason (D8).
     *
     * <p>⚠️ {@code PURCHASE} with a purchase record copies the amount from the purchase ledger and
     * <b>ignores the request value</b> — the money-side row is the source of truth. If that amount is
     * unknown the movement is still stored with a null price; substituting 0 would silently claim the
     * goods were free. Without a record (stock link off — {@code validate} rejects it while on,
     * FEATURE_2610_09 D71 round 13) it follows the {@code OPENING} rule below: the typed price, else the
     * registered price.
     *
     * <p>⚠️ {@code OPENING} falls back to the product's registered price when the request carries no
     * unit price — the snapshot the reason was designed around. It is a fallback, not a forced
     * value: a typed price still wins, because the goods on the shelf may have been bought at a
     * different price than the one the product carries today. A product with no price stays null
     * ("amount unknown"), never 0.
     *
     * <p>⚠️ {@code ETC} without an amount takes the registered price too, and the row is marked 「미기입」
     * (FEATURE_2611_17 D25); a product with no price stays null until its price appears (D22).
     */
    private BigDecimal resolveUnitPrice(StockMovementRequest request, StockMovementType type,
                                        Product product, PurchaseRecord purchaseRecord, int signed) {
        if (type == StockMovementType.ADJUST && signed > 0 && purchaseSettingService.isStockLinked()) {
            // FEATURE_2610_19 D50: an adjust + is a new lot at the registered price.
            return product.getPrice();
        }
        if (type == StockMovementType.RETURN_IN) {
            // FEATURE_2610_19 D140: an order-unmatched return is a new lot at the registered price (stock link on).
            return purchaseSettingService.isStockLinked() ? product.getPrice() : null;
        }
        if (type != StockMovementType.STOCK_IN) {
            return null;
        }
        return switch (request.reason()) {
            case PURCHASE -> purchaseRecord != null
                    ? purchaseRecord.getUnitPrice()
                    : (request.unitPrice() != null ? request.unitPrice() : product.getPrice());
            case FREE -> BigDecimal.ZERO;
            case OPENING -> request.unitPrice() != null ? request.unitPrice() : product.getPrice();
            // ETC (optional): FEATURE_2611_17 D25 — no amount → the registered price (null when the product has none).
            default -> isEtcFilledFromBase(request, type, product) ? product.getPrice() : request.unitPrice();
        };
    }

    /**
     * FEATURE_2612_09 D16 · D18: an opening-stock or 「기타」 intake lot with a unit price (typed or the registered price)
     * is unit-typed.
     */
    private static AmountBasis openingBasis(StockMovementType type, StockReason reason, BigDecimal unit) {
        if (type == StockMovementType.STOCK_IN && (reason == StockReason.OPENING || reason == StockReason.ETC)
                && unit != null) {
            return AmountBasis.UNIT;
        }
        return null;
    }

    /** FEATURE_2611_17 D25: an 「기타」 stock-in saved without an amount while the product has a registered price. */
    private static boolean isEtcFilledFromBase(StockMovementRequest request, StockMovementType type, Product product) {
        return type == StockMovementType.STOCK_IN && request.reason() == StockReason.ETC
                && request.unitPrice() == null && product.getPrice() != null;
    }

    /**
     * Whose stock moved (PLAN 2609_29 D4·D22).
     *
     * <table>
     *   <tr><th>type</th><th>seller</th></tr>
     *   <tr><td>RETURN_IN · DISPOSAL 「교환 발송」</td><td>derived from the claim — the screen never asks</td></tr>
     *   <tr><td>everything else</td><td>the request's {@code sellerId}, mandatory</td></tr>
     * </table>
     *
     * <p>🔴 A RETURN_IN claim can be order-unmatched ({@code orderLine == null}); then the seller is the claim's sales
     * channel's seller (FEATURE_2610_19 D140) — the request's seller is never used for a return.
     *
     * <p>🔴 For a PURCHASE check-in with a purchase record the request seller must equal the record's. If
     * the two ledgers are allowed to disagree, nobody can decide afterwards which one was right.
     *
     * @throws IllegalArgumentException seller missing or contradicting the purchase record (-> 400)
     */
    private Seller resolveSeller(StockMovementRequest request, StockMovementType type,
                                 OrderClaim orderClaim, PurchaseRecord purchaseRecord) {
        if (type == StockMovementType.RETURN_IN || request.reason() == StockReason.EXCHANGE_SHIP) {
            return sellerOfClaim(orderClaim);
        }
        if (request.sellerId() == null) {
            throw new IllegalArgumentException("판매자를 선택하세요");
        }
        Seller seller = sellerRepository.findById(request.sellerId())
                .orElseThrow(() -> new ResourceNotFoundException("Seller", request.sellerId()));
        if (purchaseRecord != null && (purchaseRecord.getSeller() == null
                || !purchaseRecord.getSeller().getId().equals(seller.getId()))) {
            throw new IllegalArgumentException("구매기록의 판매자와 입고 판매자가 다릅니다");
        }
        return seller;
    }

    /**
     * claim -> orderLine -> order -> marketplaceAccount -> seller; an order-unmatched claim ->
     * its own marketplaceAccount -> seller (FEATURE_2610_19 D140 — the account and its seller are NOT NULL).
     */
    private Seller sellerOfClaim(OrderClaim orderClaim) {
        return orderClaim.stockSeller();
    }

    private PurchaseRecord resolvePurchaseRecord(StockMovementRequest request, StockMovementType type) {
        if (type != StockMovementType.STOCK_IN || request.reason() != StockReason.PURCHASE
                || request.purchaseRecordId() == null) {
            return null;
        }
        return purchaseRecordRepository.findById(request.purchaseRecordId())
                .orElseThrow(() -> new ResourceNotFoundException("PurchaseRecord", request.purchaseRecordId()));
    }

    private OrderClaim resolveOrderClaim(StockMovementRequest request, StockMovementType type) {
        if (type != StockMovementType.RETURN_IN && request.reason() != StockReason.EXCHANGE_SHIP) {
            return null;
        }
        OrderClaim orderClaim = orderClaimRepository.findById(request.orderClaimId())
                .orElseThrow(() -> new ResourceNotFoundException("OrderClaim", request.orderClaimId()));
        if (request.reason() == StockReason.EXCHANGE_SHIP && orderClaim.getClaimType() != ClaimType.EXCHANGE) {
            throw new IllegalArgumentException("교환 발송은 교환 건에만 쓸 수 있습니다");
        }
        return orderClaim;
    }

    private StockMovementView toView(StockMovement m) {
        return toView(m, sellerIdOf(m), sellerNameOf(m), m.getQuantity(), null, null, null, List.of());
    }

    private StockMovementView toView(StockMovement m, Long sellerId, String sellerName, int quantity, Integer ownQuantity,
                                     String shareNote, String orderNote, List<StockMovementView.MergedRow> mergedRows) {
        return new StockMovementView(
                m.getId(),
                m.getProduct().getId(),
                m.getProduct().getProductName(),
                m.getProduct().getImageUrl(),
                sellerId,
                sellerName,
                m.getMovementType(),
                quantity,
                m.getReason(),
                m.getReasonNote(),
                m.getUnitPrice(),
                m.getOrderLine() == null ? null : m.getOrderLine().getId(),
                m.getOrderClaim() == null ? null : m.getOrderClaim().getId(),
                m.getPurchaseRecord() == null ? null : m.getPurchaseRecord().getId(),
                m.getMovedOn(),
                m.getCreatedBy(),
                List.of(),
                ownQuantity,
                shareNote,
                orderNote,
                mergedRows);
    }

    private static String blankToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /** Same source as OrderCancelAdapter.currentUsername() (PLAN 2609_28 D9) — do not introduce a second way. */
    private String currentUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth == null) ? null : auth.getName();
    }
}
