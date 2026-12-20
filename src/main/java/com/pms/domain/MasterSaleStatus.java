package com.pms.domain;

/**
 * Sale status a person sets on a master (FEATURE_2612_17 / D8): STOPPED = every market gets stock 0 until a person
 * resumes it. ❌ Not the sold-out state — that is MasterStockState.
 */
public enum MasterSaleStatus {
    SELLING,
    STOPPED
}
