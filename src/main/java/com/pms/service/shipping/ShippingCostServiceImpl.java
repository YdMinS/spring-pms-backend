package com.pms.service.shipping;

import com.pms.domain.CarrierRate;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Order;
import com.pms.domain.ParcelStatus;
import com.pms.domain.Platform;
import com.pms.domain.Seller;
import com.pms.domain.ShipmentParcel;
import com.pms.dto.response.ShippingCostByChannelResponse;
import com.pms.dto.response.ShippingCostByChannelResponse.ChannelRow;
import com.pms.dto.response.ShippingCostByChannelResponse.SellerRow;
import com.pms.dto.response.ShippingCostCounts;
import com.pms.dto.response.ShippingCostDateRow;
import com.pms.dto.response.ShippingCostUnknownRow;
import com.pms.repository.CarrierRateRepository;
import com.pms.repository.PlatformCarrierCodeRepository;
import com.pms.repository.ShipmentParcelRepository;
import com.pms.service.CarrierCodeService;
import com.pms.service.CarrierOption;
import com.pms.service.coupang.SyncWindow;
import com.pms.service.packing.CombinedParcels;
import com.pms.service.packing.ParcelTimes;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * {@link ShippingCostService} implementation (FEATURE_2611_35 D1 · D2 · D5 · D6 · D7 · D9 · D20 · D23 · D24 · D25).
 *
 * <p>One parcel row:
 * <ul>
 *   <li>day = KST date of {@code packedAt} (packed) or {@code createdAt} (pending)</li>
 *   <li>packed → counted; its rate on that day × (1 + VAT, 0 when 「택배비에 부가세 10% 더하기」 is off — FEATURE_2612_10 D9) via {@link CarrierRate#chargeWithVat} is added, or it is
 *       counted as unknown amount when no rate is found (D7)</li>
 *   <li>pending → counted as unpacked (D25)</li>
 *   <li>a packed row closed together with other rows of the same box (same invoice number and packedAt) that is not the box's {@link CombinedParcels#costCarrier} is skipped entirely (FEATURE_2612_02 D9)</li>
 * </ul>
 *
 * <p>{@link #unknownAmounts} lists the packed rows of the same loop that land in {@code unknownAmountCount} — rows
 * skipped by {@link CombinedParcels#nonCarrierIds} are skipped there too — with
 * {@link DeliveryChargeBook#missingReason} (FEATURE_2612_01 R5 · R6 · R15).
 *
 * <p>❌ Rate lookup lives in {@link DeliveryChargeBook} and rounding in {@link CarrierRate#chargeWithVat} only — do
 * not add a copy here.
 */
@Service
@Transactional(readOnly = true)
public class ShippingCostServiceImpl implements ShippingCostService {

    private final ShipmentParcelRepository shipmentParcelRepository;
    private final CarrierRateRepository carrierRateRepository;
    private final PlatformCarrierCodeRepository platformCarrierCodeRepository;
    private final CarrierCodeService carrierCodeService;
    private final ShippingCostSettingService shippingCostSettingService;

    public ShippingCostServiceImpl(ShipmentParcelRepository shipmentParcelRepository,
                                   CarrierRateRepository carrierRateRepository,
                                   PlatformCarrierCodeRepository platformCarrierCodeRepository,
                                   CarrierCodeService carrierCodeService,
                                   ShippingCostSettingService shippingCostSettingService) {
        this.shipmentParcelRepository = shipmentParcelRepository;
        this.carrierRateRepository = carrierRateRepository;
        this.platformCarrierCodeRepository = platformCarrierCodeRepository;
        this.carrierCodeService = carrierCodeService;
        this.shippingCostSettingService = shippingCostSettingService;
    }

    @Override
    public ShippingCostByChannelResponse byChannel(LocalDate from, LocalDate to) {
        BigDecimal vatRate = shippingCostSettingService.carrierVatRate();
        Period period = period(from, to);
        DeliveryChargeBook book = book();

        Map<Long, Seller> sellers = new TreeMap<>();
        Map<Long, Map<Long, MarketplaceAccount>> accountsBySeller = new TreeMap<>();
        Map<Long, Tally> sellerTallies = new TreeMap<>();
        Map<Long, Tally> accountTallies = new TreeMap<>();
        Tally total = new Tally();

        List<ShipmentParcel> parcels = parcels(period);
        Set<Long> skipped = CombinedParcels.nonCarrierIds(parcels);
        for (ShipmentParcel parcel : parcels) {
            if (skipped.contains(parcel.getId())) {
                continue;
            }
            LocalDate day = kstDay(parcel);
            if (day == null) {
                continue;
            }
            MarketplaceAccount account = parcel.getOrderShipment().getOrder().getMarketplaceAccount();
            Seller seller = account.getSeller();
            sellers.putIfAbsent(seller.getId(), seller);
            accountsBySeller.computeIfAbsent(seller.getId(), id -> new TreeMap<>())
                    .putIfAbsent(account.getId(), account);
            Tally sellerTally = sellerTallies.computeIfAbsent(seller.getId(), id -> new Tally());
            Tally accountTally = accountTallies.computeIfAbsent(account.getId(), id -> new Tally());
            for (Tally tally : List.of(total, sellerTally, accountTally)) {
                add(tally, parcel, day, book, vatRate);
            }
        }

        List<SellerRow> sellerRows = new ArrayList<>();
        for (Map.Entry<Long, Seller> entry : sellers.entrySet()) {
            List<ChannelRow> channelRows = new ArrayList<>();
            for (MarketplaceAccount account : accountsBySeller.get(entry.getKey()).values()) {
                channelRows.add(new ChannelRow(account.getId(), account.getPlatform().name(),
                        account.getAccountAlias(), accountTallies.get(account.getId()).counts()));
            }
            sellerRows.add(new SellerRow(entry.getKey(), entry.getValue().getSellerName(),
                    sellerTallies.get(entry.getKey()).counts(), channelRows));
        }
        return new ShippingCostByChannelResponse(total.counts(), sellerRows);
    }

    @Override
    public List<ShippingCostDateRow> byDate(LocalDate from, LocalDate to, ShippingCostUnit unit, Long sellerId,
                                            Long accountId) {
        BigDecimal vatRate = shippingCostSettingService.carrierVatRate();
        Period period = period(from, to);
        ShippingCostUnit rowUnit = unit == null ? ShippingCostUnit.DAY : unit;

        Map<String, Tally> rows = new LinkedHashMap<>();
        if (rowUnit == ShippingCostUnit.MONTH) {
            for (YearMonth month = YearMonth.from(period.from()); !month.isAfter(YearMonth.from(period.to()));
                 month = month.plusMonths(1)) {
                rows.put(month.toString(), new Tally());
            }
        } else {
            for (LocalDate day = period.from(); !day.isAfter(period.to()); day = day.plusDays(1)) {
                rows.put(day.toString(), new Tally());
            }
        }

        DeliveryChargeBook book = book();
        List<ShipmentParcel> parcels = parcels(period);
        Set<Long> skipped = CombinedParcels.nonCarrierIds(parcels);
        for (ShipmentParcel parcel : parcels) {
            if (skipped.contains(parcel.getId())) {
                continue;
            }
            MarketplaceAccount account = parcel.getOrderShipment().getOrder().getMarketplaceAccount();
            if (sellerId != null && !Objects.equals(account.getSeller().getId(), sellerId)) {
                continue;
            }
            if (accountId != null && !Objects.equals(account.getId(), accountId)) {
                continue;
            }
            LocalDate day = kstDay(parcel);
            if (day == null) {
                continue;
            }
            String key = rowUnit == ShippingCostUnit.MONTH ? YearMonth.from(day).toString() : day.toString();
            Tally tally = rows.get(key);
            if (tally != null) {
                add(tally, parcel, day, book, vatRate);
            }
        }

        List<ShippingCostDateRow> result = new ArrayList<>();
        rows.forEach((key, tally) -> result.add(new ShippingCostDateRow(key, tally.counts())));
        return result;
    }

    @Override
    public List<ShippingCostUnknownRow> unknownAmounts(LocalDate from, LocalDate to, Long sellerId, Long accountId) {
        Period period = period(from, to);
        DeliveryChargeBook book = book();

        Map<Platform, List<CarrierOption>> optionsByPlatform = new EnumMap<>(Platform.class);
        List<ShippingCostUnknownRow> result = new ArrayList<>();
        List<ShipmentParcel> parcels = parcels(period);
        Set<Long> skipped = CombinedParcels.nonCarrierIds(parcels);
        for (ShipmentParcel parcel : parcels) {
            if (skipped.contains(parcel.getId())) {
                continue;
            }
            if (parcel.getStatus() != ParcelStatus.PACKED) {
                continue;
            }
            Order order = parcel.getOrderShipment().getOrder();
            MarketplaceAccount account = order.getMarketplaceAccount();
            if (sellerId != null && !Objects.equals(account.getSeller().getId(), sellerId)) {
                continue;
            }
            if (accountId != null && !Objects.equals(account.getId(), accountId)) {
                continue;
            }
            LocalDate day = kstDay(parcel);
            if (day == null) {
                continue;
            }
            UnknownAmountReason reason = book.missingReason(order.getPlatform(), parcel.getCarrierCode(), day)
                    .orElse(null);
            if (reason == null) {
                continue;
            }
            String carrierName = carrierName(parcel, order.getPlatform(), optionsByPlatform);
            String carrierLabel = carrierName != null ? carrierName : parcel.getCarrierCode();
            result.add(new ShippingCostUnknownRow(parcel.getId(), day.toString(),
                    account.getSeller().getSellerName(), order.getPlatform().name(), account.getAccountAlias(),
                    order.getExternalOrderId(), parcel.getInvoiceNumber(), parcel.getCarrierCode(), carrierName,
                    reason.name(), reason.text(carrierLabel, day), parcel.isCarrierPickable()));
        }
        result.sort(Comparator.comparing(ShippingCostUnknownRow::packedDate)
                .thenComparing(ShippingCostUnknownRow::parcelId));
        return result;
    }

    /**
     * The carrier name of a list row (FEATURE_2612_01 R7): the parcel's own name, else the name of its code among the
     * platform's carrier options (read once per platform per request), else null.
     */
    private String carrierName(ShipmentParcel parcel, Platform platform,
                               Map<Platform, List<CarrierOption>> optionsByPlatform) {
        if (parcel.getCarrierName() != null && !parcel.getCarrierName().isBlank()) {
            return parcel.getCarrierName();
        }
        String code = parcel.getCarrierCode();
        if (code == null || platform == null) {
            return null;
        }
        return optionsByPlatform.computeIfAbsent(platform, carrierCodeService::findOptions).stream()
                .filter(option -> option.deliveryCompanyCode().equals(code))
                .findFirst()
                .map(CarrierOption::carrierName)
                .orElse(null);
    }

    private Period period(LocalDate from, LocalDate to) {
        LocalDate end = to != null ? to : LocalDate.now(SyncWindow.KST);
        LocalDate start = from != null ? from : end.withDayOfMonth(1);
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("조회 시작일이 종료일보다 늦습니다");
        }
        return new Period(start, end);
    }

    private List<ShipmentParcel> parcels(Period period) {
        return shipmentParcelRepository.findForShippingCost(ParcelStatus.PACKED, ParcelStatus.PENDING,
                ParcelTimes.kstDayStartAsUtc(period.from()),
                ParcelTimes.kstDayStartAsUtc(period.to().plusDays(1)));
    }

    private DeliveryChargeBook book() {
        return DeliveryChargeBook.of(platformCarrierCodeRepository.findAllWithCarrier(),
                carrierRateRepository.findAllWithCarrier());
    }

    private static LocalDate kstDay(ShipmentParcel parcel) {
        LocalDateTime utc = parcel.getStatus() == ParcelStatus.PACKED ? parcel.getPackedAt() : parcel.getCreatedAt();
        LocalDateTime kst = ParcelTimes.utcToKst(utc);
        return kst == null ? null : kst.toLocalDate();
    }

    private void add(Tally tally, ShipmentParcel parcel, LocalDate day, DeliveryChargeBook book, BigDecimal vatRate) {
        if (parcel.getStatus() == ParcelStatus.PACKED) {
            tally.packedCount++;
            book.costOn(parcel.getOrderShipment().getOrder().getPlatform(), parcel.getCarrierCode(), day)
                    .ifPresentOrElse(
                            cost -> tally.amount = tally.amount.add(CarrierRate.chargeWithVat(cost, vatRate)),
                            () -> tally.unknownAmountCount++);
        } else if (parcel.getStatus() == ParcelStatus.PENDING) {
            tally.unpackedCount++;
        }
    }

    private record Period(LocalDate from, LocalDate to) {
    }

    /** Mutable running counts of one row — turned into {@link ShippingCostCounts} at the end. */
    private static final class Tally {
        private int packedCount;
        private BigDecimal amount = BigDecimal.ZERO;
        private int unknownAmountCount;
        private int unpackedCount;

        ShippingCostCounts counts() {
            return new ShippingCostCounts(packedCount, amount, unknownAmountCount, unpackedCount);
        }
    }
}
