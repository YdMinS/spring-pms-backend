package com.pms.service.shipping;

import com.pms.domain.Platform;
import com.pms.domain.ShipmentParcel;
import com.pms.service.CarrierCodeService;
import com.pms.service.CarrierOption;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * The one carrier name rule of a parcel row (FEATURE_2612_01 R7): the parcel's own name, else the name of its code
 * among the platform's carrier options, else null.
 *
 * <p><b>File</b>: {@code src/main/java/com/pms/service/shipping/CarrierNameLookup.java}
 *
 * <p><b>Used by</b>: {@code ShippingCostServiceImpl.unknownAmounts} (「금액 모름」 list) · {@code ShippingDebtCalculator}
 * (shipping debts of 「사업자 간 채무」, FEATURE_2612_10).
 *
 * <p>Examples:
 * <pre>{@code
 * Map<Platform, List<CarrierOption>> optionsByPlatform = new EnumMap<>(Platform.class);   // one per request
 * String name = carrierNameLookup.nameOf(parcel, order.getPlatform(), optionsByPlatform);
 * String label = name != null ? name : parcel.getCarrierCode();
 * }</pre>
 *
 * <p>No {@code @Transactional}: joins the caller's transaction.
 *
 * <p>❌ Do not look up a parcel's carrier name elsewhere — call {@link #nameOf}.
 */
@Component
@RequiredArgsConstructor
public class CarrierNameLookup {

    private final CarrierCodeService carrierCodeService;

    /**
     * The carrier name of a parcel row: its own name, else the name of its code among the platform's carrier options
     * (read once per platform per request through {@code optionsByPlatform}), else null.
     *
     * @param parcel            the row
     * @param platform          the platform of the row's order
     * @param optionsByPlatform the request's cache of carrier options, filled on first use of a platform
     * @return the name, or null
     */
    public String nameOf(ShipmentParcel parcel, Platform platform,
                         Map<Platform, List<CarrierOption>> optionsByPlatform) {
        if (parcel.getCarrierName() != null && !parcel.getCarrierName().isBlank()) {
            return parcel.getCarrierName();
        }
        String code = parcel.getCarrierCode();
        if (code == null || platform == null) {
            return null;
        }
        return optionsByPlatform.computeIfAbsent(platform, carrierCodeService::findOptions).stream()
                .filter(option -> option.deliveryCompanyCode().equals(code))
                .findFirst()
                .map(CarrierOption::carrierName)
                .orElse(null);
    }
}
