package com.pms.service.stock;

import com.pms.domain.PurchaseRecord;
import com.pms.domain.StockMovement;
import com.pms.repository.PurchaseRecordRepository;
import com.pms.repository.StockMovementRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The correction purchase records of a purchase record follow its unit price and its receipt (FEATURE_2612_06 D10 ·
 * D19 · R10).
 *
 * <p>Used by {@code PurchaseReceiptServiceImpl.retypePrices} · {@code PurchaseReceiptServiceImpl.editDailyRow} ·
 * {@code SellerDebtServiceImpl.fillUnitPrice} · {@code BasePriceFillServiceImpl.fillEmptyPrices} — call it right after
 * the original record is saved with its new unit price or receipt.
 *
 * <pre>
 * PurchaseRecord saved = purchaseRecordRepository.save(record.withRetypedAmount(null, unit, latest));
 * correctionRecordPricer.followUnitPrice(saved);
 *
 * PurchaseRecord line = purchaseRecordRepository.save(saved.asReceiptLine(picked));
 * correctionRecordPricer.followReceipt(line);
 * </pre>
 *
 * <p>⚠️ Repositories only — never inject a service here (the services above use it; a service would make a cycle).
 * ❌ Do not price or bind a correction record anywhere else.
 */
@Component
@RequiredArgsConstructor
public class CorrectionRecordPricer {

    private final StockMovementRepository stockMovementRepository;
    private final PurchaseRecordRepository purchaseRecordRepository;

    /**
     * The purchase records of the correction rows of the stock rows of {@code purchaseRecordId} — each record once,
     * correction row id order; empty without a stock row.
     */
    public List<PurchaseRecord> correctionRecordsOf(Long purchaseRecordId) {
        List<Long> rowIds = stockMovementRepository.findByPurchaseRecordIdIn(List.of(purchaseRecordId)).stream()
                .map(StockMovement::getId).toList();
        if (rowIds.isEmpty()) {
            return List.of();
        }
        List<PurchaseRecord> records = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (StockMovement correction : stockMovementRepository.findByCorrectedMovementIdInOrderByIdAsc(rowIds)) {
            PurchaseRecord record = correction.getPurchaseRecord();
            if (record != null && seen.add(record.getId())) {
                records.add(record);
            }
        }
        return records;
    }

    /** The correction records take {@code record}'s unit price (D19); nothing happens while it has none. */
    public void followUnitPrice(PurchaseRecord record) {
        if (record.getUnitPrice() == null) {
            return;
        }
        for (PurchaseRecord correction : correctionRecordsOf(record.getId())) {
            purchaseRecordRepository.save(correction.withRetypedAmount(null, record.getUnitPrice(), false));
        }
    }

    /** The correction records become lines of {@code record}'s receipt (D10); nothing happens without one. */
    public void followReceipt(PurchaseRecord record) {
        if (record.getReceipt() == null) {
            return;
        }
        for (PurchaseRecord correction : correctionRecordsOf(record.getId())) {
            purchaseRecordRepository.save(correction.asReceiptLine(record.getReceipt()));
        }
    }
}
