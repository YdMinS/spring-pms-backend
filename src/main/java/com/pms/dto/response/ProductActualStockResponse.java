package com.pms.dto.response;

import java.time.LocalDateTime;
import java.util.List;

/** The 「실제 재고」 section of the product detail (FEATURE_2612_13 / E12 · D32). */
public record ProductActualStockResponse(Long productId, String productName, boolean actualStock, boolean perSeller, LocalDateTime actualStockSince, Integer unitStock, List<SellerStockLine> sellerStocks, List<ActualStockMasterLine> masters) {
}
