package com.pms.service.masterstock;

import com.pms.dto.request.ActualStockMethodRequest;
import com.pms.dto.request.ActualStockOffRequest;
import com.pms.dto.request.ActualStockOnRequest;
import com.pms.dto.response.ActualStockOffPreviewResponse;
import com.pms.dto.response.ActualStockOnPreviewResponse;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.ProductActualStockResponse;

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

    /** E11: switches the products off (D31 · D51 ② · D69 ① · R10). */
    MasterStockBatchResponse turnOff(ActualStockOffRequest request);

    /** E12: the actual-stock section of the product detail (D32). */
    ProductActualStockResponse get(Long productId);

    /** E13: integrated ↔ per seller, recomputed without any input (D26 · D34). */
    MasterStockBatchResponse changeMethod(Long productId, ActualStockMethodRequest request);
}
