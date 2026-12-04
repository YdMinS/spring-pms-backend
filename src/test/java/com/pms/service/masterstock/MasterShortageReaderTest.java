package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterUnitShortage;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.domain.Product;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterUnitShortageRepository;
import com.pms.service.stock.OrderLineExpander;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** FEATURE_2612_03 / R19 · D57: shipped (or fully cancelled) lines never count; reads stay narrowed to the masters. */
@ExtendWith(MockitoExtension.class)
class MasterShortageReaderTest {

    private static final List<OrderStatus> OPEN = List.of(OrderStatus.PAID, OrderStatus.PREPARING);

    @Mock private MasterUnitShortageRepository shortageRepository;
    @Mock private OrderLineExpander orderLineExpander;
    @Mock private MasterProductOptionRepository optionRepository;
    @InjectMocks private MasterShortageReader reader;

    private static OrderLine line(Long id, OrderStatus status, int orderQty, int cancelQty) {
        return OrderLine.builder().id(id).status(status).orderQty(orderQty).cancelQty(cancelQty).holdQty(0).build();
    }

    private static MasterUnitShortage shortage(OrderLine line, Long productId, int shortUnits) {
        return MasterUnitShortage.builder().orderLine(line)
                .product(Product.builder().id(productId).productName("물품" + productId).build())
                .shortUnits(shortUnits).build();
    }

    /** Each line expands to the master option given for it; options 100 → master 1, 200 → master 2. */
    private void givenExpansion(Map<Long, Long> masterOptionByLine) {
        given(orderLineExpander.expand(any(), any())).willAnswer(inv -> {
            Collection<OrderLine> lines = inv.getArgument(0);
            Map<Long, OrderLineExpander.LineExpansion> result = new LinkedHashMap<>();
            lines.forEach(l -> result.put(l.getId(),
                    new OrderLineExpander.LineExpansion(l.getId(), List.of(), null, masterOptionByLine.get(l.getId()))));
            return result;
        });
        given(optionRepository.findAllById(any())).willReturn(List.of(
                MasterProductOption.builder().id(100L).masterProduct(MasterProduct.builder().id(1L).build()).build(),
                MasterProductOption.builder().id(200L).masterProduct(MasterProduct.builder().id(2L).build()).build()));
    }

    @Test
    void testIsShippedTreatsFullCancelAsShipped() {
        assertThat(MasterShortageReader.isShipped(line(1L, OrderStatus.PAID, 2, 2))).isTrue();
        assertThat(MasterShortageReader.isShipped(line(2L, OrderStatus.PAID, 2, 1))).isFalse();
        assertThat(MasterShortageReader.isShipped(line(3L, OrderStatus.SHIPPED, 1, 0))).isTrue();
        assertThat(MasterShortageReader.isShipped(line(4L, null, 1, 0))).isFalse();
    }

    @Test
    void testUnshippedQueriesOpenStatusesAndDropsFullCancel() {
        OrderLine open = line(7L, OrderStatus.PAID, 2, 0);
        given(shortageRepository.findUnshippedWithLine(OPEN)).willReturn(List.of(
                shortage(open, 10L, 2), shortage(line(5L, OrderStatus.PAID, 2, 2), 10L, 4)));

        List<MasterUnitShortage> rows = reader.unshipped();

        assertThat(rows).extracting(s -> s.getOrderLine().getId()).containsExactly(7L);
        verify(shortageRepository).findUnshippedWithLine(OPEN);
    }

    @Test
    void testShortUnitsByMasterSumsUnshippedOnly() {
        given(shortageRepository.findUnshippedByMasterIds(OPEN, List.of(1L))).willReturn(List.of(
                shortage(line(7L, OrderStatus.PAID, 2, 0), 10L, 2),
                shortage(line(8L, OrderStatus.PAID, 1, 0), 10L, 1),
                shortage(line(5L, OrderStatus.PAID, 2, 2), 10L, 4),
                shortage(line(9L, OrderStatus.PAID, 1, 0), 20L, 1)));
        given(shortageRepository.findUnshippedWithoutListingOption(OPEN)).willReturn(List.of(
                shortage(line(11L, OrderStatus.PAID, 1, 0), 10L, 1)));
        givenExpansion(Map.of(7L, 100L, 8L, 100L, 5L, 100L, 9L, 100L, 11L, 100L));

        Map<Long, Map<Long, Integer>> result = reader.shortUnitsByMaster(List.of(1L));

        assertThat(result).isEqualTo(Map.of(1L, Map.of(10L, 4, 20L, 1)));
    }

    @Test
    void testShortUnitsByMasterSkipsOtherMasters() {
        given(shortageRepository.findUnshippedByMasterIds(OPEN, List.of(1L))).willReturn(List.of());
        given(shortageRepository.findUnshippedWithoutListingOption(OPEN)).willReturn(List.of(
                shortage(line(7L, OrderStatus.PAID, 2, 0), 10L, 2)));
        givenExpansion(Map.of(7L, 200L));

        assertThat(reader.shortUnitsByMaster(List.of(1L))).isEmpty();
    }

    @Test
    void testShortUnitsByMasterEmptyIdsReadsNothing() {
        assertThat(reader.shortUnitsByMaster(List.of())).isEmpty();
        verifyNoInteractions(shortageRepository);
    }

    @Test
    void testRowsOfMasterIncludesShippedLines() {
        MasterUnitShortage open = shortage(line(7L, OrderStatus.PAID, 2, 0), 10L, 2);
        MasterUnitShortage shipped = shortage(line(6L, OrderStatus.SHIPPED, 5, 0), 10L, 5);
        MasterUnitShortage otherMaster = shortage(line(12L, OrderStatus.PAID, 1, 0), 10L, 1);
        given(shortageRepository.findByProductIdIn(Set.of(10L))).willReturn(List.of(open, shipped, otherMaster));
        givenExpansion(Map.of(7L, 100L, 6L, 100L, 12L, 200L));

        assertThat(reader.rowsOfMaster(1L, Set.of(10L))).containsExactly(open, shipped);
    }
}
