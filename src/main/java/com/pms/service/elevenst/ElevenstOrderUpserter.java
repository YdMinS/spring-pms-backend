package com.pms.service.elevenst;

import com.pms.domain.ElevenstOrderLine;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderShipment;
import com.pms.domain.OrderStatus;
import com.pms.domain.Platform;
import com.pms.domain.ProductListingOption;
import com.pms.repository.ElevenstOrderLineRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.OrderRepository;
import com.pms.repository.OrderShipmentRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.service.CarrierCodeService;
import com.pms.service.ShipmentParcelRecorder;
import com.pms.service.coupang.OrderUpserter.UpsertCount;
import com.pms.service.masterstock.MasterUnitStockAdjuster;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Loads 11st order list rows into the order core (orders · order_shipment · order_line) + {@code elevenst_order_line}
 * (FEATURE_2610_17 / D5 · D6 · D17 · D31 · D33 · D43). The 11st counterpart of {@code OrderUpserter}.
 *
 * <p>One row = one order line, key (account, {@code ordNo}, {@code ordPrdSeq}). Delivery bundle =
 * {@code dlvNo} (several orders may share it — the bundle row is per order, UNIQUE (order, external_shipment_id)).
 *
 * <ul>
 *   <li>D6 — status = the list the row came from; status only moves forward (PAID → PREPARING → SHIPPED →
 *       DELIVERED), a later list never moves a line back. The shipping / delivered lists only update existing
 *       lines.</li>
 *   <li>D31 — amounts and shipping fees are written on the first insert only.</li>
 *   <li>D17 — the listing option comes from {@code sellerStockCd}; filled only while empty. Without
 *       {@code sellerStockCd} and option name, the single active option of that 11st product (FEATURE_2611_14).
 *       Before both, 11st's own option number {@code prdStckNo} of an imported product (FEATURE_2611_12 / D25).</li>
 *   <li>D7 · D43 — only orderer / receiver names are kept; {@code raw} = {@link #RAW_FIELDS} only.</li>
 *   <li>hold / cancel quantities are not written here — {@link ElevenstCancelRequestUpserter} re-sums them (D40).</li>
 *   <li>FEATURE_2611_35 D28 · D29 — {@link #syncInvoices} turns the {@code invcNo} of the shipping / delivered lists
 *       into the bundle's representative invoices.</li>
 * </ul>
 *
 * <p>⚠️ {@link #upsertRows} is the commit unit; callers call it without a transaction (same rule as
 * {@code OrderUpserter}). The account may be detached — only its id is read.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ElevenstOrderUpserter {

    /** D43: the only order-row fields kept in {@code raw}, in this order. */
    static final List<String> RAW_FIELDS = List.of(
            "ordNo", "ordPrdSeq", "dlvNo", "bndlDlvSeq", "bndlDlvYN", "prdNo", "prdNm", "prdStckNo",
            "slctPrdOptNm", "sellerPrdCd", "sellerStockCd", "ordQty", "selPrc", "ordAmt", "ordOptWonStl",
            "lstSellerDscPrc", "lstTmallDscPrc", "sellerDscPrc", "tmallDscPrc", "ordPayAmt", "stlPlnAmt", "dlvCst",
            "dlvCstType", "bmDlvCst", "bmDlvCstType", "ordDt", "ordStlEndDt", "plcodrCnfDt", "addPrdYn", "addPrdNo",
            "dlvSndDue", "delaySendDt", "gblDlvYn", "visitDlvYn", "sendGiftYn");

    private static final int NAME_MAX_LENGTH = 100;
    private static final int ITEM_NAME_MAX_LENGTH = 500;
    /** D6 forward-only order. */
    private static final List<OrderStatus> FORWARD = List.of(
            OrderStatus.PAID, OrderStatus.PREPARING, OrderStatus.SHIPPED, OrderStatus.DELIVERING,
            OrderStatus.DELIVERED);

    private final OrderRepository orderRepository;
    private final OrderShipmentRepository orderShipmentRepository;
    private final OrderLineRepository orderLineRepository;
    private final ElevenstOrderLineRepository elevenstOrderLineRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    private final ShipmentParcelRecorder shipmentParcelRecorder;
    private final CarrierCodeService carrierCodeService;
    private final MasterUnitStockAdjuster masterUnitStockAdjuster;

    /** Rows of one list call. Returns (new lines, updated lines). */
    @Transactional
    public UpsertCount upsertRows(MarketplaceAccount account, ElevenstOrderList list, List<Map<String, String>> rows) {
        UpsertCount total = UpsertCount.empty();
        for (Map<String, String> row : rows) {
            total = total.plus(upsertRow(account, list, row));
        }
        return total;
    }

    /**
     * Makes the {@code invcNo} of one sync round's shipping / delivered rows the delivery bundles' representative
     * invoices (FEATURE_2611_35 D28 · D29 · R10 · R11 · R20).
     *
     * <p>Rows are grouped by delivery bundle. A bundle whose order lines all came in this round gets
     * {@link ShipmentParcelRecorder#syncMarketInvoices} (old representatives retired there, 「나눠 보냄」 rows kept);
     * a bundle with only some lines only adds each number via {@link ShipmentParcelRecorder#recordRepresentative}.
     *
     * <p>⚠️ One mirror lookup per row is accepted (B14 exception): only the shipped / delivered lines of a 14-day window
     * pass here, and {@code updateLine} already does the same lookup per row.
     */
    @Transactional
    public void syncInvoices(MarketplaceAccount account, List<Map<String, String>> rows) {
        Map<Long, OrderShipment> bundles = new LinkedHashMap<>();
        Map<Long, LinkedHashSet<String>> invoices = new LinkedHashMap<>();
        Map<Long, Set<Long>> receivedLines = new LinkedHashMap<>();
        for (Map<String, String> row : rows) {
            String ordNo = text(row, "ordNo");
            String ordPrdSeq = text(row, "ordPrdSeq");
            String invcNo = text(row, "invcNo");
            if (ordNo == null || ordPrdSeq == null || invcNo == null) {
                continue;
            }
            Optional<ElevenstOrderLine> mirror = elevenstOrderLineRepository
                    .findByMarketplaceAccount_IdAndOrdNoAndOrdPrdSeq(account.getId(), ordNo, ordPrdSeq);
            if (mirror.isEmpty()) {
                continue;
            }
            OrderLine line = mirror.get().getOrderLine();
            OrderShipment shipment = line.getOrderShipment();
            if (shipment == null) {
                continue;
            }
            Long bundleId = shipment.getId();
            bundles.putIfAbsent(bundleId, shipment);
            invoices.computeIfAbsent(bundleId, k -> new LinkedHashSet<>()).add(invcNo);
            receivedLines.computeIfAbsent(bundleId, k -> new LinkedHashSet<>()).add(line.getId());
        }
        if (bundles.isEmpty()) {
            return;
        }
        Map<Long, Set<Long>> bundleLines = orderLineRepository.findWithAccountByOrderShipment_IdIn(bundles.keySet())
                .stream()
                .collect(Collectors.groupingBy(l -> l.getOrderShipment().getId(),
                        Collectors.mapping(OrderLine::getId, Collectors.toSet())));
        String carrierCode = null;
        try {
            carrierCode = carrierCodeService.resolveDeliveryCompanyCode(Platform.ELEVENST);
        } catch (Exception e) {
            log.info("[11st-order] invoice carrier code unresolved (numbers only): reason={}", e.getMessage());
        }
        for (Map.Entry<Long, OrderShipment> bundle : bundles.entrySet()) {
            Long bundleId = bundle.getKey();
            boolean allLines = receivedLines.get(bundleId).containsAll(bundleLines.getOrDefault(bundleId, Set.of()));
            if (allLines) {
                shipmentParcelRecorder.syncMarketInvoices(bundle.getValue(), invoices.get(bundleId), carrierCode, null);
            } else {
                for (String invoice : invoices.get(bundleId)) {
                    shipmentParcelRecorder.recordRepresentative(bundle.getValue(), invoice, carrierCode, null);
                }
            }
        }
    }

    private UpsertCount upsertRow(MarketplaceAccount account, ElevenstOrderList list, Map<String, String> row) {
        String ordNo = text(row, "ordNo");
        String ordPrdSeq = text(row, "ordPrdSeq");
        if (ordNo == null || ordPrdSeq == null) {
            log.warn("[11st-order] row without ordNo/ordPrdSeq skipped: list={}", list);
            return UpsertCount.empty();
        }
        Optional<ElevenstOrderLine> existing = elevenstOrderLineRepository
                .findByMarketplaceAccount_IdAndOrdNoAndOrdPrdSeq(account.getId(), ordNo, ordPrdSeq);
        if (existing.isPresent()) {
            updateLine(account, list, row, existing.get());
            return new UpsertCount(0, 1);
        }
        if (!list.createsLines()) {
            // D6: the shipping / delivered lists carry no quantity or amount — they never create a line.
            return UpsertCount.empty();
        }
        Order order = upsertOrder(account, ordNo, row);
        OrderShipment shipment = upsertShipment(order, row);
        OrderLine line = orderLineRepository.save(OrderLine.builder()
                .order(order)
                .orderShipment(shipment)
                .status(list.status())
                .itemName(itemName(row))
                .orderQty(intValue(row, "ordQty"))
                .cancelQty(0)
                .holdQty(0)
                .unitPrice(money(row, "selPrc"))
                .lineAmount(money(row, "ordAmt"))
                .discountAmount(sum(money(row, "lstSellerDscPrc"), money(row, "lstTmallDscPrc")))
                .platformDiscountAmount(money(row, "lstTmallDscPrc"))
                .productListingOption(resolveOption(account, row))
                .build());
        elevenstOrderLineRepository.save(ElevenstOrderLine.builder()
                .orderLine(line)
                .marketplaceAccount(account)
                .ordNo(ordNo)
                .ordPrdSeq(ordPrdSeq)
                .prdNo(text(row, "prdNo"))
                .prdStckNo(text(row, "prdStckNo"))
                .sellerStockCd(text(row, "sellerStockCd"))
                .platformStatus(list.code())
                .raw(raw(row))
                .build());
        masterUnitStockAdjuster.onLineCreated(line);
        return new UpsertCount(1, 0);
    }

    /** Existing line: status forward only (D6); quantity · name · option (if empty) only from lists that carry them. */
    private void updateLine(MarketplaceAccount account, ElevenstOrderList list, Map<String, String> row,
                            ElevenstOrderLine mirror) {
        OrderLine line = mirror.getOrderLine();
        boolean forward = rank(list.status()) > rank(line.getStatus());
        // D67: the raw code moves forward along the list order too — 201 → 202 keeps the neutral PAID.
        ElevenstOrderList current = ElevenstOrderList.ofCode(mirror.getPlatformStatus());
        boolean codeForward = current == null || list.ordinal() > current.ordinal();
        OrderLine.OrderLineBuilder updated = line.toBuilder();
        if (forward) {
            updated.status(list.status());
        }
        if (list.createsLines()) {
            updated.orderQty(intValue(row, "ordQty"))
                    .itemName(itemName(row))
                    .productListingOption(line.getProductListingOption() != null
                            ? line.getProductListingOption()
                            : resolveOption(account, row));
        }
        orderLineRepository.save(updated.build());
        if (codeForward || list.createsLines()) {
            ElevenstOrderLine.ElevenstOrderLineBuilder mirrorUpdate = mirror.toBuilder();
            if (codeForward) {
                mirrorUpdate.platformStatus(list.code());
            }
            if (list.createsLines()) {
                mirrorUpdate.prdStckNo(text(row, "prdStckNo"))
                        .sellerStockCd(text(row, "sellerStockCd"))
                        .raw(raw(row));
            }
            elevenstOrderLineRepository.save(mirrorUpdate.build());
        }
    }

    private Order upsertOrder(MarketplaceAccount account, String ordNo, Map<String, String> row) {
        String ordererName = trim(text(row, "ordNm"), NAME_MAX_LENGTH);
        String receiverName = trim(text(row, "rcvrNm"), NAME_MAX_LENGTH);
        return orderRepository.findByMarketplaceAccount_IdAndExternalOrderId(account.getId(), ordNo)
                .orElseGet(() -> orderRepository.save(Order.builder()
                        .marketplaceAccount(account)
                        .platform(Platform.ELEVENST)
                        .externalOrderId(ordNo)
                        // D32: 11st payment time (ordStlEndDt) read as KST wall clock.
                        .orderedAt(ElevenstTimes.parse(text(row, "ordStlEndDt")))
                        .ordererName(ordererName)
                        .receiverName(receiverName)
                        .build()));
    }

    /** Delivery bundle = {@code dlvNo}; blank → no bundle row (same rule as the Coupang box id). */
    private OrderShipment upsertShipment(Order order, Map<String, String> row) {
        String dlvNo = text(row, "dlvNo");
        if (dlvNo == null) {
            return null;
        }
        return orderShipmentRepository.findByOrder_IdAndExternalShipmentId(order.getId(), dlvNo)
                .orElseGet(() -> orderShipmentRepository.save(OrderShipment.builder()
                        .order(order)
                        .externalShipmentId(dlvNo)
                        // D31: written on the first insert only.
                        .shippingFee(money(row, "dlvCst"))
                        .remoteFee(money(row, "bmDlvCst"))
                        .trackingAvailable(true)
                        .build()));
    }

    /**
     * FEATURE_2611_12 / D25: first, the option of the same sales channel's 11st listings for this {@code prdNo} whose
     * stored market option id is the line's {@code prdStckNo} (an imported product — 11st's own option number).
     * D17: {@code sellerStockCd} read as our listing option id; kept only when it is an 11st option of the same
     * sales channel for this {@code prdNo}. FEATURE_2611_14 / D1 · D7: when both {@code sellerStockCd} and the
     * chosen option name ({@code slctPrdOptNm}) are blank, the line takes the only active option of the seller's
     * 11st listings for this {@code prdNo} (a single option is registered without an option block). Anything else
     * (not a number, another channel, a product registered outside oclyx and not imported, zero or several active
     * options) → null, and the line shows under the purchase list's unmapped group.
     */
    private ProductListingOption resolveOption(MarketplaceAccount account, Map<String, String> row) {
        String sellerStockCd = text(row, "sellerStockCd");
        String prdNo = text(row, "prdNo");
        String prdStckNo = text(row, "prdStckNo");
        if (prdNo != null && prdStckNo != null) {
            List<ProductListingOption> byMarketId =
                    productListingOptionRepository.findElevenstOptionsByMarketId(account.getId(), prdNo, prdStckNo);
            if (!byMarketId.isEmpty()) {
                return byMarketId.get(0);
            }
        }
        if (sellerStockCd == null && prdNo != null && text(row, "slctPrdOptNm") == null) {
            List<ProductListingOption> active =
                    productListingOptionRepository.findActiveElevenstOptions(account.getId(), prdNo);
            return active.size() == 1 ? active.get(0) : null;
        }
        if (sellerStockCd == null || prdNo == null || !sellerStockCd.chars().allMatch(Character::isDigit)
                || sellerStockCd.length() > 18) {
            return null;
        }
        return productListingOptionRepository
                .findElevenstOrderOption(Long.parseLong(sellerStockCd), account.getId(), prdNo)
                .orElse(null);
    }

    /** D43: allow-listed fields only, as {@code <order><field>value</field>…</order>}. */
    static String raw(Map<String, String> row) {
        StringBuilder xml = new StringBuilder("<order>");
        for (String field : RAW_FIELDS) {
            String value = row.get(field);
            if (value != null) {
                ElevenstXml.element(xml, field, value);
            }
        }
        return xml.append("</order>").toString();
    }

    /** Order-list item name = {@code prdNm}, plus {@code / slctPrdOptNm} when an option name is present. */
    private static String itemName(Map<String, String> row) {
        String product = text(row, "prdNm");
        String option = text(row, "slctPrdOptNm");
        String name = (option == null) ? product : (product == null ? option : product + " / " + option);
        return trim(name, ITEM_NAME_MAX_LENGTH);
    }

    private static int rank(OrderStatus status) {
        return status == null ? -1 : FORWARD.indexOf(status);
    }

    private static String text(Map<String, String> row, String field) {
        String value = row.get(field);
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static int intValue(Map<String, String> row, String field) {
        BigDecimal value = money(row, field);
        return value == null ? 0 : value.intValue();
    }

    /** 11st amounts are plain decimal text; blank or unreadable → null (unknown, not 0). */
    private static BigDecimal money(Map<String, String> row, String field) {
        String value = text(row, field);
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(value.replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal sum(BigDecimal a, BigDecimal b) {
        if (a == null && b == null) {
            return null;
        }
        return (a == null ? BigDecimal.ZERO : a).add(b == null ? BigDecimal.ZERO : b);
    }

    private static String trim(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
