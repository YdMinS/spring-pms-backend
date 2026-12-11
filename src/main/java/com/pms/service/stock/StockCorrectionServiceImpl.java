package com.pms.service.stock;

import com.pms.domain.PurchaseRecord;
import com.pms.domain.StockAllocation;
import com.pms.domain.StockMovement;
import com.pms.domain.StockMovementType;
import com.pms.domain.StockReason;
import com.pms.dto.request.DailyAttachRequest;
import com.pms.dto.request.DailyCorrectRequest;
import com.pms.dto.response.CorrectionLotView;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.PurchaseRecordRepository;
import com.pms.repository.StockAllocationRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.masterstock.MasterUnitStockAdjuster;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** {@link StockCorrectionService} implementation (FEATURE_2612_06). */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class StockCorrectionServiceImpl implements StockCorrectionService {

    static final String SAME_COUNT_MESSAGE = "지금 개수와 같습니다.";
    static final String PHOTO_RECEIPT_MESSAGE = "사진 영수증으로 들어온 입고는 정정할 수 없습니다.";
    static final String NOT_CORRECTABLE_MESSAGE = "정정할 수 없는 줄입니다.";
    static final String PRICED_ROW_MESSAGE = "금액이 있는 입고는 「입고 정보 수정」 창에서 정정합니다.";
    static final String NOT_ATTACHABLE_MESSAGE = "이을 수 없는 줄입니다.";
    static final String ATTACH_LOT_MESSAGE = "고른 입고에 이을 수 없습니다.";

    private final StockMovementRepository stockMovementRepository;
    private final PurchaseRecordRepository purchaseRecordRepository;
    private final LotLedgerService lotLedgerService;
    private final StockLedgerService stockLedgerService;
    private final StockDateEditService stockDateEditService;
    private final MasterUnitStockAdjuster masterUnitStockAdjuster;
    private final PurchaseSettingService purchaseSettingService;
    private final StockAllocationRepository stockAllocationRepository;

    @Override
    @Transactional
    public Corrected correct(Long movementId, int quantity, String note) {
        StockMovement row = stockMovementRepository.findById(movementId)
                .orElseThrow(() -> new ResourceNotFoundException("StockMovement", movementId));
        if (row.isCorrection()) {
            throw new IllegalArgumentException(NOT_CORRECTABLE_MESSAGE);
        }
        if (isPhotoReceiptIntake(row)) {
            throw new IllegalArgumentException(PHOTO_RECEIPT_MESSAGE);                       // D5 · D21
        }
        // R3: the target is signed like the row; the difference goes on the combined count.
        List<StockMovement> corrections = stockMovementRepository.findByCorrectedMovementIdInOrderByIdAsc(
                List.of(row.getId()));
        int before = StockCorrections.effectiveQuantity(row, corrections);
        int after = row.getQuantity() > 0 ? quantity : -quantity;
        int delta = after - before;
        if (delta == 0) {
            throw new IllegalArgumentException(SAME_COUNT_MESSAGE);
        }
        // R5: an undecided intake gives back only what no receipt took yet.
        if (LotLedgerServiceImpl.isUndecided(row) && delta < 0) {
            int undecided = before - purchaseRecordRepository.sumAssignedFrom(row.getId());
            if (-delta > undecided) {
                throw new IllegalArgumentException("판매자를 정하지 않은 수량(" + undecided + "개)보다 많이 뺄 수 없습니다.");
            }
        }
        // R6 · D40: a disposal or adjust − takes no more than the seller has, as when it was recorded.
        boolean takesOut = row.getMovementType() == StockMovementType.DISPOSAL
                || (row.getMovementType() == StockMovementType.ADJUST && row.getQuantity() < 0);
        if (takesOut && delta < 0 && purchaseSettingService.isStockLinked()) {
            long limit = stockLedgerService.ownStockLimit(row.getProduct(), row.getSeller());
            if (-delta > limit) {
                throw new IllegalArgumentException("남은 재고 수량(" + limit + "개)보다 많습니다.");
            }
        }

        // R9: a purchase intake leaves a correction purchase record next to its record.
        PurchaseRecord correctionRecord = null;
        if (row.getMovementType() == StockMovementType.STOCK_IN && row.getPurchaseRecord() != null) {
            correctionRecord = purchaseRecordRepository.save(PurchaseRecord.correctionOf(row.getPurchaseRecord(), delta));
        }
        // R2: one correction row on the row's day, place and seller.
        stockMovementRepository.save(StockMovement.builder()
                .product(row.getProduct())
                .seller(row.getSeller())
                .movementType(StockMovementType.ADJUST)
                .reason(StockReason.CORRECTION)
                .reasonNote(note == null || note.isBlank() ? null : note)
                .quantity(delta)
                .location(row.getLocation())
                .movedOn(row.getMovedOn())
                .correctedMovement(row)
                .purchaseRecord(correctionRecord)
                .sourceMovement(null)
                .unitPrice(null)
                .orderLine(null)
                .orderClaim(null)
                .createdBy(currentUsername())
                .build());
        Long productId = row.getProduct().getId();
        stockMovementRepository.flush();
        lotLedgerService.rebuild(productId);                                                 // D25
        // R11 · D23: a return intake or an exchange shipment moves the claim line's master unit stock; an order
        // outbound does not.
        if (row.getOrderClaim() != null && (row.getMovementType() == StockMovementType.RETURN_IN
                || (row.getMovementType() == StockMovementType.DISPOSAL
                && row.getReason() == StockReason.EXCHANGE_SHIP))) {
            masterUnitStockAdjuster.onClaimStockRecorded(row.getOrderClaim().getOrderLine(), productId, delta);
        }
        return new Corrected(before, after);
    }

    @Override
    @Transactional
    public void correctDaily(DailyCorrectRequest request) {
        StockMovement row = stockMovementRepository.findById(request.movementId())
                .orElseThrow(() -> new ResourceNotFoundException("StockMovement", request.movementId()));
        if (isPhotoReceiptIntake(row)) {
            throw new IllegalArgumentException(PHOTO_RECEIPT_MESSAGE);
        }
        // D20: a row with an amount field is corrected in the row popup.
        if (row.isPriceRetypable() || row.isOpeningPriceEditable()) {
            throw new IllegalArgumentException(PRICED_ROW_MESSAGE);
        }
        correct(row.getId(), request.quantity(), request.note());
        if (request.newMovedOn() != null && !request.newMovedOn().equals(row.getMovedOn())) {
            stockDateEditService.moveRow(row.getId(), request.newMovedOn());                // R13: the day last
        }
    }

    @Override
    public List<CorrectionLotView> attachLots(Long movementId) {
        StockMovement row = attachableRow(movementId);
        return lotsOf(row).stream()
                .map(l -> new CorrectionLotView(l.lot().getId(), l.lot().getMovedOn(),
                        l.lot().getSeller().getSellerName(), l.left()))
                .toList();
    }

    @Override
    @Transactional
    public void attach(DailyAttachRequest request) {
        StockMovement row = attachableRow(request.movementId());
        StockMovement lot = lotsOf(row).stream().map(Lot::lot)
                .filter(l -> l.getId().equals(request.lotId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(ATTACH_LOT_MESSAGE));
        // D12: the row becomes a correction row of the lot — every other field (its day included) stays.
        stockMovementRepository.save(row.toBuilder().correctedMovement(lot).build());
        stockMovementRepository.flush();
        lotLedgerService.rebuild(row.getProduct().getId());                                  // D25
    }

    /**
     * D12 · D22: an adjust − that is no correction row, has a seller and has no correction row of its own —
     * {@code corrections} = the correction rows of {@code row}. The daily view's {@code attachable} reads it too.
     */
    public static boolean isAttachable(StockMovement row, List<StockMovement> corrections) {
        return row.getMovementType() == StockMovementType.ADJUST
                && row.getQuantity() != null && row.getQuantity() < 0
                && !row.isCorrection()
                && row.getSeller() != null
                && corrections.isEmpty();
    }

    private StockMovement attachableRow(Long movementId) {
        StockMovement row = stockMovementRepository.findById(movementId)
                .orElseThrow(() -> new ResourceNotFoundException("StockMovement", movementId));
        List<StockMovement> corrections = stockMovementRepository.findByCorrectedMovementIdInOrderByIdAsc(
                List.of(row.getId()));
        if (!isAttachable(row, corrections)) {
            throw new IllegalArgumentException(NOT_ATTACHABLE_MESSAGE);
        }
        return row;
    }

    /**
     * R14: the same product's stock-ins and adjust + of the adjust's seller — no correction row, no photo receipt —
     * latest day then highest id first, each with what is left (02 §3-1: combined count + Σ its pieces).
     */
    private List<Lot> lotsOf(StockMovement adjust) {
        Long productId = adjust.getProduct().getId();
        List<StockMovement> rows = stockMovementRepository.findByProductIdOrderByIdAsc(productId);
        Map<Long, List<StockMovement>> corrections =
                StockCorrections.byCorrectedRow(rows.stream().filter(StockMovement::isCorrection).toList());
        Map<Long, Integer> flow = new HashMap<>();
        for (StockAllocation a : stockAllocationRepository.findByProductIdOrderByIdAsc(productId)) {
            flow.merge(a.getLotMovement().getId(), a.getQuantity(), Integer::sum);
        }
        Long sellerId = adjust.getSeller().getId();
        return rows.stream()
                .filter(m -> m.getMovementType() == StockMovementType.STOCK_IN
                        || m.getMovementType() == StockMovementType.ADJUST)
                .filter(m -> m.getQuantity() > 0 && !m.isCorrection())
                .filter(m -> m.getSeller() != null && Objects.equals(m.getSeller().getId(), sellerId))
                .filter(m -> !isPhotoReceiptIntake(m))
                .sorted(Comparator.comparing(StockMovement::getMovedOn).thenComparing(StockMovement::getId).reversed())
                .map(m -> new Lot(m, StockCorrections.effectiveQuantity(m, corrections.getOrDefault(m.getId(), List.of()))
                        + flow.getOrDefault(m.getId(), 0)))
                .toList();
    }

    private static boolean isPhotoReceiptIntake(StockMovement row) {
        return row.getPurchaseRecord() != null
                && row.getPurchaseRecord().receiptKind() == PurchaseRecord.ReceiptKind.RECEIPT;
    }

    /** One 「고친 입고」 and what is left of it. */
    private record Lot(StockMovement lot, int left) {}

    /** Same source as StockLedgerServiceImpl.currentUsername() (PLAN 2609_28 D9). */
    private String currentUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth == null) ? null : auth.getName();
    }
}
