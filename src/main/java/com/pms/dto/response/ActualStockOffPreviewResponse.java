package com.pms.dto.response;

import java.util.List;

/** Switch-off preview (FEATURE_2612_13 / E10 · D31). */
public record ActualStockOffPreviewResponse(List<ActualStockMasterLine> masters) {
}
