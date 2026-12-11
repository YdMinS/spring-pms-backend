package com.pms.service.stock;

import com.pms.domain.Product;
import com.pms.domain.PurchaseRecord;
import com.pms.domain.Seller;
import com.pms.dto.request.StockMovementRequest;
import com.pms.dto.response.PurchaseCandidateView;
import com.pms.dto.response.ReturnCandidateView;
import com.pms.dto.response.StockBalanceView;
import com.pms.dto.response.StockMovementView;

import java.time.LocalDate;
import java.util.List;

/**
 * Physical stock ledger — check-in, return check-in, disposal, adjustment and the derived balance
 * (FEATURE_2609_28 / PLAN D5~D10, D14).
 *
 * <p>⚠️ <b>Nothing may write here without a person confirming it</b> (2609_28 D18, revised by
 * PLAN 2609_29 D2). Order sync, schedulers and shipment hooks are still forbidden: every row means
 * "a person confirmed the goods moved", and the moment something automatic writes here the ledger
 * stops describing the warehouse and the feature is worthless. The [입고] click on the purchase list
 * IS that confirmation — {@code PurchaseListService} is therefore a legitimate caller, and so is
 * {@code WorkLineRecorder} (the [저장] click of 「출고 작업」 · 「반품 재입고」 · 「교환 발송」, FEATURE_2611_34).
 *
 * <p>Outbound movements ({@code STOCK_OUT}) are not recorded here — they start from an order and get
 * their own flow.
 */
public interface StockLedgerService {

    /**
     * Records one human-confirmed movement. Sign, unit price, location and createdBy are server-owned. One row is
     * written, then the product is rebuilt ({@code LotLedgerService.rebuild}, FEATURE_2612_06 D24 · D30).
     */
    StockMovementView record(StockMovementRequest request);

    /**
     * How many pieces a disposal or adjust − of {@code seller} may take now (FEATURE_2611_22 D34 · FEATURE_2612_06 R6 ·
     * D40): the smaller of the seller's on-hand balance of the product and what is left of the seller's decided lots.
     */
    long ownStockLimit(Product product, Seller seller);

    /**
     * The stock row of an intake-work purchase whose seller is not decided yet (FEATURE_2610_19 D105 · D117 ⑥):
     * {@code STOCK_IN} · {@code PURCHASE} · seller null · unit price and day from the record.
     */
    StockMovementView recordUndecidedIntake(PurchaseRecord record);

    /**
     * On-hand per (product × seller), derived from the ledger sum (D14 revised by 2609_29 D5).
     * Blank keyword behaves as "no filter"; {@code sellerId} null = every seller.
     * A 「판매자 미정」 row at 0 whose product has no undecided purchase left is not returned (FEATURE_2611_02 D1); every
     * row carries its photo and purchase-price amount (D8 · D28).
     */
    List<StockBalanceView> balances(Long productId, Long sellerId, String keyword);

    /**
     * Ledger rows for a product / seller / period. Both dates optional — defaults to the last 30 days.
     * {@code sellerId} null = every seller, an order outbound row with its corrections merged; with a seller every row
     * merges its corrections and carries 「내 재고」 · 「빌림·빌려줌」 · 「내용」 (FEATURE_2612_06 R20 · R22).
     */
    List<StockMovementView> history(Long productId, Long sellerId, LocalDate from, LocalDate to);

    /** Purchases with goods still not checked in — the source of {@code purchaseRecordId}. */
    List<PurchaseCandidateView> purchaseCandidates(Long productId);

    /** Return claims with goods still not checked back in — the source of {@code orderClaimId}. */
    List<ReturnCandidateView> returnCandidates();
}
