package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterUnitShortage;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.domain.Product;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterUnitShortageRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.service.stock.OrderLineExpander;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToIntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_03 / PLAN §3-6 · §3-11: unit stock and shortage records moved by orders and the ledger. */
@ExtendWith(MockitoExtension.class)
class MasterUnitStockAdjusterTest {

    @Mock private OrderLineExpander orderLineExpander;
    @Mock private OrderLineRepository orderLineRepository;
    @Mock private MasterProductOptionRepository optionRepository;
    @Mock private MasterProductComponentRepository componentRepository;
    @Mock private MasterUnitShortageRepository shortageRepository;
    @Mock private MasterShortageReader masterShortageReader;
    @Mock private MasterStockRecalculator masterStockRecalculator;
    @InjectMocks private MasterUnitStockAdjuster adjuster;

    private MasterProduct master;
    private List<MasterProductComponent> components;
    private final Map<Long, OrderLine> linesById = new HashMap<>();
    private List<OrderLine> candidateLines = List.of();
    private List<OrderLine> unlinkedLines = List.of();
    private List<MasterUnitShortage> records = List.of();
    /** Units of product 10 per order unit (common Given = 2, shortage tests = 1). */
    private int perUnit = 2;

    @BeforeEach
    void setUp() {
        master = MasterProduct.builder().id(1L).stockMode(MasterStockMode.ACTUAL).build();
        components = List.of(component(10L, 10));
        linesById.put(7L, line(7L, OrderStatus.PAID, 3, 0, null));

        lenient().when(orderLineRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(linesById.get(inv.<Long>getArgument(0))));
        lenient().when(optionRepository.findById(100L)).thenAnswer(inv -> Optional.of(
                MasterProductOption.builder().id(100L).masterProduct(master).build()));
        lenient().when(masterShortageReader.masterIdByLine(any())).thenAnswer(inv -> {
            Collection<OrderLine> lines = inv.getArgument(0);
            Map<Long, Long> result = new LinkedHashMap<>();
            lines.forEach(l -> result.put(l.getId(), 1L));
            return result;
        });
        lenient().when(masterStockRecalculator.lockComponents(1L)).thenAnswer(inv -> components);
        lenient().when(masterStockRecalculator.recalculate(1L)).thenReturn(Map.of());
        lenient().when(orderLineRepository.findUnshippedForMasterProduct(any(), eq(1L), eq(10L)))
                .thenAnswer(inv -> candidateLines);
        lenient().when(orderLineRepository.findUnshippedUnlinkedWithOrder(any())).thenAnswer(inv -> unlinkedLines);
        lenient().when(shortageRepository.findByProductIdAndOrderLineIdIn(any(), any())).thenAnswer(inv -> {
            Long productId = inv.getArgument(0);
            Collection<Long> ids = inv.getArgument(1);
            return records.stream()
                    .filter(r -> r.getProduct().getId().equals(productId) && ids.contains(r.getOrderLine().getId()))
                    .toList();
        });
        lenient().when(orderLineExpander.expand(any(), any())).thenAnswer(inv -> {
            Collection<OrderLine> lines = inv.getArgument(0);
            ToIntFunction<OrderLine> unitCount = inv.getArgument(1);
            Map<Long, OrderLineExpander.LineExpansion> result = new LinkedHashMap<>();
            for (OrderLine l : lines) {
                result.put(l.getId(), new OrderLineExpander.LineExpansion(l.getId(),
                        List.of(new OrderLineExpander.ExpandedProduct(10L, "생수",
                                perUnit * unitCount.applyAsInt(l), null)), null, 100L));
            }
            return result;
        });
    }

    // ── fixtures ────────────────────────────────────────────────────────────

    private MasterProductComponent component(Long productId, Integer unitStock) {
        return MasterProductComponent.builder().id(productId * 10).masterProduct(master)
                .product(Product.builder().id(productId).build()).unitStock(unitStock).build();
    }

    private static OrderLine line(Long id, OrderStatus status, int orderQty, int cancelQty, LocalDateTime orderedAt) {
        return OrderLine.builder().id(id).status(status).orderQty(orderQty).cancelQty(cancelQty).holdQty(0)
                .order(Order.builder().id(id * 100).orderedAt(orderedAt).build()).build();
    }

    private static LocalDateTime at(int hour) {
        return LocalDateTime.of(2026, 12, 5, hour, 0);
    }

    private static MasterUnitShortage record(OrderLine line, int shortUnits) {
        return MasterUnitShortage.builder().orderLine(line).product(Product.builder().id(10L).build())
                .shortUnits(shortUnits).build();
    }

    private void shortageMode(int unitStock) {
        perUnit = 1;
        components = List.of(component(10L, unitStock));
    }

    private List<MasterProductComponent> savedComponents() {
        ArgumentCaptor<MasterProductComponent> captor = ArgumentCaptor.forClass(MasterProductComponent.class);
        verify(componentRepository, atLeast(0)).save(captor.capture());
        return captor.getAllValues();
    }

    private Integer savedUnitStock(Long productId) {
        List<MasterProductComponent> saved = savedComponents().stream()
                .filter(c -> c.getProduct().getId().equals(productId)).toList();
        return saved.isEmpty() ? null : saved.get(saved.size() - 1).getUnitStock();
    }

    private List<MasterUnitShortage> savedShortages() {
        ArgumentCaptor<MasterUnitShortage> captor = ArgumentCaptor.forClass(MasterUnitShortage.class);
        verify(shortageRepository, atLeast(0)).save(captor.capture());
        return captor.getAllValues();
    }

    // ── §3 first table ──────────────────────────────────────────────────────

    @Test
    void testLineCreatedBeforeShippingSubtractsRemainingQuantity() {
        OrderLine line7 = line(7L, OrderStatus.PAID, 3, 1, at(10));

        adjuster.onLineCreated(line7);

        assertThat(savedUnitStock(10L)).isEqualTo(6);
        verify(masterStockRecalculator, times(1)).recalculate(1L);
        verify(masterStockRecalculator, times(1)).pushAfterCommit(any());
    }

    @Test
    void testLineCreatedAfterShippingSubtractsOrderQuantity() {
        adjuster.onLineCreated(line(7L, OrderStatus.SHIPPED, 3, 1, at(10)));

        assertThat(savedUnitStock(10L)).isEqualTo(4);
    }

    @Test
    void testCancelIncreaseBeforeShippingAddsBack() {
        adjuster.onCancelQtyChanged(7L, OrderStatus.PREPARING, 0, 2);

        assertThat(savedUnitStock(10L)).isEqualTo(14);
    }

    @Test
    void testCancelDecreaseBeforeShippingSubtracts() {
        adjuster.onCancelQtyChanged(7L, OrderStatus.PAID, 2, 1);

        assertThat(savedUnitStock(10L)).isEqualTo(8);
    }

    @Test
    void testCancelChangeAfterShippingChangesNothing() {
        adjuster.onCancelQtyChanged(7L, OrderStatus.DELIVERED, 0, 2);

        verify(orderLineRepository, never()).findById(any());
        verify(orderLineExpander, never()).expand(any(), any());
        verify(componentRepository, never()).save(any());
    }

    @Test
    void testCancelUsesArgumentsNotReloadedLine() {
        linesById.put(7L, line(7L, OrderStatus.PREPARING, 3, 2, at(10)));

        adjuster.onCancelQtyChanged(7L, OrderStatus.PAID, 0, 2);

        assertThat(savedUnitStock(10L)).isEqualTo(14);
    }

    @Test
    void testUnitStockStopsAtZero() {
        components = List.of(component(10L, 5));

        adjuster.onLineCreated(line(7L, OrderStatus.PAID, 6, 0, at(10)));

        assertThat(savedUnitStock(10L)).isEqualTo(0);
        assertThat(savedComponents()).noneMatch(c -> c.getUnitStock() < 0);
    }

    @Test
    void testAlwaysStockedMasterIsSkipped() {
        master = master.toBuilder().stockMode(MasterStockMode.ALWAYS_STOCKED).build();

        adjuster.onLineCreated(line(7L, OrderStatus.PAID, 3, 1, at(10)));

        verify(componentRepository, never()).save(any());
        verify(masterStockRecalculator, never()).recalculate(any());
    }

    @Test
    void testUnmappedLineIsSkipped() {
        doReturn(Map.of(7L, new OrderLineExpander.LineExpansion(
                7L, List.of(), OrderLineExpander.Failure.UNMAPPED_OPTION)))
                .when(orderLineExpander).expand(any(), any());

        adjuster.onLineCreated(line(7L, OrderStatus.PAID, 3, 1, at(10)));

        verify(componentRepository, never()).save(any());
    }

    @Test
    void testReturnInAddsToThatProductOnly() {
        components = List.of(component(10L, 10), component(20L, 5));

        adjuster.onClaimStockRecorded(linesById.get(7L), 10L, 3);

        assertThat(savedUnitStock(10L)).isEqualTo(13);
        assertThat(savedUnitStock(20L)).isNull();
    }

    @Test
    void testExchangeShipSubtracts() {
        components = List.of(component(10L, 10), component(20L, 5));

        adjuster.onClaimStockRecorded(linesById.get(7L), 10L, -2);

        assertThat(savedUnitStock(10L)).isEqualTo(8);
    }

    @Test
    void testClaimProductNotInMasterChangesNothing() {
        components = List.of(component(10L, 10), component(20L, 5));

        adjuster.onClaimStockRecorded(linesById.get(7L), 99L, 3);

        verify(componentRepository, never()).save(any());
    }

    @Test
    void testClaimWithoutOrderLineChangesNothing() {
        adjuster.onClaimStockRecorded(null, 10L, 3);

        verify(orderLineExpander, never()).expand(any(), any());
    }

    @Test
    void testLockIsTakenBeforeReadingUnitStock() {
        adjuster.onLineCreated(line(7L, OrderStatus.PAID, 3, 1, at(10)));

        InOrder order = inOrder(masterStockRecalculator, shortageRepository, componentRepository);
        order.verify(masterStockRecalculator).lockComponents(1L);
        order.verify(shortageRepository).findByProductIdAndOrderLineIdIn(any(), any());
        order.verify(componentRepository).save(any());
        order.verify(masterStockRecalculator).recalculate(1L);
    }

    @Test
    void testAlwaysStockedMasterTakesNoLock() {
        master = master.toBuilder().stockMode(MasterStockMode.ALWAYS_STOCKED).build();

        adjuster.onLineCreated(line(7L, OrderStatus.PAID, 3, 1, at(10)));

        verify(masterStockRecalculator, never()).lockComponents(any());
        verify(orderLineRepository, never()).findUnshippedForMasterProduct(any(), any(), any());
    }

    @Test
    void testUnmappedMasterOptionIsSkipped() {
        doReturn(Map.of(7L, new OrderLineExpander.LineExpansion(
                7L, List.of(new OrderLineExpander.ExpandedProduct(10L, "생수", 4, null)), null, null)))
                .when(orderLineExpander).expand(any(), any());

        adjuster.onLineCreated(line(7L, OrderStatus.PAID, 3, 1, at(10)));

        verify(optionRepository, never()).findById(any());
        verify(masterStockRecalculator, never()).lockComponents(any());
    }

    // ── shortage (§3 second table) ──────────────────────────────────────────

    @Test
    void testShortageAttachesToLatestOrder() {
        shortageMode(1);
        candidateLines = List.of(line(7L, OrderStatus.PAID, 1, 0, at(10)));

        adjuster.onLineCreated(line(8L, OrderStatus.PAID, 2, 0, at(9)));

        assertThat(savedUnitStock(10L)).isEqualTo(0);
        assertThat(savedShortages()).extracting(s -> s.getOrderLine().getId(), MasterUnitShortage::getShortUnits)
                .containsExactly(tuple(7L, 1));
    }

    @Test
    void testReturnedUnitsFillShortageFirst() {
        shortageMode(0);
        OrderLine line7 = line(7L, OrderStatus.PAID, 2, 0, at(10));
        candidateLines = List.of(line7);
        MasterUnitShortage existing = record(line7, 2);
        records = List.of(existing);

        adjuster.onClaimStockRecorded(line(9L, OrderStatus.DELIVERED, 3, 0, at(8)), 10L, 3);

        assertThat(savedUnitStock(10L)).isEqualTo(1);
        verify(shortageRepository).deleteAll(List.of(existing));
        assertThat(savedShortages()).isEmpty();
    }

    @Test
    void testCancelOfShortLineFillsItsOwnShortage() {
        shortageMode(0);
        OrderLine line7 = line(7L, OrderStatus.PAID, 2, 2, at(10));
        linesById.put(7L, line7);
        MasterUnitShortage existing = record(line7, 1);
        records = List.of(existing);

        adjuster.onCancelQtyChanged(7L, OrderStatus.PAID, 0, 2);

        assertThat(savedUnitStock(10L)).isEqualTo(1);
        verify(shortageRepository).deleteAll(List.of(existing));
        assertThat(savedShortages()).isEmpty();
    }

    @Test
    void testFillKeepsRestOnLatestOrder() {
        shortageMode(0);
        OrderLine line7 = line(7L, OrderStatus.PAID, 3, 0, at(10));
        candidateLines = List.of(line7, line(8L, OrderStatus.PAID, 5, 0, at(9)));
        records = List.of(record(line7, 3));
        linesById.put(8L, line(8L, OrderStatus.PAID, 5, 1, at(9)));

        adjuster.onCancelQtyChanged(8L, OrderStatus.PAID, 0, 1);

        verify(componentRepository, never()).save(any());
        assertThat(savedShortages()).extracting(s -> s.getOrderLine().getId(), MasterUnitShortage::getShortUnits)
                .containsExactly(tuple(7L, 2));
    }

    @Test
    void testShippedLineShortageIsNeitherCountedNorMoved() {
        shortageMode(0);
        OrderLine line6 = line(6L, OrderStatus.SHIPPED, 1, 0, at(11));
        candidateLines = List.of(line(7L, OrderStatus.PAID, 4, 0, at(10)));
        records = List.of(record(line6, 1));

        adjuster.onLineCreated(line(8L, OrderStatus.PAID, 2, 0, at(9)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(shortageRepository, atLeastOnce())
                .findByProductIdAndOrderLineIdIn(eq(10L), ids.capture());
        ids.getAllValues().forEach(value -> assertThat(value).doesNotContain(6L));
        assertThat(savedShortages()).extracting(s -> s.getOrderLine().getId(), MasterUnitShortage::getShortUnits)
                .containsExactly(tuple(7L, 2));
    }

    @Test
    void testReattachCapsEachLine() {
        shortageMode(0);
        candidateLines = List.of(line(7L, OrderStatus.PAID, 1, 0, at(10)), line(8L, OrderStatus.PAID, 5, 0, at(9)));

        adjuster.onLineCreated(line(9L, OrderStatus.PAID, 3, 0, at(8)));

        assertThat(savedShortages()).extracting(s -> s.getOrderLine().getId(), MasterUnitShortage::getShortUnits)
                .containsExactly(tuple(7L, 1), tuple(8L, 2));
    }

    @Test
    void testUnlinkedLineIsCandidateThroughExpander() {
        shortageMode(0);
        OrderLine line7 = line(7L, OrderStatus.PAID, 2, 0, at(10));
        unlinkedLines = List.of(line7);

        adjuster.onLineCreated(line(8L, OrderStatus.PAID, 1, 0, at(9)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<OrderLine>> passed = ArgumentCaptor.forClass(Collection.class);
        verify(masterShortageReader).masterIdByLine(passed.capture());
        assertThat(passed.getValue()).containsExactly(line7);
        assertThat(savedShortages()).extracting(s -> s.getOrderLine().getId(), MasterUnitShortage::getShortUnits)
                .containsExactly(tuple(7L, 1));
    }

    @Test
    void testUnlinkedLineOfOtherMasterIsNotCandidate() {
        shortageMode(0);
        unlinkedLines = List.of(line(7L, OrderStatus.PAID, 2, 0, at(10)));
        doReturn(Map.of(7L, 2L)).when(masterShortageReader).masterIdByLine(any());

        adjuster.onLineCreated(line(8L, OrderStatus.PAID, 1, 0, at(9)));

        assertThat(savedShortages()).isEmpty();
        verify(componentRepository, never()).save(any());
        assertThat(components.get(0).getUnitStock()).isEqualTo(0);
    }

    @Test
    void testNullOrderedAtGoesLast() {
        shortageMode(0);
        candidateLines = new ArrayList<>(List.of(
                line(7L, OrderStatus.PAID, 5, 0, null), line(8L, OrderStatus.PAID, 5, 0, at(9))));

        adjuster.onLineCreated(line(9L, OrderStatus.PAID, 1, 0, at(8)));

        assertThat(savedShortages()).extracting(s -> s.getOrderLine().getId(), MasterUnitShortage::getShortUnits)
                .containsExactly(tuple(8L, 1));
    }
}
