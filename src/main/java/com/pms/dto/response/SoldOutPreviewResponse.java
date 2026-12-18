package com.pms.dto.response;

import java.util.List;

/** Sold-out confirmation preview (FEATURE_2612_13 / E1P · D48 · D74). */
public record SoldOutPreviewResponse(List<StockWarningLine> stockWarnings, List<RelatedMasterLine> relatedMasters) {
}
