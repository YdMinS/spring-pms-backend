package com.pms.service.shipping;

import com.pms.domain.Seller;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/**
 * One debtor's share of one packed box (FEATURE_2612_10 D27 · R6 ~ R9) — computed by {@code ShippingDebtCalculator},
 * never stored (D1).
 *
 * @param debtor         the seller of the sales channel of the box rows' orders
 * @param creditor       the seller who pays the debtor's shipping cost in that month
 * @param packedOn       the KST packed day
 * @param parcelId       the cost carrier row id
 * @param orderNumbers   distinct market order numbers of the debtor's rows in the box, ascending
 * @param carrierName    the carrier name, else the carrier code, else null
 * @param invoiceNumber  the cost carrier row's invoice number
 * @param deliveryCharge the delivery charge share; null = 「금액 모름」 (D16)
 * @param boxCharge      the box charge share
 * @param sellerCount    the sellers of the box (R7)
 */
public record ShippingDebtShare(
        Seller debtor,
        Seller creditor,
        LocalDate packedOn,
        Long parcelId,
        List<String> orderNumbers,
        String carrierName,
        String invoiceNumber,
        BigDecimal deliveryCharge,
        BigDecimal boxCharge,
        int sellerCount
) {

    /** The amount of the share known so far: the delivery charge (0 when unknown) plus the box charge. */
    public BigDecimal knownAmount() {
        return (deliveryCharge == null ? BigDecimal.ZERO : deliveryCharge).add(boxCharge);
    }

    /** The month the share belongs to — the month of the KST packed day (D6). */
    public YearMonth month() {
        return YearMonth.from(packedOn);
    }
}
