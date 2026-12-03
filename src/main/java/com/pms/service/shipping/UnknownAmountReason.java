package com.pms.service.shipping;

import java.time.LocalDate;

/**
 * Why a packed parcel has no carrier charge (FEATURE_2612_01 D1 · D3 · D4) — the three branches of
 * {@link DeliveryChargeBook#costOn}, and the one place the reason text lives.
 */
public enum UnknownAmountReason {

    /** The order platform is null, or the parcel carrier code is null or blank. */
    CARRIER_UNKNOWN,

    /** The (platform, carrier code) pair is not in {@code platform_carrier_code}. */
    CARRIER_NOT_REGISTERED,

    /** The carrier is known but has no rate effective on or before the packed day. */
    NO_RATE_ON_DAY;

    /**
     * The reason text shown in the list (FEATURE_2612_01 §3-5).
     *
     * @param carrierLabel carrier name, or the carrier code when the name is unknown
     * @param packedDate   KST day the parcel was packed
     * @return the text for this reason
     */
    public String text(String carrierLabel, LocalDate packedDate) {
        return switch (this) {
            case CARRIER_UNKNOWN -> "택배사 모름";
            case CARRIER_NOT_REGISTERED -> "등록 안 된 택배사 — " + carrierLabel + " · 택배사 관리에 등록하세요";
            case NO_RATE_ON_DAY -> "그 날짜 단가 없음 — 택배비 설정에서 " + packedDate.toString() + " 이전 단가를 넣으세요";
        };
    }
}
