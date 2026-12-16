package com.pms.dto.response;

import java.math.BigDecimal;

/**
 * Counts of one 「택배비 내역」 row (FEATURE_2611_35 PLAN §3-4).
 *
 * @param packedCount        packed parcels, including those whose amount is unknown
 * @param amount             sum of 「registered cost × (1 + VAT when 「택배비에 부가세 10% 더하기」 is on), rounded to the won」 of the packed parcels with a rate
 * @param unknownAmountCount packed parcels whose rate could not be found (D7)
 * @param unpackedCount      parcels not packed yet (D25)
 */
public record ShippingCostCounts(int packedCount, BigDecimal amount, int unknownAmountCount, int unpackedCount) {
}
