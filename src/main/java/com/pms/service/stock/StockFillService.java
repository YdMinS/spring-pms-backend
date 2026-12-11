package com.pms.service.stock;

import com.pms.dto.request.StockFillRequest;
import com.pms.dto.response.FillCandidateView;
import com.pms.dto.response.FillLotView;

import java.util.List;

/**
 * An order outbound row that left without a lot, filled later from a lot (FEATURE_2611_22). ADMIN only through
 * {@code StockFillController}.
 *
 * <p>🔴 <b>The only place</b> a person ties an empty piece of an order outbound row to a lot: one pinned
 * {@code stock_allocation} piece per line, no split row (FEATURE_2612_06 D33 · D36), then {@code LotLedgerService.rebuild}.
 *
 * <p>❌ Never automatic (D3 · {@code StockMovement} 「Nothing automatic writes here」): only a person's [채우기] fills.
 * Stock link off = nothing to fill (D11 · D35). Only order outbound rows written at or after the last time the stock
 * link was turned on are filled (D11 · D16 · D28); a lot that is a return is never used (D18).
 */
public interface StockFillService {

    /**
     * The 「채울까요?」 window after an intake save (D19 · D23 · D30 · D31 · D32): per product of {@code lotIds} (first
     * appearance order) with at least one row to fill, its saved lots in that order, each with every row to fill in D17
     * order and the pieces checked at first. Ids that are not a lot that may fill, or have nothing left, are skipped;
     * stock link off = empty.
     */
    List<FillCandidateView> candidates(List<Long> lotIds);

    /** 「일별 입출고 내역」 [입고로 채우기] (D15): the lots of that row's product with a piece left, day then record order. */
    List<FillLotView> lots(Long movementId);

    /**
     * [채우기] (D5 · D6 · D8 · D9 · D10 · D13 · D15 · D23 · D32): every check first (the first refusal is the 400
     * message), then each line in order, then every touched product is rebuilt (FEATURE_2612_06 D25). No notice is
     * returned (D13).
     */
    void fill(StockFillRequest request);
}
