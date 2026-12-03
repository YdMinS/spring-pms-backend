package com.pms.service;

import com.pms.domain.ShipmentParcel;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The one place for Coupang market-direct values, decisions and messages (FEATURE_2612_02 R1 · R2 · R3).
 *
 * <p><b>Purpose</b>: orders of different sellers packed into one real box — Coupang gets the market-direct carrier
 * ({@link #CARRIER_CODE}) and the placeholder invoice ({@link #INVOICE_NUMBER}) for every seller but one, while our own
 * parcel rows keep the real invoice (D1 · D2 · D3).
 *
 * <p><b>File</b>: {@code src/main/java/com/pms/service/MarketDirectDelivery.java}
 *
 * <p><b>Used by</b>: {@code CoupangShipmentInvoiceAdapter} (result file · manual send) · {@code ShipmentConfirmServiceImpl}
 * (Coupang-only guard) · {@code MarketDirectInvoiceServiceImpl} (real invoice registration) · {@code
 * OrderDetailServiceImpl} (order detail flags) · packing (placeholder scan guard).
 *
 * <p>Examples:
 * <pre>{@code
 * Set<String> direct = MarketDirectDelivery.directOrderIds(invoicesByOrderId, accountIdByOrderId);
 * MarketDirectDelivery.requireRealInvoice(invoiceNumber, deliveryCompanyCode);
 * boolean showButton = MarketDirectDelivery.isPlaceholder(parcel);
 * }</pre>
 *
 * <p>❌ Do not copy "DIRECT" or "777777777777" into another class.
 */
public final class MarketDirectDelivery {

    /** Coupang carrier code of market-direct delivery (D2). */
    public static final String CARRIER_CODE = "DIRECT";

    /** The invoice number Coupang receives for a market-direct order (D2). */
    public static final String INVOICE_NUMBER = "777777777777";

    public static final String COUPANG_ONLY_MESSAGE = "업체직송 처리는 쿠팡 주문만 할 수 있습니다";
    public static final String UPDATE_MODE_MESSAGE = "이미 발송처리된 주문은 업체직송으로 바꿀 수 없습니다";
    public static final String PLACEHOLDER_INVOICE_MESSAGE =
            "실제 송장번호를 입력하세요 — 777777777777 은 쿠팡에 보내는 업체직송 번호입니다";
    public static final String DIRECT_CARRIER_MESSAGE =
            "실제 송장의 택배사를 고르세요 — 업체직송은 쿠팡에 보낼 때 자동으로 붙습니다";
    public static final String NOT_PLACEHOLDER_MESSAGE =
            "대표 송장이 777777777777 인 쿠팡 배송 묶음만 실제 송장을 등록할 수 있습니다";
    public static final String SCAN_PLACEHOLDER_MESSAGE = "업체직송 자리표 번호입니다 — 실제 송장을 스캔하세요";

    private MarketDirectDelivery() {
    }

    /**
     * Orders of the result file to send as market-direct (D5 ② · D18 · D19 · R2). Walks the orders in file order (the
     * key order of {@code invoicesByOrderId}); an order without an account (unmatched) or without a representative
     * invoice is skipped; an order whose representative invoice was first seen on a different account is returned.
     *
     * @param invoicesByOrderId  order id → invoices in file order
     * @param accountIdByOrderId order id → marketplace account id (DB orders including already shipped ones · fallback)
     * @return order ids in file order
     */
    public static Set<String> directOrderIds(Map<String, List<String>> invoicesByOrderId,
                                             Map<String, Long> accountIdByOrderId) {
        Set<String> direct = new LinkedHashSet<>();
        Map<String, Long> firstAccountByInvoice = new HashMap<>();
        for (String orderId : invoicesByOrderId.keySet()) {
            Long accountId = accountIdByOrderId.get(orderId);
            if (accountId == null) {
                continue;
            }
            String invoice = InvoiceNumbers.normalize(InvoiceWriteBack.representativeInvoice(invoicesByOrderId,
                    orderId));
            if (invoice == null || invoice.isEmpty()) {
                continue;
            }
            Long firstAccountId = firstAccountByInvoice.putIfAbsent(invoice, accountId);
            if (firstAccountId != null && !firstAccountId.equals(accountId)) {
                direct.add(orderId);
            }
        }
        return direct;
    }

    /**
     * Rejects the placeholder values as a real invoice (R3 · R5) — the invoice first, then the carrier.
     *
     * @param normalizedInvoiceNumber the typed invoice after {@link InvoiceNumbers#normalize}
     * @param deliveryCompanyCode     the chosen carrier code
     */
    public static void requireRealInvoice(String normalizedInvoiceNumber, String deliveryCompanyCode) {
        if (INVOICE_NUMBER.equals(normalizedInvoiceNumber)) {
            throw new IllegalArgumentException(PLACEHOLDER_INVOICE_MESSAGE);
        }
        if (CARRIER_CODE.equals(deliveryCompanyCode)) {
            throw new IllegalArgumentException(DIRECT_CARRIER_MESSAGE);
        }
    }

    /** A representative row holding 777777777777 — the real invoice registration button shows (D20 · R6). */
    public static boolean isPlaceholder(ShipmentParcel parcel) {
        return parcel.isRepresentative() && INVOICE_NUMBER.equals(parcel.getInvoiceNumber());
    }

    /**
     * A real-invoice representative row — the only state in which a bundle may be flagged market-direct
     * (FEATURE_2612_02 D22).
     */
    public static boolean isRealRepresentative(ShipmentParcel parcel) {
        return parcel.isRepresentative() && !INVOICE_NUMBER.equals(parcel.getInvoiceNumber());
    }
}
