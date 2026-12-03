package com.pms.service;

import com.pms.domain.OrderLine;
import com.pms.domain.OrderShipment;
import com.pms.domain.ParcelStatus;
import com.pms.domain.ShipmentParcel;
import com.pms.dto.request.ExtraParcelRequest;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.ShipmentParcelRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Extra box labels after shipping (FEATURE_2611_35 D14 · D19 · D22).
 *
 * <p>Adding goes through {@link ShipmentParcelRecorder#recordExtras} (the one door that creates parcels) and deleting
 * through {@link ShipmentParcelRemover} (the one door that deletes them). Nothing here calls a marketplace.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ExtraParcelServiceImpl implements ExtraParcelService {

    static final String NO_REPRESENTATIVE_MESSAGE = "대표 송장이 없는 배송 묶음입니다. 발송처리를 먼저 하세요";
    static final String REPRESENTATIVE_MESSAGE = "대표 송장은 지울 수 없습니다. 「송장 수정」으로 바꾸세요";
    static final String PACKED_MESSAGE = "포장 완료한 송장은 지울 수 없습니다";

    private final OrderLineRepository orderLineRepository;
    private final ShipmentParcelRepository shipmentParcelRepository;
    private final ShipmentParcelRecorder shipmentParcelRecorder;
    private final ShipmentParcelRemover shipmentParcelRemover;

    @Override
    @Transactional
    public void add(ExtraParcelRequest request) {
        Long id = request.orderShipmentId();
        // A query with the tenant filter, not findById
        List<OrderLine> lines = orderLineRepository.findWithAccountByOrderShipment_IdIn(List.of(id));
        if (lines.isEmpty()) {
            throw new ResourceNotFoundException("OrderShipment", id);
        }
        OrderShipment shipment = lines.get(0).getOrderShipment();
        ShipmentParcel representative = shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(id).stream()
                .filter(ShipmentParcel::isRepresentative)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(NO_REPRESENTATIVE_MESSAGE));
        shipmentParcelRecorder.recordExtras(shipment, request.invoiceNumbers(),
                representative.getCarrierCode(), representative.getCarrierName(),
                representative.isCarrierPickedByHand());
    }

    @Override
    @Transactional
    public void delete(Long parcelId) {
        ShipmentParcel parcel = shipmentParcelRepository.findWithOrderById(parcelId)
                .orElseThrow(() -> new ResourceNotFoundException("ShipmentParcel", parcelId));
        if (parcel.isRepresentative()) {
            throw new IllegalArgumentException(REPRESENTATIVE_MESSAGE);
        }
        if (parcel.getStatus() == ParcelStatus.PACKED) {
            throw new IllegalArgumentException(PACKED_MESSAGE);
        }
        shipmentParcelRemover.remove(parcel);
    }
}
