package com.pms.service.shipping;

import com.pms.domain.CarrierRate;
import com.pms.domain.Platform;
import com.pms.domain.PlatformCarrierCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * One full read of the carrier rate table: (platform, platform carrier code) → our carrier → the latest rate on or
 * before a day.
 *
 * <p>This is the rate rule of {@code PackingSavingsServiceImpl.RateBook}, kept as a second copy because D2 leaves
 * packing savings untouched (FEATURE_2611_35 PLAN §5).
 * Rates of one carrier are sorted by {@link CarrierRate#appliesFrom} descending (FEATURE_2612_10 R2), then the later effective date first (D36),
 * then {@code is_default = true} first, then id — {@code is_default} only breaks ties, it does not filter.
 *
 * <p>❌ Do not look rates up per parcel — build this once per request with {@link #of}.
 */
public record DeliveryChargeBook(Map<String, Long> carrierByPlatformCode,
                                 Map<Long, List<CarrierRate>> ratesByCarrier) {

    /** Builds the book from the platform code table and the rate table, both read with their carrier. */
    public static DeliveryChargeBook of(List<PlatformCarrierCode> codes, List<CarrierRate> rates) {
        Map<String, Long> carrierByPlatformCode = new HashMap<>();
        for (PlatformCarrierCode code : codes) {
            carrierByPlatformCode.put(key(code.getPlatform(), code.getDeliveryCompanyCode()),
                    code.getCarrier().getId());
        }
        Map<Long, List<CarrierRate>> ratesByCarrier = rates.stream()
                .collect(Collectors.groupingBy(rate -> rate.getCarrier().getId()));
        ratesByCarrier.values().forEach(list -> list.sort(
                Comparator.comparing(CarrierRate::appliesFrom).reversed()
                        .thenComparing(Comparator.comparing(CarrierRate::getEffectiveDate).reversed())
                        .thenComparing(Comparator.comparing(
                                (CarrierRate rate) -> Boolean.TRUE.equals(rate.getIsDefault())).reversed())
                        .thenComparing(CarrierRate::getId)));
        return new DeliveryChargeBook(carrierByPlatformCode, ratesByCarrier);
    }

    /**
     * The registered cost of one parcel of that carrier on {@code on}. Empty when the code is null or blank, the
     * platform is null, the code maps to no carrier, or the carrier has no rate on or before that day.
     */
    public Optional<BigDecimal> costOn(Platform platform, String platformCarrierCode, LocalDate on) {
        if (platform == null || platformCarrierCode == null || platformCarrierCode.isBlank() || on == null) {
            return Optional.empty();
        }
        Long carrierId = carrierIdOf(platform, platformCarrierCode);
        if (carrierId == null) {
            return Optional.empty();
        }
        return rateOn(carrierId, on).map(CarrierRate::getCost);
    }

    /**
     * Why {@link #costOn} is empty for the same input, or empty when it has a cost (FEATURE_2612_01 R6).
     */
    public Optional<UnknownAmountReason> missingReason(Platform platform, String platformCarrierCode, LocalDate on) {
        if (platform == null || platformCarrierCode == null || platformCarrierCode.isBlank()) {
            return Optional.of(UnknownAmountReason.CARRIER_UNKNOWN);
        }
        Long carrierId = carrierIdOf(platform, platformCarrierCode);
        if (carrierId == null) {
            return Optional.of(UnknownAmountReason.CARRIER_NOT_REGISTERED);
        }
        if (rateOn(carrierId, on).isEmpty()) {
            return Optional.of(UnknownAmountReason.NO_RATE_ON_DAY);
        }
        return Optional.empty();
    }

    /** Our carrier of a non-blank platform code, or null when the code is not registered. */
    private Long carrierIdOf(Platform platform, String platformCarrierCode) {
        return carrierByPlatformCode.get(key(platform, platformCarrierCode));
    }

    /** The first sorted rate of the carrier effective on or before {@code on}; empty when {@code on} is null. */
    private Optional<CarrierRate> rateOn(Long carrierId, LocalDate on) {
        if (on == null) {
            return Optional.empty();
        }
        return ratesByCarrier.getOrDefault(carrierId, List.of()).stream()
                .filter(rate -> !rate.appliesFrom().isAfter(on))
                .findFirst();
    }

    private static String key(Platform platform, String code) {
        return platform + "|" + code.trim().toUpperCase();
    }
}
