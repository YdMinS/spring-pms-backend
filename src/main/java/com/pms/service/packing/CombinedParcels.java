package com.pms.service.packing;

import com.pms.domain.ParcelStatus;
import com.pms.domain.ShipmentParcel;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One physical box closed for several delivery bundles that share a real invoice (FEATURE_2612_02 D8 · D9). The cost
 * carrier is the only row that carries the box and delivery cost; rows closed together share invoice number and
 * packedAt.
 *
 * <p><b>File</b>: {@code src/main/java/com/pms/service/packing/CombinedParcels.java}
 *
 * <p><b>Used by</b>: {@code PackingServiceImpl} (complete · box change) · {@code ShippingCostServiceImpl} (shipping
 * cost report) · {@code PackingSavingsServiceImpl} (packing savings) · {@code ShippingDebtCalculator} (shipping debts of 「사업자 간 채무」).
 *
 * <p>Examples:
 * <pre>{@code
 * ShipmentParcel carrier = CombinedParcels.costCarrier(group);
 * List<ShipmentParcel> box = CombinedParcels.packedTogether(parcel, sameInvoiceRows);
 * Set<Long> skipped = CombinedParcels.nonCarrierIds(parcels);
 * List<List<ShipmentParcel>> boxes = CombinedParcels.boxes(parcels);
 * }</pre>
 *
 * <p>❌ Do not regroup parcels by invoice elsewhere.
 */
public final class CombinedParcels {

    private static final Comparator<ShipmentParcel> BY_ID = Comparator.comparing(ShipmentParcel::getId);

    private CombinedParcels() {
    }

    /**
     * The row that carries the box and delivery cost (D9 · R9): the smallest id among rows whose bundle is not flagged
     * market-direct, or the smallest id of all rows when every bundle is flagged.
     *
     * @param parcels the rows closed together — not empty
     * @return the cost carrier row
     * @throws IllegalArgumentException when {@code parcels} is empty
     */
    public static ShipmentParcel costCarrier(Collection<ShipmentParcel> parcels) {
        if (parcels == null || parcels.isEmpty()) {
            throw new IllegalArgumentException("parcels must not be empty");
        }
        return parcels.stream()
                .filter(parcel -> !parcel.getOrderShipment().isMarketDirectDelivery())
                .min(BY_ID)
                .orElseGet(() -> parcels.stream().min(BY_ID).orElseThrow());
    }

    /**
     * The rows packed together with {@code parcel} (R10): {@code PACKED} rows of {@code sameInvoice} with the same
     * invoice number and the same {@code packedAt}, plus {@code parcel} itself, by id. A parcel that is not
     * {@code PACKED} or lacks invoice number or {@code packedAt} stands alone.
     *
     * @param parcel      the base row
     * @param sameInvoice the rows read by the base row's invoice number
     * @return rows in id order, never empty
     */
    public static List<ShipmentParcel> packedTogether(ShipmentParcel parcel, Collection<ShipmentParcel> sameInvoice) {
        if (parcel.getStatus() != ParcelStatus.PACKED || parcel.getInvoiceNumber() == null
                || parcel.getPackedAt() == null) {
            return List.of(parcel);
        }
        List<ShipmentParcel> together = new ArrayList<>();
        together.add(parcel);
        for (ShipmentParcel other : sameInvoice) {
            if (Objects.equals(other.getId(), parcel.getId())) {
                continue;
            }
            if (other.getStatus() == ParcelStatus.PACKED
                    && parcel.getInvoiceNumber().equals(other.getInvoiceNumber())
                    && parcel.getPackedAt().equals(other.getPackedAt())) {
                together.add(other);
            }
        }
        together.sort(BY_ID);
        return together;
    }

    /**
     * Ids of rows that must not count the box and delivery cost again (R11): {@code PACKED} rows grouped by (invoice
     * number, {@code packedAt}) — rows with either value {@code null} are never grouped — and, in every group of two
     * or more, every row but its {@link #costCarrier}.
     *
     * @param parcels rows to look at
     * @return ids of the non-carrier rows, empty when nothing was packed together
     */
    public static Set<Long> nonCarrierIds(Collection<ShipmentParcel> parcels) {
        Map<BoxKey, List<ShipmentParcel>> groups = new LinkedHashMap<>();
        for (ShipmentParcel parcel : parcels) {
            if (parcel.getStatus() != ParcelStatus.PACKED || parcel.getInvoiceNumber() == null
                    || parcel.getPackedAt() == null) {
                continue;
            }
            groups.computeIfAbsent(new BoxKey(parcel.getInvoiceNumber(), parcel.getPackedAt()),
                    key -> new ArrayList<>()).add(parcel);
        }
        Set<Long> ids = new HashSet<>();
        for (List<ShipmentParcel> group : groups.values()) {
            if (group.size() < 2) {
                continue;
            }
            Long carrierId = costCarrier(group).getId();
            group.stream()
                    .map(ShipmentParcel::getId)
                    .filter(id -> !id.equals(carrierId))
                    .forEach(ids::add);
        }
        return ids;
    }

    /**
     * The physical boxes among {@code parcels} (FEATURE_2612_10 R6): {@code PACKED} rows grouped by (invoice number,
     * {@code packedAt}) — a {@code PACKED} row with either value {@code null} is a box of its own. Rows of a box are in
     * id order; boxes are ordered by their smallest id.
     *
     * @param parcels rows to look at
     * @return the boxes, empty when no row is {@code PACKED}
     */
    public static List<List<ShipmentParcel>> boxes(Collection<ShipmentParcel> parcels) {
        Map<BoxKey, List<ShipmentParcel>> groups = new LinkedHashMap<>();
        List<List<ShipmentParcel>> boxes = new ArrayList<>();
        for (ShipmentParcel parcel : parcels) {
            if (parcel.getStatus() != ParcelStatus.PACKED) {
                continue;
            }
            if (parcel.getInvoiceNumber() == null || parcel.getPackedAt() == null) {
                List<ShipmentParcel> alone = new ArrayList<>();
                alone.add(parcel);
                boxes.add(alone);
                continue;
            }
            groups.computeIfAbsent(new BoxKey(parcel.getInvoiceNumber(), parcel.getPackedAt()), key -> {
                List<ShipmentParcel> box = new ArrayList<>();
                boxes.add(box);
                return box;
            }).add(parcel);
        }
        boxes.forEach(box -> box.sort(BY_ID));
        boxes.sort(Comparator.comparing(box -> box.get(0).getId()));
        return boxes;
    }

    private record BoxKey(String invoiceNumber, LocalDateTime packedAt) {
    }
}
