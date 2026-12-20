package com.pms.service.masterstock;

import com.pms.dto.request.ActualStockMethodRequest;
import com.pms.dto.request.ActualStockOffRequest;
import com.pms.dto.request.ActualStockOnRequest;
import com.pms.dto.response.ActualStockOffPreviewResponse;
import com.pms.dto.response.ActualStockOnPreviewResponse;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.ProductActualStockResponse;

import java.util.Collection;
import java.util.List;

/**
 * The actual stock of products: switch on · switch off · counting method · read (FEATURE_2612_13 / E8 ~ E13 · D26 ·
 * D28 ~ D35 · D45 · D51 · D69 · D79 · R9 · R10).
 *
 * <p>The numbers are computed by {@link ProductStockSync} only; the pauses are written by {@link SalePauseWriter}
 * only.</p>
 */
public interface ProductActualStockService {

    /** E8: the requested products, the masters changing with them (D30) and the seller balances (D45 · D80 ①). */
    ActualStockOnPreviewResponse onPreview(List<Long> productIds);

    /** E9: switches the products on (R9) — the market push is done by {@code ProductStockSync.recompute}. */
    MasterStockBatchResponse turnOn(ActualStockOnRequest request);

    /** E10: the masters using the products, and which of them become ALWAYS_STOCKED (D31). */
    ActualStockOffPreviewResponse offPreview(List<Long> productIds);

    /**
     * E11: switches the products off (D31 · D51 ② · D69 ① · R10). A stopped releaseMasterId is resumed in the same save;
     * the other stopped masters stay stopped (FEATURE_2612_17 / D19).
     */
    MasterStockBatchResponse turnOff(ActualStockOffRequest request);

    /** E12: the actual-stock section of the product detail (D32). */
    ProductActualStockResponse get(Long productId);

    /** E13: integrated ↔ per seller, recomputed without any input (D26 · D34). */
    MasterStockBatchResponse changeMethod(Long productId, ActualStockMethodRequest request);

    /**
     * R13 · D76 · R1: called by the product merge before any row moves — locks the components of the masters using
     * either product and writes the merged actual-stock mark on the target. Both off = {@link MergeStockPlan#NONE}.
     */
    MergeStockPlan beforeMerge(Long sourceId, Long targetId);

    /**
     * R13 · D76 → D69 ②: called by the product merge after the emptied masters are deleted — drops the source's unit
     * stock rows, refreshes the stock mode of the surviving masters (zeros to pauses on the newly ACTUAL ones) and
     * recomputes the target. The one push is the recompute's (R9).
     */
    void afterMerge(MergeStockPlan plan, Long sourceId, Long targetId, Collection<Long> deletedMasterIds);

    /**
     * R14 · D58 · D69 ② · D71: the deploy-time switch of the current tenant — turns on (integrated) every product of
     * an ACTUAL master that is still off. No ledger row. Returns the number of products turned on.
     */
    int migrateCurrentTenant();
}
