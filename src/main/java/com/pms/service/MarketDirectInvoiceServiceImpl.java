package com.pms.service;

import com.pms.domain.OrderLine;
import com.pms.domain.Platform;
import com.pms.dto.request.MarketDirectInvoiceRequest;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.OrderShipmentRepository;
import com.pms.repository.ShipmentParcelRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Real invoice registration of a market-direct Coupang bundle (FEATURE_2612_02 D10 · R5).
 *
 * <p>The typed real invoice becomes the representative through {@link ShipmentParcelRecorder#syncMarketInvoices} (the
 * old 777777777777 representative is deleted before packing, unflagged after — FEATURE_2611_35 D26), then the bundle is
 * flagged through {@code OrderShipmentRepository.markMarketDirectDelivery} (the only write path). Coupang is not called.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class MarketDirectInvoiceServiceImpl implements MarketDirectInvoiceService {

    private final OrderLineRepository orderLineRepository;
    private final ShipmentParcelRepository shipmentParcelRepository;
    private final ShipmentParcelRecorder shipmentParcelRecorder;
    private final CarrierCodeService carrierCodeService;
    private final OrderShipmentRepository orderShipmentRepository;

    @Override
    @Transactional
    public void register(MarketDirectInvoiceRequest request) {
        Long id = request.orderShipmentId();
        // A query with the tenant filter, not findById
        List<OrderLine> lines = orderLineRepository.findWithAccountByOrderShipment_IdIn(List.of(id));
        if (lines.isEmpty()) {
            throw new ResourceNotFoundException("OrderShipment", id);
        }
        OrderLine first = lines.get(0);
        if (first.getOrder().getMarketplaceAccount().getPlatform() != Platform.COUPANG) {
            throw new IllegalArgumentException(MarketDirectDelivery.COUPANG_ONLY_MESSAGE);
        }
        boolean hasPlaceholder = shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(id).stream()
                .anyMatch(MarketDirectDelivery::isPlaceholder);
        if (!hasPlaceholder) {
            throw new IllegalArgumentException(MarketDirectDelivery.NOT_PLACEHOLDER_MESSAGE);
        }
        String invoice = InvoiceNumbers.normalizeRequired(request.invoiceNumber());
        String code = carrierCodeService.validateDeliveryCompanyCode(request.deliveryCompanyCode(), Platform.COUPANG);
        MarketDirectDelivery.requireRealInvoice(invoice, code);
        shipmentParcelRecorder.syncMarketInvoices(first.getOrderShipment(), List.of(invoice), code, null);
        orderShipmentRepository.markMarketDirectDelivery(List.of(id));
    }
}
