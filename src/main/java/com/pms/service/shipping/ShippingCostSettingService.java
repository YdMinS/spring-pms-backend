package com.pms.service.shipping;

import com.pms.dto.request.ShippingCostSettingRequest;
import com.pms.dto.response.ShippingCostSettingResponse;

import java.math.BigDecimal;

/**
 * Tenant shipping cost VAT settings (FEATURE_2612_10 D9 · R4).
 *
 * <p>{@link #carrierVatRate()} · {@link #boxVatRate()} are the only place that picks the VAT rate of a carrier
 * charge or a box cost — ❌ do not read the setting row elsewhere.
 */
public interface ShippingCostSettingService {

    ShippingCostSettingResponse get();

    ShippingCostSettingResponse update(ShippingCostSettingRequest request);

    /** The VAT rate added to a carrier charge: the fee VAT rate when 「택배비에 부가세 10% 더하기」 is on, else 0. */
    BigDecimal carrierVatRate();

    /** The VAT rate added to a box cost: the fee VAT rate when 「상자비에 부가세 10% 더하기」 is on, else 0. */
    BigDecimal boxVatRate();
}
