package com.pms.service;

import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderShipment;
import com.pms.domain.ParcelStatus;
import com.pms.domain.Platform;
import com.pms.domain.ShipmentParcel;
import com.pms.dto.request.MarketDirectInvoiceRequest;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.OrderShipmentRepository;
import com.pms.repository.ShipmentParcelRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** MarketDirectInvoiceServiceImpl — real invoice registration of a 777777777777 bundle (FEATURE_2612_02 D10 · R5). */
@ExtendWith(MockitoExtension.class)
class MarketDirectInvoiceServiceImplTest {

    @Mock private OrderLineRepository orderLineRepository;
    @Mock private ShipmentParcelRepository shipmentParcelRepository;
    @Mock private ShipmentParcelRecorder shipmentParcelRecorder;
    @Mock private CarrierCodeService carrierCodeService;
    @Mock private OrderShipmentRepository orderShipmentRepository;
    @InjectMocks private MarketDirectInvoiceServiceImpl service;

    private final OrderShipment shipment = OrderShipment.builder().id(10L).build();

    private void givenLine(Platform platform) {
        MarketplaceAccount account = MarketplaceAccount.builder().id(1L).platform(platform).build();
        Order order = Order.builder().marketplaceAccount(account).platform(platform).externalOrderId("100").build();
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(List.of(10L)))
                .willReturn(List.of(OrderLine.builder().id(1L).order(order).orderShipment(shipment).build()));
    }

    private ShipmentParcel representative(String invoice) {
        return ShipmentParcel.builder().id(1L).orderShipment(shipment).invoiceNumber(invoice).parcelSeq(1)
                .status(ParcelStatus.PENDING).representative(true).build();
    }

    @Test
    void testRegisterReplacesPlaceholderAndFlags() {
        givenLine(Platform.COUPANG);
        given(shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(10L))
                .willReturn(List.of(representative("777777777777")));
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");

        service.register(new MarketDirectInvoiceRequest(10L, "CJGLS", "5550-0011-1222"));

        InOrder order = inOrder(shipmentParcelRecorder, orderShipmentRepository);
        order.verify(shipmentParcelRecorder).syncMarketInvoices(shipment, List.of("555000111222"), "CJGLS", null);
        order.verify(orderShipmentRepository).markMarketDirectDelivery(List.of(10L));
    }

    @Test
    void testRegisterRejectsBundleWithoutPlaceholder() {
        givenLine(Platform.COUPANG);
        given(shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(10L))
                .willReturn(List.of(representative("555000111222")));

        assertThatThrownBy(() -> service.register(new MarketDirectInvoiceRequest(10L, "CJGLS", "5550-0011-1222")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MarketDirectDelivery.NOT_PLACEHOLDER_MESSAGE);
        verify(shipmentParcelRecorder, never()).syncMarketInvoices(any(), any(), any(), any());
        verify(orderShipmentRepository, never()).markMarketDirectDelivery(any());
    }

    @Test
    void testRegisterRejectsNonCoupang() {
        givenLine(Platform.ELEVENST);

        assertThatThrownBy(() -> service.register(new MarketDirectInvoiceRequest(10L, "CJGLS", "5550-0011-1222")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MarketDirectDelivery.COUPANG_ONLY_MESSAGE);
    }

    @Test
    void testRegisterUnknownBundleNotFound() {
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(List.of(10L))).willReturn(List.of());

        assertThatThrownBy(() -> service.register(new MarketDirectInvoiceRequest(10L, "CJGLS", "5550-0011-1222")))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
