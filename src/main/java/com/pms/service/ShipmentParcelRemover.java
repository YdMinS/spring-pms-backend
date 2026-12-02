package com.pms.service;

import com.pms.domain.ShipmentParcel;
import com.pms.repository.ShipmentParcelItemRepository;
import com.pms.repository.ShipmentParcelRepository;
import com.pms.repository.ShipmentParcelStatusLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one door that deletes a parcel row with its items and status logs (FEATURE_2611_35 D19 · D26).
 *
 * <p>Order: items → status logs → the parcel itself (both children reference the parcel).
 *
 * <p>⚠️ Callers decide whether a parcel may go (D22 · D26) — this class only deletes.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShipmentParcelRemover {

    private final ShipmentParcelRepository shipmentParcelRepository;
    private final ShipmentParcelItemRepository shipmentParcelItemRepository;
    private final ShipmentParcelStatusLogRepository shipmentParcelStatusLogRepository;

    /** Deletes the parcel, its items and its status logs. */
    @Transactional
    public void remove(ShipmentParcel parcel) {
        shipmentParcelItemRepository.deleteByShipmentParcel_Id(parcel.getId());
        shipmentParcelStatusLogRepository.deleteByShipmentParcel_Id(parcel.getId());
        shipmentParcelRepository.delete(parcel);
        log.info("[parcel] removed: parcel={} invoice={}", parcel.getId(), parcel.getInvoiceNumber());
    }
}
