package com.pms.dto.response;

import java.util.List;

/** Results of a batch sold-out / release (FEATURE_2612_03 / E1 · E2), in request order (repeats removed). */
public record MasterStockBatchResponse(List<MasterStockResult> results) {
}
