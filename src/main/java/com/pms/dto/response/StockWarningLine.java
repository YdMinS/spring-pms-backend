package com.pms.dto.response;

/** D48: an actual-stock product still above 0 (sellerName null = integrated). */
public record StockWarningLine(Long productId, String productName, String sellerName, int unitStock) {
}
