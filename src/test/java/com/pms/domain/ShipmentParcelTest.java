package com.pms.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Who may pick a parcel's carrier by hand (FEATURE_2612_01 R2 · §3-5). */
class ShipmentParcelTest {

    @Test
    void testCarrierPickableFollowsStatusCodeAndFlag() {
        assertThat(parcel(ParcelStatus.PACKED, null, false).isCarrierPickable()).isTrue();
        assertThat(parcel(ParcelStatus.PENDING, "  ", false).isCarrierPickable()).isTrue();
        assertThat(parcel(ParcelStatus.PACKED, "CJGLS", true).isCarrierPickable()).isTrue();
        assertThat(parcel(ParcelStatus.PACKED, "CJGLS", false).isCarrierPickable()).isFalse();
        assertThat(parcel(ParcelStatus.UNUSED, null, false).isCarrierPickable()).isFalse();
    }

    private ShipmentParcel parcel(ParcelStatus status, String carrierCode, boolean carrierPickedByHand) {
        return ShipmentParcel.builder()
                .status(status)
                .carrierCode(carrierCode)
                .carrierPickedByHand(carrierPickedByHand)
                .build();
    }
}
