package com.pms.service;

import com.pms.dto.request.ParcelCarrierRequest;

/**
 * Writes the picked carrier on every given parcel or none (FEATURE_2612_01 R1).
 */
public interface ParcelCarrierService {

    /** Writes the picked carrier on every given parcel or none (FEATURE_2612_01 R1). */
    void assign(ParcelCarrierRequest request);
}
