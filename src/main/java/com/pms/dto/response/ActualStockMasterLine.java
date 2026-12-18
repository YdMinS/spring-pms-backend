package com.pms.dto.response;

/** A master using the product (FEATURE_2612_13 / D30 · D31); becomesAlwaysStocked is always false on a switch-on preview. */
public record ActualStockMasterLine(Long masterId, String masterName, String stockMode, String stockState, boolean becomesAlwaysStocked) {
}
