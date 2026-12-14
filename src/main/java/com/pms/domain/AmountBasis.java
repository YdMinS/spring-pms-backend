package com.pms.domain;

/**
 * Which side of a purchase amount a person last typed (FEATURE_2612_09 D19 · D20): TOTAL = the total, UNIT = the unit
 * price. null on a record or lot = an old row or nobody typed it (D15). A system recompute (kept-amount recompute,
 * correction follow, retyped-amount carry) never changes it (D20); a fill from the registered price sets UNIT (D18).
 */
public enum AmountBasis {
    TOTAL,
    UNIT
}
