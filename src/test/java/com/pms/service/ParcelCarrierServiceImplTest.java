package com.pms.service;

import com.pms.domain.Order;
import com.pms.domain.OrderShipment;
import com.pms.domain.ParcelStatus;
import com.pms.domain.Platform;
import com.pms.domain.ShipmentParcel;
import com.pms.dto.request.ParcelCarrierRequest;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.ShipmentParcelRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** ParcelCarrierServiceImpl — hand-picked carrier, all or none (FEATURE_2612_01 R1 · R2 · R3). */
@ExtendWith(MockitoExtension.class)
class ParcelCarrierServiceImplTest {

    @Mock private ShipmentParcelRepository shipmentParcelRepository;
    @Mock private ShipmentParcelRecorder shipmentParcelRecorder;
    @Mock private CarrierCodeService carrierCodeService;
    @InjectMocks private ParcelCarrierServiceImpl service;

    private final OrderShipment shipment = OrderShipment.builder()
            .id(10L)
            .order(Order.builder().platform(Platform.COUPANG).build())
            .build();

    private static final List<CarrierOption> COUPANG_OPTIONS = List.of(
            new CarrierOption("CJGLS", "CJ대한통운", true),
            new CarrierOption("HANJIN", "한진택배", false));

    @Test
    void testAssignWritesRegisteredCodeOnEveryParcel() {
        ShipmentParcel first = parcel(1L, ParcelStatus.PACKED, null, false);
        ShipmentParcel second = parcel(2L, ParcelStatus.PENDING, null, false);
        given(shipmentParcelRepository.findWithOrderById(1L)).willReturn(Optional.of(first));
        given(shipmentParcelRepository.findWithOrderById(2L)).willReturn(Optional.of(second));
        given(carrierCodeService.findOptions(Platform.COUPANG)).willReturn(COUPANG_OPTIONS);

        service.assign(new ParcelCarrierRequest(List.of(1L, 2L, 1L), "CJGLS"));

        verify(shipmentParcelRecorder, times(1)).assignCarrier(first, "CJGLS", "CJ대한통운");
        verify(shipmentParcelRecorder, times(1)).assignCarrier(second, "CJGLS", "CJ대한통운");
        verify(carrierCodeService, times(1)).findOptions(Platform.COUPANG);
    }

    @Test
    void testAssignNullClearsHandPicked() {
        ShipmentParcel third = parcel(3L, ParcelStatus.PACKED, "CJGLS", true);
        given(shipmentParcelRepository.findWithOrderById(3L)).willReturn(Optional.of(third));

        service.assign(new ParcelCarrierRequest(List.of(3L), null));

        verify(shipmentParcelRecorder, times(1)).assignCarrier(third, null, null);
        verify(carrierCodeService, never()).findOptions(any());
    }

    @Test
    void testAssignRejectsCarrierSetByMarket() {
        given(shipmentParcelRepository.findWithOrderById(1L))
                .willReturn(Optional.of(parcel(1L, ParcelStatus.PACKED, null, false)));
        given(shipmentParcelRepository.findWithOrderById(4L))
                .willReturn(Optional.of(parcel(4L, ParcelStatus.PACKED, "HANJIN", false)));
        given(carrierCodeService.findOptions(Platform.COUPANG)).willReturn(COUPANG_OPTIONS);

        assertThatThrownBy(() -> service.assign(new ParcelCarrierRequest(List.of(1L, 4L), "CJGLS")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("택배사가 이미 적힌 송장은 바꿀 수 없습니다");
        verify(shipmentParcelRecorder, never()).assignCarrier(any(), any(), any());
    }

    @Test
    void testAssignRejectsUnusedParcel() {
        given(shipmentParcelRepository.findWithOrderById(5L))
                .willReturn(Optional.of(parcel(5L, ParcelStatus.UNUSED, null, false)));

        assertThatThrownBy(() -> service.assign(new ParcelCarrierRequest(List.of(5L), "CJGLS")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("「사용 안 함」 송장에는 택배사를 고를 수 없습니다");
    }

    @Test
    void testAssignRejectsUnregisteredCode() {
        given(shipmentParcelRepository.findWithOrderById(1L))
                .willReturn(Optional.of(parcel(1L, ParcelStatus.PACKED, null, false)));
        given(carrierCodeService.findOptions(Platform.COUPANG)).willReturn(COUPANG_OPTIONS);

        assertThatThrownBy(() -> service.assign(new ParcelCarrierRequest(List.of(1L), "HANJIN")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("택배사 관리에 이 마켓 코드가 등록되지 않은 택배사입니다: HANJIN");
        verify(shipmentParcelRecorder, never()).assignCarrier(any(), any(), any());
    }

    @Test
    void testAssignUnknownParcelNotFound() {
        given(shipmentParcelRepository.findWithOrderById(99L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.assign(new ParcelCarrierRequest(List.of(99L), "CJGLS")))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    private ShipmentParcel parcel(Long id, ParcelStatus status, String carrierCode, boolean carrierPickedByHand) {
        return ShipmentParcel.builder()
                .id(id)
                .orderShipment(shipment)
                .invoiceNumber("INV-" + id)
                .parcelSeq(1)
                .status(status)
                .carrierCode(carrierCode)
                .carrierPickedByHand(carrierPickedByHand)
                .build();
    }
}
