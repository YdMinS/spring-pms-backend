package com.pms.service;

import com.pms.domain.ParcelStatus;
import com.pms.domain.Platform;
import com.pms.domain.ShipmentParcel;
import com.pms.dto.request.ParcelCarrierRequest;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.ShipmentParcelRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Carrier picked by hand on parcels (FEATURE_2612_01 D10 · D17 · R1 · R2 · R3).
 *
 * <p>Every parcel is checked first and only then written — all or none. Writing goes through
 * {@link ShipmentParcelRecorder#assignCarrier} (the one door that changes a parcel's carrier). Nothing here calls a
 * marketplace or a carrier.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ParcelCarrierServiceImpl implements ParcelCarrierService {

    static final String UNUSED_MESSAGE = "「사용 안 함」 송장에는 택배사를 고를 수 없습니다";
    static final String NOT_PICKABLE_MESSAGE = "택배사가 이미 적힌 송장은 바꿀 수 없습니다";
    static final String UNREGISTERED_MESSAGE = "택배사 관리에 이 마켓 코드가 등록되지 않은 택배사입니다: ";

    private final ShipmentParcelRepository shipmentParcelRepository;
    private final ShipmentParcelRecorder shipmentParcelRecorder;
    private final CarrierCodeService carrierCodeService;

    @Override
    @Transactional
    public void assign(ParcelCarrierRequest request) {
        String code = request.carrierCode() == null ? null : request.carrierCode().trim();
        if (code != null && code.isEmpty()) {
            code = null;
        }

        // Check every parcel before writing any (R1)
        Map<Platform, List<CarrierOption>> optionsByPlatform = new EnumMap<>(Platform.class);
        List<ShipmentParcel> parcels = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(request.parcelIds())) {
            ShipmentParcel parcel = shipmentParcelRepository.findWithOrderById(id)
                    .orElseThrow(() -> new ResourceNotFoundException("ShipmentParcel", id));
            if (parcel.getStatus() == ParcelStatus.UNUSED) {
                throw new IllegalArgumentException(UNUSED_MESSAGE);
            }
            if (!parcel.isCarrierPickable()) {
                throw new IllegalArgumentException(NOT_PICKABLE_MESSAGE);
            }
            String name = null;
            if (code != null) {
                String wanted = code;
                Platform platform = parcel.getOrderShipment().getOrder().getPlatform();
                List<CarrierOption> options = optionsByPlatform.computeIfAbsent(platform, carrierCodeService::findOptions);
                name = options.stream()
                        .filter(option -> option.registered() && option.deliveryCompanyCode().equals(wanted))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(UNREGISTERED_MESSAGE + wanted))
                        .carrierName();
            }
            parcels.add(parcel);
            names.add(name);
        }

        for (int i = 0; i < parcels.size(); i++) {
            shipmentParcelRecorder.assignCarrier(parcels.get(i), code, names.get(i));
        }
    }
}
