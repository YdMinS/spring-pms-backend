package com.pms.service.stock;

import com.pms.dto.request.DailyAttachRequest;
import com.pms.dto.request.DailyCorrectRequest;
import com.pms.dto.response.CorrectionLotView;

import java.util.List;

/**
 * Correction rows of 「일별 입출고 내역」 (FEATURE_2612_06 D1 · D3 · D12 · D22).
 *
 * <p>🔴 The only place that writes correction rows and ties an old adjust − to a lot. Every write ends in
 * {@code LotLedgerService.rebuild} of the product (D25).
 *
 * <p>❌ Never changes an order line's sales, settlement or 「출고 확인」 count (D27).
 *
 * <p>Used by {@code StockDailyController} · {@code PurchaseReceiptServiceImpl.editDailyRow}.
 *
 * <pre>
 * StockCorrectionService.Corrected c = stockCorrectionService.correct(row.getId(), 4, "recount");   // 19 → 4
 * stockCorrectionService.attach(new DailyAttachRequest(adjustId, lotId));
 * </pre>
 */
public interface StockCorrectionService {

    /** The combined count of the corrected row before and after (signed). */
    record Corrected(int before, int after) {}

    /**
     * One correction row (R2 · R3): the difference between the right count (signed like the row) and the combined
     * count. 400 texts = PLAN §3-4.
     */
    Corrected correct(Long movementId, int quantity, String note);

    /** {@code POST /daily/correct}: a row without an amount field, then its new day when one is sent. */
    void correctDaily(DailyCorrectRequest request);

    /** 「고친 입고」 of an attachable adjust − (R14). */
    List<CorrectionLotView> attachLots(Long movementId);

    /** Ties an old adjust − to one of its 「고친 입고」 — it becomes a correction row of that lot (D12 · D22). */
    void attach(DailyAttachRequest request);
}
