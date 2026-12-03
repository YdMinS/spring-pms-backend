package com.pms.service;

import com.pms.domain.OrderShipment;
import com.pms.domain.ParcelStatus;
import com.pms.domain.ShipmentParcel;
import com.pms.repository.ShipmentParcelRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The <b>one door</b> for creating physical-box rows from invoice numbers (FEATURE_2609_40 / PLAN D5 · D7).
 *
 * <p>There are three save paths and all go through here:
 * <ul>
 *   <li>Shipment confirm — {@link InvoiceWriteBack} (the carrier result file, bulk) · the marketplaces'
 *       {@link ShipmentInvoiceAdapter}s and {@link ElevenstManualShipper} (single manual) — FEATURE_2610_23 / D21</li>
 *   <li>Order sync backfill — {@link com.pms.service.coupang.OrderUpserter}</li>
 *   <li>Carrier picked by hand — {@link #assignCarrier} (FEATURE_2612_01 D10)</li>
 * </ul>
 *
 * <p>🔴 An existing (delivery bundle, invoice number) is never created twice and its status · carrier · packing result
 * are never overwritten by these record paths — the carrier changes only through {@link #assignCarrier}
 * (FEATURE_2612_01 D13). Only its representative flag moves ({@link #recordRepresentative} ·
 * {@link #syncMarketInvoices}, FEATURE_2611_35 D27 · D28), and only {@link #syncMarketInvoices} deletes a row — an old
 * representative that was not packed (D26).
 *
 * <p>🔴 {@code parcel_seq} is one more than the bundle's largest — rows can be deleted (FEATURE_2611_35 D19 · D26), so
 * the row count would repeat a number. There is still no total-count column.
 *
 * <p>⚠️ Callers <b>must swallow failures</b> — a box save must not break the shipment confirm or the order sync.
 * This class does not hide exceptions (each call site knows which log it wants).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShipmentParcelRecorder {

    private final ShipmentParcelRepository shipmentParcelRepository;
    private final ShipmentParcelRemover shipmentParcelRemover;

    /**
     * 배송 묶음에 송장 1장짜리 실물 박스를 기록한다. 이미 같은 송장이 있으면 <b>그 행을 그대로</b> 돌려준다.
     *
     * @param shipment      부모 배송 묶음. null 이면 아무것도 하지 않는다(빈 shipmentBoxId 주문)
     * @param invoiceNumber 송장번호. 비어 있으면 아무것도 하지 않는다
     * @param carrierCode   플랫폼 택배사 코드. 모르면 null (D6 — 코드가 없다고 송장을 버리지 않는다)
     * @param carrierName   마켓이 준 택배사 이름 원문. 없으면 null
     * @return 새로 만들었거나 이미 있던 박스. 저장할 수 없는 입력이면 empty
     */
    @Transactional
    public Optional<ShipmentParcel> record(OrderShipment shipment, String invoiceNumber,
                                           String carrierCode, String carrierName) {
        return recordRow(shipment, invoiceNumber, carrierCode, carrierName, false);
    }

    private Optional<ShipmentParcel> recordRow(OrderShipment shipment, String invoiceNumber,
                                               String carrierCode, String carrierName, boolean carrierPickedByHand) {
        // Always the normalized invoice number (hyphens · spaces removed) — every save path meets here, so scan and reconciliation see one value.
        String invoice = InvoiceNumbers.normalize(invoiceNumber);
        if (shipment == null || shipment.getId() == null || invoice == null || invoice.isEmpty()) {
            return Optional.empty();
        }
        Optional<ShipmentParcel> existing =
                shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(shipment.getId(), invoice);
        if (existing.isPresent()) {
            return existing;                     // Idempotent — the status (PACKED included) is not touched.
        }

        int seq = nextSeq(shipment.getId());
        ShipmentParcel saved = shipmentParcelRepository.save(ShipmentParcel.builder()
                .orderShipment(shipment)
                .invoiceNumber(invoice)
                .carrierCode(blankToNull(carrierCode))
                .carrierName(blankToNull(carrierName))
                .parcelSeq(seq)
                .status(ParcelStatus.PENDING)
                .carrierPickedByHand(carrierPickedByHand)
                .build());
        log.info("[parcel] 실물 박스 생성: shipment={} invoice={} seq={}", shipment.getId(), invoice, seq);
        return Optional.of(saved);
    }

    /**
     * Records the bundle's representative invoice — the one sent to the marketplace (FEATURE_2611_35 D27), or the real
     * invoice of a market-direct bundle (FEATURE_2612_02 D3).
     *
     * <p>An existing row only gets its flag turned on — status, carrier and packing result stay. A new row follows
     * {@link #record} with the flag on.
     *
     * @return the flagged row, or empty for an input that cannot be stored (same checks as {@link #record})
     */
    @Transactional
    public Optional<ShipmentParcel> recordRepresentative(OrderShipment shipment, String invoiceNumber,
                                                         String carrierCode, String carrierName) {
        String invoice = InvoiceNumbers.normalize(invoiceNumber);
        if (shipment == null || shipment.getId() == null || invoice == null || invoice.isEmpty()) {
            return Optional.empty();
        }
        Optional<ShipmentParcel> existing =
                shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(shipment.getId(), invoice);
        if (existing.isPresent()) {
            ShipmentParcel parcel = existing.get();
            if (parcel.isRepresentative()) {
                return existing;
            }
            return Optional.of(shipmentParcelRepository.save(parcel.toBuilder().representative(true).build()));
        }
        return Optional.of(create(shipment, invoice, carrierCode, carrierName, false));
    }

    /**
     * Records one invoice of the 11st split send — representative and 「나눠 보냄」 (FEATURE_2611_35 D28 round 18 · R22).
     *
     * <p>An existing row gets both flags turned on (one save, none when both are already on). The carrier name is null.
     */
    @Transactional
    public Optional<ShipmentParcel> recordSplitRepresentative(OrderShipment shipment, String invoiceNumber,
                                                              String carrierCode) {
        String invoice = InvoiceNumbers.normalize(invoiceNumber);
        if (shipment == null || shipment.getId() == null || invoice == null || invoice.isEmpty()) {
            return Optional.empty();
        }
        Optional<ShipmentParcel> existing =
                shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(shipment.getId(), invoice);
        if (existing.isPresent()) {
            ShipmentParcel parcel = existing.get();
            if (parcel.isRepresentative() && parcel.isSplitShipment()) {
                return existing;
            }
            return Optional.of(shipmentParcelRepository.save(
                    parcel.toBuilder().representative(true).splitShipment(true).build()));
        }
        return Optional.of(create(shipment, invoice, carrierCode, null, true));
    }

    /**
     * Records extra box labels kept only here, never sent to the marketplace (FEATURE_2611_35 D3 · D14).
     * Blank and already-present numbers are skipped by {@link #record}.
     */
    @Transactional
    public void recordExtras(OrderShipment shipment, List<String> invoiceNumbers,
                             String carrierCode, String carrierName) {
        recordExtras(shipment, invoiceNumbers, carrierCode, carrierName, false);
    }

    /**
     * Same as the four-argument form; {@code carrierPickedByHand} copies the representative's hand-picked flag onto new
     * rows (FEATURE_2612_01 D15).
     */
    @Transactional
    public void recordExtras(OrderShipment shipment, List<String> invoiceNumbers,
                             String carrierCode, String carrierName, boolean carrierPickedByHand) {
        if (invoiceNumbers == null) {
            return;
        }
        for (String invoiceNumber : invoiceNumbers) {
            recordRow(shipment, invoiceNumber, carrierCode, carrierName, carrierPickedByHand);
        }
    }

    /**
     * Writes a carrier picked by a person (FEATURE_2612_01 D10 · D13 · R3), or clears it back to 「택배사 모름」 (D17).
     * The caller checks {@link ShipmentParcel#isCarrierPickable()} and the registered code first.
     */
    @Transactional
    public ShipmentParcel assignCarrier(ShipmentParcel parcel, String carrierCode, String carrierName) {
        String code = blankToNull(carrierCode);
        ShipmentParcel changed = code == null
                ? parcel.toBuilder().carrierCode(null).carrierName(null).carrierPickedByHand(false).build()
                : parcel.toBuilder().carrierCode(code).carrierName(blankToNull(carrierName))
                        .carrierPickedByHand(true).build();
        log.info("[parcel] carrier picked by hand: parcel={} code={}", parcel.getId(), code);
        return shipmentParcelRepository.save(changed);
    }

    /**
     * Makes the marketplace's invoices the bundle's representatives (FEATURE_2611_35 D26 · D28). Also takes a typed
     * real invoice for a market-direct bundle (FEATURE_2612_02 D10 · D15).
     *
     * <p>Every received number is flagged ({@link #recordRepresentative}); every other representative row is retired
     * ({@link #retireRepresentative}) — except a 「나눠 보냄」 row, which is never deleted nor unflagged here
     * (D28 round 18, the only place this rule lives). A blank-only input changes nothing.
     */
    @Transactional
    public void syncMarketInvoices(OrderShipment shipment, Collection<String> marketInvoices,
                                   String carrierCode, String carrierName) {
        Set<String> received = new LinkedHashSet<>();
        if (marketInvoices != null) {
            for (String raw : marketInvoices) {
                String invoice = InvoiceNumbers.normalize(raw);
                if (invoice != null && !invoice.isEmpty()) {
                    received.add(invoice);
                }
            }
        }
        if (received.isEmpty() || shipment == null || shipment.getId() == null) {
            return;
        }
        for (String invoice : received) {
            recordRepresentative(shipment, invoice, carrierCode, carrierName);
        }
        for (ShipmentParcel parcel : shipmentParcelRepository.findByOrderShipment_IdOrderByParcelSeqAsc(shipment.getId())) {
            if (parcel.isRepresentative() && !parcel.isSplitShipment()
                    && !received.contains(parcel.getInvoiceNumber())) {
                retireRepresentative(shipment, parcel.getInvoiceNumber());
            }
        }
    }

    /**
     * Retires one representative by the D26 rule (FEATURE_2611_35): packed = flag off, row kept (a box that really
     * left) · otherwise (PENDING · UNUSED) = deleted. Missing or non-representative rows are left alone.
     */
    @Transactional
    public void retireRepresentative(OrderShipment shipment, String invoiceNumber) {
        String invoice = InvoiceNumbers.normalize(invoiceNumber);
        if (shipment == null || shipment.getId() == null || invoice == null || invoice.isEmpty()) {
            return;
        }
        Optional<ShipmentParcel> found =
                shipmentParcelRepository.findByOrderShipment_IdAndInvoiceNumber(shipment.getId(), invoice);
        if (found.isEmpty() || !found.get().isRepresentative()) {
            return;
        }
        ShipmentParcel parcel = found.get();
        if (parcel.getStatus() == ParcelStatus.PACKED) {
            shipmentParcelRepository.save(parcel.toBuilder().representative(false).build());
            log.info("[parcel] representative unflagged (packed): shipment={} invoice={}", shipment.getId(), invoice);
        } else {
            shipmentParcelRemover.remove(parcel);
        }
    }

    /** A new representative row (split = 「나눠 보냄」 too) — the same row {@link #record} builds, flagged. */
    private ShipmentParcel create(OrderShipment shipment, String invoice, String carrierCode, String carrierName,
                                  boolean split) {
        int seq = nextSeq(shipment.getId());
        ShipmentParcel saved = shipmentParcelRepository.save(ShipmentParcel.builder()
                .orderShipment(shipment)
                .invoiceNumber(invoice)
                .carrierCode(blankToNull(carrierCode))
                .carrierName(blankToNull(carrierName))
                .parcelSeq(seq)
                .status(ParcelStatus.PENDING)
                .representative(true)
                .splitShipment(split)
                .build());
        log.info("[parcel] representative created: shipment={} invoice={} seq={} split={}",
                shipment.getId(), invoice, seq, split);
        return saved;
    }

    /** The bundle's largest {@code parcel_seq} + 1, or 1 for an empty bundle (FEATURE_2611_35 R18). */
    private int nextSeq(Long shipmentId) {
        return shipmentParcelRepository.findTopByOrderShipment_IdOrderByParcelSeqDesc(shipmentId)
                .map(p -> p.getParcelSeq() + 1).orElse(1);
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
