package com.pms.dto.response;

/** One requested product of a switch-on preview (FEATURE_2612_13 / E8). */
public record ActualStockProductLine(Long productId, String productName, boolean actualStock, boolean perSeller) {
}
