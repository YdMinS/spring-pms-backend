package com.pms.service.packing;

import com.pms.domain.OrderShipment;
import com.pms.domain.ParcelStatus;
import com.pms.domain.ShipmentParcel;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static com.pms.service.packing.PackingFixtures.OTHER_PARCEL_ID;
import static com.pms.service.packing.PackingFixtures.PARCEL_ID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * One physical box closed for several delivery bundles (FEATURE_2612_02 D9 · R9).
 */
class CombinedParcelsTest {

    private static final String REAL_INVOICE = "555000111222";
    private static final LocalDateTime TEN = LocalDateTime.of(2026, 11, 2, 10, 0);
    private static final LocalDateTime ELEVEN = LocalDateTime.of(2026, 11, 2, 11, 0);

    private static OrderShipment bundle(Long id, boolean marketDirect) {
        return PackingFixtures.shipment(id, "ORD-" + id).toBuilder().marketDirectDelivery(marketDirect).build();
    }

    private static ShipmentParcel packed(Long id, OrderShipment bundle, String invoice, LocalDateTime packedAt) {
        return PackingFixtures.parcel(id, bundle, ParcelStatus.PACKED, 1).toBuilder()
                .invoiceNumber(invoice)
                .packedAt(packedAt)
                .build();
    }

    @Test
    void testCostCarrierPrefersUnflaggedBundle() {
        ShipmentParcel flagged = PackingFixtures.parcel(PARCEL_ID, bundle(500L, true), ParcelStatus.PACKED, 1);
        ShipmentParcel unflagged =
                PackingFixtures.parcel(OTHER_PARCEL_ID, bundle(501L, false), ParcelStatus.PACKED, 1);

        assertThat(CombinedParcels.costCarrier(List.of(flagged, unflagged)).getId()).isEqualTo(OTHER_PARCEL_ID);

        ShipmentParcel bothFlagged =
                PackingFixtures.parcel(OTHER_PARCEL_ID, bundle(501L, true), ParcelStatus.PACKED, 1);

        assertThat(CombinedParcels.costCarrier(List.of(flagged, bothFlagged)).getId()).isEqualTo(PARCEL_ID);
    }

    @Test
    void testNonCarrierIdsGroupsByInvoiceAndPackedAt() {
        ShipmentParcel p900 = packed(900L, bundle(500L, false), REAL_INVOICE, TEN);
        ShipmentParcel p901 = packed(901L, bundle(501L, false), REAL_INVOICE, TEN);
        ShipmentParcel p902 = packed(902L, bundle(502L, false), REAL_INVOICE, ELEVEN);
        ShipmentParcel p903 = packed(903L, bundle(503L, false), null, TEN);

        assertThat(CombinedParcels.nonCarrierIds(List.of(p900, p901, p902, p903))).containsExactly(901L);
    }

    /** FEATURE_2612_10 R6: PACKED rows grouped by (invoice, packedAt); boxes ordered by their smallest id. */
    @Test
    void testBoxesGroupByInvoiceAndPackedAt() {
        ShipmentParcel p1 = packed(1L, bundle(501L, false), REAL_INVOICE, TEN);
        ShipmentParcel p2 = packed(2L, bundle(502L, false), REAL_INVOICE, TEN);
        ShipmentParcel p3 = packed(3L, bundle(503L, false), REAL_INVOICE, ELEVEN);
        ShipmentParcel p4 = packed(4L, bundle(504L, false), REAL_INVOICE, TEN).toBuilder()
                .status(ParcelStatus.PENDING).build();

        List<List<Long>> ids = CombinedParcels.boxes(List.of(p1, p2, p3, p4)).stream()
                .map(box -> box.stream().map(ShipmentParcel::getId).toList())
                .toList();

        assertThat(ids).containsExactly(List.of(1L, 2L), List.of(3L));
    }
}
