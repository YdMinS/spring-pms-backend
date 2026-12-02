package com.pms.dto.response;

/** One 「택배비 내역」 date row — {@code period} = {@code yyyy-MM-dd} (DAY) or {@code yyyy-MM} (MONTH). */
public record ShippingCostDateRow(String period, ShippingCostCounts counts) {
}
