package com.pms.service.shipping;

import com.pms.domain.CarrierRate;
import com.pms.domain.ParcelStatus;
import com.pms.domain.Platform;
import com.pms.domain.Seller;
import com.pms.domain.ShipmentParcel;
import com.pms.repository.CarrierRateRepository;
import com.pms.repository.PlatformCarrierCodeRepository;
import com.pms.repository.SellerShippingPayerRepository;
import com.pms.repository.ShipmentParcelRepository;
import com.pms.service.CarrierOption;
import com.pms.service.coupang.SyncWindow;
import com.pms.service.packing.CombinedParcels;
import com.pms.service.packing.ParcelTimes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The one calculation of shipping debts of 「사업자 간 채무」 (FEATURE_2612_10 D1 · D33).
 *
 * <p><b>File</b>: {@code src/main/java/com/pms/service/shipping/ShippingDebtCalculator.java}
 *
 * <p>Nothing is stored (D1): the shares are rebuilt from the packed boxes on every call. Read range = the first day of
 * the earliest month a payer is designated (KST midnight) up to tomorrow KST midnight (R9); no designation = no read.
 *
 * <p>Order per box (D33):
 * <ol>
 *   <li>box amounts — the delivery charge = the rate of the cost carrier row on its KST packed day with
 *       {@link CarrierRate#chargeWithVat} (null when no rate), the box charge = its actual box cost (null = 0) with
 *       {@link CarrierRate#chargeWithVat}</li>
 *   <li>split — each amount through {@link CarrierRate#debtorShare} by the sellers of the box (R7)</li>
 *   <li>debt — every seller of the box whose payer in that month is set (R8, {@link ShippingPayerHistory#payerOf})
 *       owes one share to that payer</li>
 * </ol>
 *
 * <p>Used by {@code SellerDebtServiceImpl} (pairs · entries). No {@code @Transactional}: joins the caller's read-only
 * transaction.
 *
 * <pre>{@code
 * for (ShippingDebtShare share : shippingDebtCalculator.shares()) { ... }
 * }</pre>
 *
 * <p>❌ Do not compute a shipping debt share elsewhere — call {@link #shares()}.
 * ❌ Do not round or split here — only {@link CarrierRate#chargeWithVat} and {@link CarrierRate#debtorShare}.
 */
@Component
@RequiredArgsConstructor
public class ShippingDebtCalculator {

    private final ShipmentParcelRepository shipmentParcelRepository;
    private final CarrierRateRepository carrierRateRepository;
    private final PlatformCarrierCodeRepository platformCarrierCodeRepository;
    private final SellerShippingPayerRepository sellerShippingPayerRepository;
    private final ShippingCostSettingService shippingCostSettingService;
    private final CarrierNameLookup carrierNameLookup;

    /**
     * Every debt share of the packed boxes in the read range, in box order, then by debtor id ascending.
     *
     * @return the shares, empty when no payer is designated
     */
    public List<ShippingDebtShare> shares() {
        ShippingPayerHistory history = ShippingPayerHistory.of(sellerShippingPayerRepository.findAllWithSellers());
        Optional<YearMonth> firstPayerMonth = history.firstPayerMonth();
        if (firstPayerMonth.isEmpty()) {
            return List.of();
        }
        LocalDate first = firstPayerMonth.get().atDay(1);
        List<ShipmentParcel> rows = shipmentParcelRepository.findForShippingCost(ParcelStatus.PACKED,
                ParcelStatus.PENDING, ParcelTimes.kstDayStartAsUtc(first),
                ParcelTimes.kstDayStartAsUtc(LocalDate.now(SyncWindow.KST).plusDays(1)));
        DeliveryChargeBook book = DeliveryChargeBook.of(platformCarrierCodeRepository.findAllWithCarrier(),
                carrierRateRepository.findAllWithCarrier());
        BigDecimal carrierVatRate = shippingCostSettingService.carrierVatRate();
        BigDecimal boxVatRate = shippingCostSettingService.boxVatRate();
        Map<Platform, List<CarrierOption>> optionsByPlatform = new EnumMap<>(Platform.class);

        List<ShippingDebtShare> shares = new ArrayList<>();
        for (List<ShipmentParcel> box : CombinedParcels.boxes(rows)) {
            ShipmentParcel carrier = CombinedParcels.costCarrier(box);
            LocalDateTime packedKst = ParcelTimes.utcToKst(carrier.getPackedAt());
            if (packedKst == null) {
                continue;
            }
            LocalDate packedOn = packedKst.toLocalDate();
            YearMonth month = YearMonth.from(packedOn);
            Platform platform = carrier.getOrderShipment().getOrder().getPlatform();

            // D33 ①: the box amounts
            BigDecimal deliveryCharge = book.costOn(platform, carrier.getCarrierCode(), packedOn)
                    .map(cost -> CarrierRate.chargeWithVat(cost, carrierVatRate)).orElse(null);
            BigDecimal boxCost = carrier.getActualBoxCost() == null ? BigDecimal.ZERO : carrier.getActualBoxCost();
            BigDecimal boxCharge = CarrierRate.chargeWithVat(boxCost, boxVatRate);

            // R7: the sellers of the box, by id
            Map<Long, Seller> sellers = new TreeMap<>();
            Map<Long, List<String>> orderNumbersBySeller = new TreeMap<>();
            for (ShipmentParcel row : box) {
                Seller seller = row.getOrderShipment().getOrder().getMarketplaceAccount().getSeller();
                sellers.putIfAbsent(seller.getId(), seller);
                List<String> numbers = orderNumbersBySeller.computeIfAbsent(seller.getId(), id -> new ArrayList<>());
                String number = row.getOrderShipment().getOrder().getExternalOrderId();
                if (number != null && !numbers.contains(number)) {
                    numbers.add(number);
                }
            }
            int sellerCount = sellers.size();

            // D33 ②: the debtor shares
            BigDecimal deliveryShare = deliveryCharge == null ? null : CarrierRate.debtorShare(deliveryCharge, sellerCount);
            BigDecimal boxShare = CarrierRate.debtorShare(boxCharge, sellerCount);

            String name = carrierNameLookup.nameOf(carrier, platform, optionsByPlatform);
            String carrierName = name != null ? name : carrier.getCarrierCode();

            // D33 ③: each seller follows its own payer of that month (R8)
            for (Map.Entry<Long, Seller> entry : sellers.entrySet()) {
                Seller creditor = history.payerOf(entry.getValue(), month);
                if (creditor == null) {
                    continue;
                }
                List<String> orderNumbers = orderNumbersBySeller.get(entry.getKey()).stream().sorted().toList();
                shares.add(new ShippingDebtShare(entry.getValue(), creditor, packedOn, carrier.getId(), orderNumbers,
                        carrierName, carrier.getInvoiceNumber(), deliveryShare, boxShare, sellerCount));
            }
        }
        return shares;
    }
}
