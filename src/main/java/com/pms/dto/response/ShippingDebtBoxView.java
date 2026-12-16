package com.pms.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One box line under a 「배송비」 month line of 「사업자 간 채무」 (FEATURE_2612_10 D10 · D27 · D32).
 *
 * @param parcelId       the cost carrier row id (screen key)
 * @param packedOn       the KST packed day
 * @param orderNumbers   market order numbers of the debtor in the box, ascending, each once
 * @param carrierName    the carrier name, else the carrier code, else null
 * @param invoiceNumber  the invoice number
 * @param deliveryCharge the delivery charge share; null = 「금액 모름」 (D16)
 * @param boxCharge      the box charge share
 * @param sellerCount    the sellers sharing the box — 1 = alone, 2 or more = a combined box
 */
public record ShippingDebtBoxView(
        Long parcelId,
        LocalDate packedOn,
        List<String> orderNumbers,
        String carrierName,
        String invoiceNumber,
        BigDecimal deliveryCharge,
        BigDecimal boxCharge,
        int sellerCount
) {}
