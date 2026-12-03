package com.pms.service;

import com.pms.dto.request.ExtraParcelRequest;

/**
 * Extra box labels of a delivery bundle after shipping — add and delete (FEATURE_2611_35 D14 · D19 · D22).
 */
public interface ExtraParcelService {

    /**
     * Adds extra box labels to a bundle that has a representative invoice, with its carrier and hand-picked flag
     * (FEATURE_2611_35 D14 · D15 · R8 · FEATURE_2612_01 D15).
     */
    void add(ExtraParcelRequest request);

    /** Deletes one extra box label that is not packed — never the representative (D19 · D22 · R9). */
    void delete(Long parcelId);
}
