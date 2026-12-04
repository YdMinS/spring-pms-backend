package com.pms.service.alert;

import com.pms.domain.AlertType;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterUnitShortage;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.Product;
import com.pms.domain.Seller;
import com.pms.dto.response.AlertFeedItemResponse;
import com.pms.service.masterstock.MasterShortageReader;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The one source of STOCK_SHORTAGE rows — the feed lists them and the summary counts them (R20)
 * (FEATURE_2612_03 / D47 · D52 · D53 · D57).
 *
 * <p>One row = one order with unshipped shortage records. Nothing is stored: the rows are rebuilt from
 * {@link MasterShortageReader#unshipped()} on every call. No time window (D47) — a shortage stays until the order
 * ships or the shortage is resolved. Orders without {@code orderedAt} are left out (R20).</p>
 *
 * <p>No {@code @Transactional}: joins the caller's read-only transaction.</p>
 *
 * <p>❌ Do not group shortage records into alert rows anywhere else — call {@link #rows()}.</p>
 *
 * <pre>
 * List&lt;AlertFeedItemResponse&gt; rows = stockShortageAlerts.rows();   // feed
 * long count = stockShortageAlerts.rows().size();                     // summary
 * </pre>
 */
@Component
@RequiredArgsConstructor
public class StockShortageAlerts {

    /** Same value as the feed's detail preview length (that constant is private). */
    static final int DETAIL_MAX_LENGTH = 200;

    private final MasterShortageReader masterShortageReader;

    /** One row per order with an unshipped shortage. Not sorted — the caller sorts. */
    public List<AlertFeedItemResponse> rows() {
        Map<Long, List<MasterUnitShortage>> byOrder = masterShortageReader.unshipped().stream()
                .collect(Collectors.groupingBy(shortage -> shortage.getOrderLine().getOrder().getId(),
                        LinkedHashMap::new, Collectors.toList()));
        List<AlertFeedItemResponse> rows = new ArrayList<>();
        for (List<MasterUnitShortage> shortages : byOrder.values()) {
            Order order = shortages.get(0).getOrderLine().getOrder();
            if (order.getOrderedAt() == null) {
                continue;
            }
            rows.add(toItem(order, shortages));
        }
        return rows;
    }

    private AlertFeedItemResponse toItem(Order order, List<MasterUnitShortage> shortages) {
        OrderLine openLine = shortages.stream()
                .map(MasterUnitShortage::getOrderLine)
                .min(Comparator.comparing(OrderLine::getId))
                .orElseThrow();
        return new AlertFeedItemResponse(
                AlertType.STOCK_SHORTAGE,
                openLine.getId(),
                order.getExternalOrderId(),
                (order.getPlatform() != null) ? order.getPlatform().name() : null,
                sellerName(order.getMarketplaceAccount()),
                openLine.getItemName(),
                null,
                truncate(detail(shortages)),
                order.getOrderedAt(),
                null);
    }

    /** 「생수 2개 · 컵 1개」 — per product (id ascending), the summed short units of this order. */
    private String detail(List<MasterUnitShortage> shortages) {
        Map<Long, Product> products = new TreeMap<>();
        Map<Long, Integer> units = new TreeMap<>();
        for (MasterUnitShortage shortage : shortages) {
            Product product = shortage.getProduct();
            products.putIfAbsent(product.getId(), product);
            units.merge(product.getId(), shortage.getShortUnits(), Integer::sum);
        }
        return units.entrySet().stream()
                .map(entry -> products.get(entry.getKey()).getProductName() + " " + entry.getValue() + "개")
                .collect(Collectors.joining(" · "));
    }

    private String sellerName(MarketplaceAccount account) {
        if (account == null) {
            return null;
        }
        Seller seller = account.getSeller();
        return (seller != null) ? seller.getSellerName() : null;
    }

    private String truncate(String value) {
        return (value.length() <= DETAIL_MAX_LENGTH) ? value : value.substring(0, DETAIL_MAX_LENGTH);
    }
}
