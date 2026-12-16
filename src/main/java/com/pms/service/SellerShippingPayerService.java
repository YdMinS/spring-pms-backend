package com.pms.service;

import com.pms.dto.request.ShippingPayerRequest;
import com.pms.dto.response.ShippingPayerView;

import java.util.List;

/** The 「배송비 대납」 history of one seller (FEATURE_2612_10 R13 · P1 · P2 · P3). Lists are newest month first. */
public interface SellerShippingPayerService {

    List<ShippingPayerView> list(Long sellerId);

    /** Saves the row of that month (overwrites the same month), then returns the seller's whole history. */
    List<ShippingPayerView> save(Long sellerId, ShippingPayerRequest request);

    /** Deletes one row of the seller, then returns the seller's whole history. */
    List<ShippingPayerView> delete(Long sellerId, Long payerId);
}
