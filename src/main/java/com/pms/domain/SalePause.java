package com.pms.domain;

/**
 * 「판매 일시 정지」 reason of a channel option (FEATURE_2612_13 / D62 · D63). Written on ACTUAL-mode masters only —
 * a paused option goes to the market as 0 through {@code ListingStockPolicy.resolve}; the stored stock stays the
 * computed value.
 *
 * <ul>
 *   <li>{@link #MASTER_SOLD_OUT} — the master was marked sold out (D63).</li>
 *   <li>{@link #CHANNEL} — this channel alone was paused (D68).</li>
 * </ul>
 *
 * <p>❌ Do not write it from anywhere but {@code SalePauseWriter} (and {@code NewChannelOptionStock} through it).</p>
 */
public enum SalePause {
    MASTER_SOLD_OUT,
    CHANNEL
}
