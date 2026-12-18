package com.pms.service.masterstock;

import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.repository.OrderLineRepository;
import com.pms.service.stock.OrderLineExpander;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_13 / D38 · R7: a new order line and a cancel recompute the line's products (not a human save). */
@ExtendWith(MockitoExtension.class)
class MasterUnitStockAdjusterTest {

    @Mock private OrderLineExpander orderLineExpander;
    @Mock private OrderLineRepository orderLineRepository;
    @Mock private ProductStockSync productStockSync;
    @InjectMocks private MasterUnitStockAdjuster adjuster;

    private void expandsTo(OrderLine line, Long... productIds) {
        List<OrderLineExpander.ExpandedProduct> products = java.util.Arrays.stream(productIds)
                .map(id -> new OrderLineExpander.ExpandedProduct(id, "p" + id, 1, null))
                .toList();
        given(orderLineExpander.expand(any(), any())).willReturn(Map.of(line.getId(),
                new OrderLineExpander.LineExpansion(line.getId(), products, null, 100L)));
    }

    @SuppressWarnings("unchecked")
    private Collection<Long> capturedProducts() {
        org.mockito.ArgumentCaptor<Collection<Long>> captor = org.mockito.ArgumentCaptor.forClass(Collection.class);
        verify(productStockSync).recompute(captor.capture(), eq(false));
        return captor.getValue();
    }

    @Test
    void testLineCreatedRecomputesLineProducts() {
        OrderLine line = OrderLine.builder().id(7L).status(OrderStatus.PAID).orderQty(1).cancelQty(0).build();
        expandsTo(line, 10L, 20L);

        adjuster.onLineCreated(line);

        assertThat(capturedProducts()).containsExactlyInAnyOrder(10L, 20L);
    }

    @Test
    void testLineCreatedSkipsUnmappedLine() {
        OrderLine line = OrderLine.builder().id(7L).status(OrderStatus.PAID).orderQty(1).cancelQty(0).build();
        given(orderLineExpander.expand(any(), any())).willReturn(Map.of(7L, new OrderLineExpander.LineExpansion(7L,
                List.of(), OrderLineExpander.Failure.UNMAPPED_OPTION)));

        adjuster.onLineCreated(line);

        verify(productStockSync, never()).recompute(any(), anyBoolean());
    }

    @Test
    void testCancelAfterShippingDoesNothing() {
        adjuster.onCancelQtyChanged(1L, OrderStatus.SHIPPED, 0, 1);

        verify(productStockSync, never()).recompute(any(), anyBoolean());
    }

    @Test
    void testCancelRecomputesLineProducts() {
        OrderLine line = OrderLine.builder().id(1L).status(OrderStatus.PAID).orderQty(2).cancelQty(1).build();
        given(orderLineRepository.findById(1L)).willReturn(Optional.of(line));
        expandsTo(line, 10L);

        adjuster.onCancelQtyChanged(1L, OrderStatus.PAID, 0, 1);

        assertThat(capturedProducts()).containsExactly(10L);
    }
}
