package com.pms.dto.response;

/**
 * One channel option the market refused (FEATURE_2612_03 / D13) — its stock is saved.
 *
 * @param sellerName  the listing's seller (null = none)
 * @param platform    {@code Platform} name (null = unknown)
 * @param optionName  the channel option
 * @param message     the market's own text (null = none)
 */
public record MasterStockFailure(String sellerName, String platform, String optionName, String message) {
}
