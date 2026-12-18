package com.pms.service.masterstock;

import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.repository.OrderLineRepository;
import com.pms.service.stock.OrderLineExpander;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Order hooks of the product stock (FEATURE_2612_13 / D38): a new order line and a cancel quantity change recompute the stocks of the line's products through {@link ProductStockSync} (not a human save — R7).
 */
@Component
@RequiredArgsConstructor
public class MasterUnitStockAdjuster {

    private final OrderLineExpander orderLineExpander;
    private final OrderLineRepository orderLineRepository;
    private final ProductStockSync productStockSync;

    /** A new order line: the stocks of its products are recomputed. */
    @Transactional
    public void onLineCreated(OrderLine saved) {
        Set<Long> productIds = productIdsOf(saved);
        if (productIds.isEmpty()) {
            return;
        }
        productStockSync.recompute(productIds, false);
    }

    /**
     * A cancel quantity changed. The status and the cancel quantity before the save come as arguments — the saved
     * entity already carries the new values (D40 · D43). After shipping a cancel changes nothing.
     */
    @Transactional
    public void onCancelQtyChanged(Long orderLineId, OrderStatus statusBefore, int cancelQtyBefore, int newCancelQty) {
        if (statusBefore != null && statusBefore.isTerminal()) {
            return;
        }
        int diff = newCancelQty - cancelQtyBefore;
        if (diff == 0) {
            return;
        }
        OrderLine line = orderLineRepository.findById(orderLineId).orElse(null);
        if (line == null) {
            return;
        }
        Set<Long> productIds = productIdsOf(line);
        if (productIds.isEmpty()) {
            return;
        }
        productStockSync.recompute(productIds, false);
    }

    /** The products the line expands to; a failed expansion = none. */
    private Set<Long> productIdsOf(OrderLine line) {
        OrderLineExpander.LineExpansion expansion =
                orderLineExpander.expand(List.of(line), l -> 1).get(line.getId());
        Set<Long> productIds = new LinkedHashSet<>();
        if (expansion == null || expansion.failed()) {
            return productIds;
        }
        expansion.products().forEach(product -> productIds.add(product.productId()));
        return productIds;
    }
}
