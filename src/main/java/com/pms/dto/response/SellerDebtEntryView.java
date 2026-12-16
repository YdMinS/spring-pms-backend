package com.pms.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One cause line of a seller pair (FEATURE_2610_19 D51 · D90 · D141 · D143).
 *
 * <p>kind {@code BORROW} = 「출고 차용」: from = the borrower (order seller), to = the lender; amount null = 「미기입」.
 * kind {@code SETTLEMENT} = 「돈 정리」: from = the payer, to = the receiver.
 * kind {@code SHIPPING} = 「배송비」 (FEATURE_2612_10 D10 · D35): one line per debtor and month — from = the debtor, to = the seller who paid, id null, date = the last packed day, amount = the known shares; month · soloBoxCount · combinedBoxCount · shippingUnknownCount · boxes are set only on this kind.
 *
 * @param canFillPrice [단가 입력] — the lot behind a 「미기입」 row has no unit price (D141), or its unit price was filled
 *                     from the registered price (FEATURE_2611_17 D22)
 * @param canEditPrice [단가 수정] — that lot's unit price was typed on this screen (D143 ①)
 */
public record SellerDebtEntryView(
        String kind,
        Long id,
        LocalDate date,
        Long fromSellerId,
        String fromSellerName,
        Long toSellerId,
        String toSellerName,
        String orderNumber,
        String productName,
        Integer quantity,
        BigDecimal unitPrice,
        BigDecimal amount,
        boolean canFillPrice,
        boolean canEditPrice,
        String memo,
        boolean cancelled,
        String month,
        Integer soloBoxCount,
        Integer combinedBoxCount,
        Integer shippingUnknownCount,
        List<ShippingDebtBoxView> boxes
) {}
