package com.pms.dto.response;

import java.util.List;

/** Switch-on preview (FEATURE_2612_13 / E8 · D30 · D45 · D80 ①). */
public record ActualStockOnPreviewResponse(boolean stockLinked, List<ActualStockProductLine> products, List<ActualStockMasterLine> masters, List<SellerBalanceLine> sellers) {
}
