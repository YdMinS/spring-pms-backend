package com.pms.service.lotteon;

import lombok.Getter;

/**
 * {@link LotteonApiClient#downloadFile} did not return a file (FEATURE_2612_19 / R1). {@link #getMessage()} is LotteON's
 * own text, null when it gave none — never our key or the address (D4).
 */
@Getter
public class LotteonFileException extends RuntimeException {

    public enum Reason {
        /** This file was not given; the next one may still work. */
        REJECTED,
        /** Key, rate limit or connection trouble: stop this sales channel's round (D27). */
        STOP_ROUND,
        /** Over {@link LotteonApiClient#MAX_FILE_BYTES}. */
        TOO_LARGE
    }

    private final Reason reason;

    public LotteonFileException(Reason reason, String lotteonText) {
        super(lotteonText);
        this.reason = reason;
    }
}
