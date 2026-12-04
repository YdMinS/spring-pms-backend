package com.pms.dto.response;

/**
 * One component product of the unit stock screen (FEATURE_2612_03 / E3).
 *
 * @param unitStock stored unit stock (null = not entered)
 * @param balance   intake balance — sum of positive seller balances (D31); null when the stock link is off
 */
public record MasterUnitStockLine(Long productId, String productName, Integer unitStock, Long balance) {
}
