package com.pms.service;

import com.pms.domain.OrderLine;
import com.pms.domain.OrderShipment;
import com.pms.domain.ParcelStatus;
import com.pms.domain.ShipmentParcel;
import com.pms.dto.request.ExtraParcelRequest;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.OrderLineRepository;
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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** ExtraParcelServiceImpl — add with the representative's carrier · delete guards (FEATURE_2611_35 R8 · R9). */
@ExtendWith(MockitoExtension.class)
class ExtraParcelServiceImplTest {

    @Mock private OrderLineRepository orderLineRepository;
    @Mock private ShipmentParcelRepository shipmentParcelRepository;
    @Mock private ShipmentParcelRecorder shipmentParcelRecorder;
    @Mock private ShipmentParcelRemover shipmentParcelRemover;
    @InjectMocks private ExtraParcelServiceImpl service;

    private final OrderShipment shipment = OrderShipment.builder().id(10L).build();

    @Test
    void testAddUsesRepresentativeCarrier() {
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(List.of(10L)))
                .willReturn(List.of(OrderLine.builder().id(1L).orderShipment(shipment).build()));
        given(shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(10L)).willReturn(List.of(
                parcel(1L, "111", ParcelStatus.PENDING, true).toBuilder()
                        .carrierCode("CJGLS").carrierName("CJ대한통운").carrierPickedByHand(true).build()));

        service.add(new ExtraParcelRequest(10L, List.of("222", "333")));

        verify(shipmentParcelRecorder, times(1))
                .recordExtras(shipment, List.of("222", "333"), "CJGLS", "CJ대한통운", true);
    }

    @Test
    void testAddRejectsBundleWithoutRepresentative() {
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(List.of(10L)))
                .willReturn(List.of(OrderLine.builder().id(1L).orderShipment(shipment).build()));
        given(shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(10L))
                .willReturn(List.of(parcel(1L, "111", ParcelStatus.PENDING, false)));

        assertThatThrownBy(() -> service.add(new ExtraParcelRequest(10L, List.of("222", "333"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("대표 송장이 없는 배송 묶음입니다. 발송처리를 먼저 하세요");
        verify(shipmentParcelRecorder, never()).recordExtras(any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void testAddUnknownShipmentNotFound() {
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(List.of(99L))).willReturn(List.of());

        assertThatThrownBy(() -> service.add(new ExtraParcelRequest(99L, List.of("222"))))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void testDeleteRemovesPendingExtra() {
        ShipmentParcel parcel = parcel(5L, "222", ParcelStatus.PENDING, false);
        given(shipmentParcelRepository.findWithOrderById(5L)).willReturn(Optional.of(parcel));

        service.delete(5L);

        verify(shipmentParcelRemover, times(1)).remove(parcel);
    }

    @Test
    void testDeleteRejectsRepresentative() {
        given(shipmentParcelRepository.findWithOrderById(5L))
                .willReturn(Optional.of(parcel(5L, "222", ParcelStatus.PENDING, true)));

        assertThatThrownBy(() -> service.delete(5L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("대표 송장은 지울 수 없습니다. 「송장 수정」으로 바꾸세요");
        verify(shipmentParcelRemover, never()).remove(any());
    }

    @Test
    void testDeleteRejectsPacked() {
        given(shipmentParcelRepository.findWithOrderById(5L))
                .willReturn(Optional.of(parcel(5L, "222", ParcelStatus.PACKED, false)));

        assertThatThrownBy(() -> service.delete(5L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("포장 완료한 송장은 지울 수 없습니다");
        verify(shipmentParcelRemover, never()).remove(any());
    }

    private ShipmentParcel parcel(Long id, String invoice, ParcelStatus status, boolean representative) {
        return ShipmentParcel.builder()
                .id(id)
                .orderShipment(shipment)
                .invoiceNumber(invoice)
                .parcelSeq(1)
                .status(status)
                .representative(representative)
                .build();
    }
}
