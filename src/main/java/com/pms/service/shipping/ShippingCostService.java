package com.pms.service.shipping;

import com.pms.dto.response.ShippingCostByChannelResponse;
import com.pms.dto.response.ShippingCostDateRow;

import java.time.LocalDate;
import java.util.List;

/**
 * The 「택배비 내역」 report — parcel counts and carrier charges per seller and channel, or per day / month
 * (FEATURE_2611_35 D1 · D20).
 *
 * <p>Period defaults: {@code to} = today (KST), {@code from} = first day of {@code to}'s month. {@code from} after
 * {@code to} throws {@link IllegalArgumentException} (→ 400).
 */
public interface ShippingCostService {

    ShippingCostByChannelResponse byChannel(LocalDate from, LocalDate to);

    List<ShippingCostDateRow> byDate(LocalDate from, LocalDate to, ShippingCostUnit unit, Long sellerId, Long accountId);
}
