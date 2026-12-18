package com.pms.dto.response;

/**
 * One channel option still paused after a human save raised a product stock (FEATURE_2612_13 / D66 · R7). Carried in
 * {@code ResponseDTO.pausedOptions}; the screen asks whether to sell them again.
 *
 * @param salePause {@code MASTER_SOLD_OUT} or {@code CHANNEL}
 * @param platform  {@code Platform} name of the channel
 */
public record PausedOptionView(Long listingOptionId, Long masterId, String masterName, Long listingId,
                               String sellerName, String platform, String optionName, String salePause) {
}
