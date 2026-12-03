package com.pms.service;

import com.pms.domain.OrderShipment;
import com.pms.domain.ParcelStatus;
import com.pms.domain.ShipmentParcel;
import com.pms.repository.ShipmentParcelRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * ShipmentParcelRecorder — representative flag, extras, market sync and retire (FEATURE_2611_35 §3-4 · R3 · R18 ·
 * R22).
 */
@ExtendWith(MockitoExtension.class)
class ShipmentParcelRecorderTest {

    @Mock private ShipmentParcelRepository shipmentParcelRepository;
    @Mock private ShipmentParcelRemover shipmentParcelRemover;
    @InjectMocks private ShipmentParcelRecorder recorder;

    private final OrderShipment shipment = OrderShipment.builder().id(10L).build();

    @BeforeEach
    void setUp() {
        lenient().when(shipmentParcelRepository.save(any(ShipmentParcel.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void testRecordRepresentativeCreatesFlaggedRow() {
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "123456789012"))
                .willReturn(Optional.empty());

        recorder.recordRepresentative(shipment, "1234-5678-9012", "CJGLS", null);

        ShipmentParcel saved = savedOnce();
        assertThat(saved.getInvoiceNumber()).isEqualTo("123456789012");
        assertThat(saved.isRepresentative()).isTrue();
        assertThat(saved.getStatus()).isEqualTo(ParcelStatus.PENDING);
        assertThat(saved.getParcelSeq()).isEqualTo(1);
    }

    @Test
    void testRecordRepresentativeFlagsExistingRow() {
        ShipmentParcel existing = parcel(1L, "111", 1, ParcelStatus.PACKED, false, false).toBuilder()
                .carrierCode("HANJIN").build();
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "111"))
                .willReturn(Optional.of(existing));

        recorder.recordRepresentative(shipment, "111", "CJGLS", null);

        ShipmentParcel saved = savedOnce();
        assertThat(saved.isRepresentative()).isTrue();
        assertThat(saved.getStatus()).isEqualTo(ParcelStatus.PACKED);
        assertThat(saved.getCarrierCode()).isEqualTo("HANJIN");
    }

    @Test
    void testRecordRepresentativeLeavesFlaggedRowAlone() {
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "111"))
                .willReturn(Optional.of(parcel(1L, "111", 1, ParcelStatus.PENDING, true, false)));

        recorder.recordRepresentative(shipment, "111", "CJGLS", null);

        verify(shipmentParcelRepository, never()).save(any());
    }

    @Test
    void testRecordExtrasSkipsExistingAndBlank() {
        ShipmentParcel row555 = parcel(3L, "555", 3, ParcelStatus.PENDING, false, false);
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "222"))
                .willReturn(Optional.of(parcel(2L, "222", 2, ParcelStatus.PENDING, false, false)));
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "333"))
                .willReturn(Optional.empty());
        given(shipmentParcelRepository.findTopByOrderShipment_IdOrderByParcelSeqDesc(10L))
                .willReturn(Optional.of(row555));

        recorder.recordExtras(shipment, List.of("222", " ", "333"), "CJGLS", null);

        ShipmentParcel saved = savedOnce();
        assertThat(saved.getInvoiceNumber()).isEqualTo("333");
        assertThat(saved.isRepresentative()).isFalse();
        assertThat(saved.getParcelSeq()).isEqualTo(4);
    }

    @Test
    void testSyncRemovesOldPendingRepresentative() {
        ShipmentParcel old = parcel(1L, "111", 1, ParcelStatus.PENDING, true, false);
        ShipmentParcel extra = parcel(2L, "333", 2, ParcelStatus.PENDING, false, false);
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "222"))
                .willReturn(Optional.empty());
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "111"))
                .willReturn(Optional.of(old));
        given(shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(10L)).willReturn(List.of(old, extra));

        recorder.syncMarketInvoices(shipment, List.of("222"), "CJGLS", "CJ대한통운");

        ShipmentParcel saved = savedOnce();
        assertThat(saved.getInvoiceNumber()).isEqualTo("222");
        assertThat(saved.isRepresentative()).isTrue();
        verify(shipmentParcelRemover, times(1)).remove(old);
        verify(shipmentParcelRemover, never()).remove(extra);
    }

    @Test
    void testSyncKeepsOldPackedRepresentativeUnflagged() {
        ShipmentParcel old = parcel(1L, "111", 1, ParcelStatus.PACKED, true, false);
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "222"))
                .willReturn(Optional.empty());
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "111"))
                .willReturn(Optional.of(old));
        given(shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(10L)).willReturn(List.of(old));

        recorder.syncMarketInvoices(shipment, List.of("222"), "CJGLS", "CJ대한통운");

        ArgumentCaptor<ShipmentParcel> saved = ArgumentCaptor.forClass(ShipmentParcel.class);
        verify(shipmentParcelRepository, times(2)).save(saved.capture());
        List<ShipmentParcel> oldSaves = saved.getAllValues().stream()
                .filter(p -> "111".equals(p.getInvoiceNumber())).toList();
        assertThat(oldSaves).hasSize(1);
        assertThat(oldSaves.get(0).isRepresentative()).isFalse();
        verify(shipmentParcelRemover, never()).remove(any());
    }

    @Test
    void testSyncWithBlankInvoiceChangesNothing() {
        recorder.syncMarketInvoices(shipment, List.of(" "), null, null);

        verify(shipmentParcelRepository, never()).save(any());
        verify(shipmentParcelRemover, never()).remove(any());
    }

    @Test
    void testSyncKeepsSplitShipmentRows() {
        ShipmentParcel a1 = parcel(1L, "A1", 1, ParcelStatus.PENDING, true, true);
        ShipmentParcel b2 = parcel(2L, "B2", 2, ParcelStatus.PENDING, true, true);
        ShipmentParcel old = parcel(3L, "OLD", 3, ParcelStatus.PENDING, true, false);
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "A1")).willReturn(Optional.of(a1));
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "OLD")).willReturn(Optional.of(old));
        given(shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(10L)).willReturn(List.of(a1, b2, old));

        recorder.syncMarketInvoices(shipment, List.of("A1"), "00034", null);

        verify(shipmentParcelRemover, times(1)).remove(old);
        verify(shipmentParcelRemover, never()).remove(b2);
        verify(shipmentParcelRepository, never()).save(any());
    }

    @Test
    void testRecordSplitRepresentativeFlagsBoth() {
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "S1")).willReturn(Optional.empty());

        recorder.recordSplitRepresentative(shipment, "S1", "00034");

        ShipmentParcel saved = savedOnce();
        assertThat(saved.isRepresentative()).isTrue();
        assertThat(saved.isSplitShipment()).isTrue();
        assertThat(saved.getParcelSeq()).isEqualTo(1);
    }

    @Test
    void testRetireRepresentativeFollowsD26() {
        ShipmentParcel pending = parcel(1L, "111", 1, ParcelStatus.PENDING, true, false);
        ShipmentParcel packed = parcel(2L, "222", 2, ParcelStatus.PACKED, true, false);
        ShipmentParcel extra = parcel(3L, "333", 3, ParcelStatus.PENDING, false, false);
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "111")).willReturn(Optional.of(pending));
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "222")).willReturn(Optional.of(packed));
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "333")).willReturn(Optional.of(extra));

        recorder.retireRepresentative(shipment, "111");
        recorder.retireRepresentative(shipment, "222");
        recorder.retireRepresentative(shipment, "333");

        verify(shipmentParcelRemover, times(1)).remove(pending);
        ShipmentParcel saved = savedOnce();
        assertThat(saved.getInvoiceNumber()).isEqualTo("222");
        assertThat(saved.isRepresentative()).isFalse();
        verify(shipmentParcelRemover, never()).remove(packed);
        verify(shipmentParcelRemover, never()).remove(extra);
    }

    @Test
    void testAssignCarrierWritesCodeNameAndFlag() {
        ShipmentParcel row = parcel(7L, "777", 1, ParcelStatus.PACKED, false, false);

        recorder.assignCarrier(row, "CJGLS", "CJ대한통운");

        ShipmentParcel saved = savedOnce();
        assertThat(saved.getCarrierCode()).isEqualTo("CJGLS");
        assertThat(saved.getCarrierName()).isEqualTo("CJ대한통운");
        assertThat(saved.isCarrierPickedByHand()).isTrue();
        assertThat(saved.getStatus()).isEqualTo(ParcelStatus.PACKED);
    }

    @Test
    void testAssignNullCarrierClearsCodeNameAndFlag() {
        ShipmentParcel row = parcel(7L, "777", 1, ParcelStatus.PACKED, false, false).toBuilder()
                .carrierCode("CJGLS").carrierName("CJ대한통운").carrierPickedByHand(true).build();

        recorder.assignCarrier(row, "  ", "무시");

        ShipmentParcel saved = savedOnce();
        assertThat(saved.getCarrierCode()).isNull();
        assertThat(saved.getCarrierName()).isNull();
        assertThat(saved.isCarrierPickedByHand()).isFalse();
    }

    @Test
    void testRecordExtrasCopiesHandPickedFlag() {
        given(shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(10L, "333"))
                .willReturn(Optional.empty());
        given(shipmentParcelRepository.findTopByOrderShipment_IdOrderByParcelSeqDesc(10L))
                .willReturn(Optional.empty());

        recorder.recordExtras(shipment, List.of("333"), "CJGLS", "CJ대한통운", true);

        ShipmentParcel saved = savedOnce();
        assertThat(saved.getInvoiceNumber()).isEqualTo("333");
        assertThat(saved.isCarrierPickedByHand()).isTrue();
        assertThat(saved.isRepresentative()).isFalse();
    }

    private ShipmentParcel savedOnce() {
        ArgumentCaptor<ShipmentParcel> saved = ArgumentCaptor.forClass(ShipmentParcel.class);
        verify(shipmentParcelRepository, times(1)).save(saved.capture());
        return saved.getValue();
    }

    private ShipmentParcel parcel(Long id, String invoice, int seq, ParcelStatus status, boolean representative,
                                  boolean split) {
        return ShipmentParcel.builder()
                .id(id)
                .orderShipment(shipment)
                .invoiceNumber(invoice)
                .parcelSeq(seq)
                .status(status)
                .representative(representative)
                .splitShipment(split)
                .build();
    }
}
