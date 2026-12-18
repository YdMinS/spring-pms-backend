package com.pms.dto.response;

import java.util.List;

/** D74 · D23: another master sharing an actual-stock product. */
public record RelatedMasterLine(Long masterId, String masterName, String stockMode, List<String> sharedProductNames, String stockState) {
}
