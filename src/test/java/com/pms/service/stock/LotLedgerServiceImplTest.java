package com.pms.service.stock;

import com.pms.common.TestJpaConfig;
import com.pms.domain.ClaimStatus;
import com.pms.domain.ClaimType;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Order;
import com.pms.domain.OrderClaim;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.domain.Platform;
import com.pms.domain.Product;
import com.pms.domain.PurchaseRecord;
import com.pms.domain.Seller;
import com.pms.domain.SellerDebt;
import com.pms.domain.StockAllocation;
import com.pms.domain.StockLocation;
import com.pms.domain.StockMovement;
import com.pms.domain.StockMovementType;
import com.pms.domain.StockReason;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.repository.LotShareUsageRepository;
import com.pms.repository.SellerDebtRepository;
import com.pms.repository.StockAllocationRepository;
import com.pms.security.crypto.AesAttributeConverter;
import com.pms.service.PurchaseSettingService;
import com.pms.service.cost.CostBasisResolver;
import com.pms.service.sales.SalesStatsService;
import org.junit.jupiter.api.BeforeEach;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.BDDMockito.given;

/**
 * LotLedgerServiceImpl on a real ledger (FEATURE_2610_19 D32 ~ D34 · D48 · D50 · D124 · D130 ~ D132 · D136 ·
 * D137 · D139 · D149). The rules live in the order of the rows, so they are checked on H2, not with mocks.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import({TestJpaConfig.class, AesAttributeConverter.class, LotLedgerServiceImpl.class})
class LotLedgerServiceImplTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 3);

    @Autowired private LotLedgerService lotLedgerService;
    @Autowired private SellerDebtRepository sellerDebtRepository;
    @Autowired private LotShareUsageRepository lotShareUsageRepository;
    @Autowired private TestEntityManager em;
    @MockBean private PurchaseSettingService purchaseSettingService;
    @MockBean private SalesStatsService salesStatsService;
    @MockBean private OrderLineExpander orderLineExpander;
    @MockBean private CostBasisResolver costBasisResolver;
    @Autowired private StockAllocationRepository stockAllocationRepository;

    private Seller sellerA;
    private Seller sellerB;
    private MarketplaceAccount accountA;
    private Product product;

    @BeforeEach
    void setUp() {
        given(purchaseSettingService.isStockLinked()).willReturn(true);
        given(purchaseSettingService.stockLinkedAt()).willReturn(LocalDateTime.of(2026, 1, 1, 0, 0));
        given(salesStatsService.summary(any(), any(), any(), anyBoolean())).willReturn(List.of());
        sellerA = em.persist(Seller.builder().sellerName("A상사").businessRegistration("111-11-11111").build());
        sellerB = em.persist(Seller.builder().sellerName("B상사").businessRegistration("222-22-22222").build());
        accountA = MarketplaceAccountFixture.coupangAccount(em, sellerA);
        product = em.persist(Product.builder().productName("양말").price(new BigDecimal("1000")).build());
    }

    /** D32 · D33: the order seller's own lots go first, oldest first; no debt. */
    @Test
    void allocateOutbound_ownLotsFirstOldestFirst() {
        StockMovement older = lot(sellerA, 2, "900", DAY.minusDays(2));
        StockMovement newer = lot(sellerA, 5, "800", DAY.minusDays(1));
        lot(sellerB, 5, "2000", DAY.minusDays(3));

        List<LotSlice> slices = lotLedgerService.allocateOutbound(product, sellerA, 3, DAY);

        assertThat(slices).extracting(s -> s.source().getId(), LotSlice::quantity)
                .containsExactly(tuple(older.getId(), 2), tuple(newer.getId(), 1));
    }

    /** D34 · D48 ① ③ · D124: own goods first, then the dearest of the others, then a row without a lot. */
    @Test
    void allocateOutbound_borrowsDearestThenNoLot() {
        StockMovement own = lot(sellerA, 1, "900", DAY.minusDays(2));
        lot(sellerB, 1, "1500", DAY.minusDays(3));
        StockMovement dear = lot(sellerB, 1, "2000", DAY.minusDays(1));

        List<LotSlice> slices = lotLedgerService.allocateOutbound(product, sellerA, 3, DAY);

        assertThat(slices).hasSize(3);
        assertThat(slices.get(0).source().getId()).isEqualTo(own.getId());
        assertThat(slices.get(1).source().getId()).isEqualTo(dear.getId());
        assertThat(slices.get(1).seller().getId()).isEqualTo(sellerB.getId());
        assertThat(slices.get(2).source().getId()).isNotNull();
        assertThat(lotLedgerService.allocateOutbound(product, sellerA, 4, DAY).get(3).source()).isNull();
    }

    /** D33 · D49 · D137 · D136: a borrowed lot without a price takes the lender's dearest priced lot left, else 「미기입」. */
    @Test
    void afterOutbound_writesDebtAndNotice() {
        StockMovement priced = lot(sellerB, 1, "1500", DAY.minusDays(3));
        StockMovement blank = lot(sellerB, 2, null, DAY.minusDays(2));
        StockMovement out1 = out(blank, sellerB, 1);

        Map<Long, List<String>> notices = lotLedgerService.afterOutbound(product.getId(), List.of(out1));

        assertThat(notices.get(out1.getId())).containsExactly("B상사 재고 1개 사용(채무 ₩1,500)");
        out(priced, sellerB, 1);
        StockMovement out3 = out(blank, sellerB, 1);
        Map<Long, List<String>> later = lotLedgerService.afterOutbound(product.getId(), List.of(out3));
        assertThat(later.get(out3.getId())).containsExactly("B상사 재고 1개 사용(채무 미기입)");
        assertThat(sellerDebtRepository.findAll()).extracting(SellerDebt::getAmount)
                .containsExactlyInAnyOrder(new BigDecimal("1500.00"), new BigDecimal("1500.00"), null);
    }

    /** D130 · D131 · D132: an assigned share of an undecided lot belongs to its owner; the other owner's part is a debt. */
    @Test
    void resplit_splitsUndecidedLotOverShares() {
        StockMovement undecided = undecidedLot(4, "1000");
        StockMovement out1 = out(undecided, null, 3);
        share(undecided, sellerA, 1, "1000");
        share(undecided, sellerB, 2, "1200");

        lotLedgerService.resplit(undecided);
        lotLedgerService.rebuildDebts(product.getId());

        assertThat(lotShareUsageRepository.findByOutMovementIdIn(List.of(out1.getId())))
                .extracting(u -> u.getShareRecord() == null ? null : u.getShareRecord().getSeller().getSellerName(),
                        u -> u.getQuantity())
                .containsExactly(tuple("A상사", 1), tuple("B상사", 2));
        assertThat(sellerDebtRepository.findAll()).singleElement().satisfies(d -> {
            assertThat(d.getLender().getId()).isEqualTo(sellerB.getId());
            assertThat(d.getQuantity()).isEqualTo(2);
            assertThat(d.getAmount()).isEqualByComparingTo("2400");
        });
    }

    /** D131 · D116 ①: the undecided part is compared by price with the other owners' shares — dearer goes first. */
    @Test
    void resplit_undecidedPartDearerThanOtherShareGoesFirst() {
        StockMovement undecided = undecidedLot(4, "1000");
        share(undecided, sellerB, 1, "800");
        StockMovement out1 = out(undecided, null, 2);

        lotLedgerService.resplit(undecided);
        lotLedgerService.rebuildDebts(product.getId());

        assertThat(lotShareUsageRepository.findByOutMovementIdIn(List.of(out1.getId())))
                .extracting(u -> u.getShareRecord() == null ? null : u.getShareRecord().getSeller().getSellerName(),
                        u -> u.getQuantity())
                .containsExactly(tuple(null, 2));
        assertThat(sellerDebtRepository.findAll()).isEmpty();
    }

    /** D50 · D116 ③ · D131: a disposal uses its seller's own lots only — never an undecided lot. */
    @Test
    void allocateOwn_skipsUndecidedLots() {
        StockMovement undecided = undecidedLot(3, "1000");
        share(undecided, sellerA, 3, "1000");

        List<LotSlice> slices = lotLedgerService.allocateOwn(product, sellerA, 2);

        assertThat(slices).singleElement().satisfies(s -> {
            assertThat(s.source()).isNull();
            assertThat(s.quantity()).isEqualTo(2);
        });
    }

    /** D139 ② ③: a return goes back into the order seller's own lot; a borrowed piece becomes a new lot at the debt price. */
    @Test
    void allocateReturn_ownBackIntoLotBorrowedAsNewLot() {
        StockMovement own = lot(sellerA, 1, "900", DAY.minusDays(2));
        StockMovement borrowed = lot(sellerB, 1, "2000", DAY.minusDays(3));
        OrderLine line = orderLine();
        StockMovement outOwn = out(own, sellerA, 1, line);
        StockMovement outBorrowed = out(borrowed, sellerB, 1, line);
        lotLedgerService.afterOutbound(product.getId(), List.of(outOwn, outBorrowed));

        List<LotSlice> slices = lotLedgerService.allocateReturn(line, product, sellerA, 2);

        assertThat(slices).hasSize(2);
        assertThat(slices.get(0).source()).isNull();                          // dearest lot first = B's 2,000
        assertThat(slices.get(0).unitPrice()).isEqualByComparingTo("2000");
        assertThat(slices.get(1).source().getId()).isEqualTo(own.getId());
    }

    /** D139 ① ⑦: a piece shipped without a lot comes after every lot piece — a partial return refills the lot first. */
    @Test
    void allocateReturn_noLotPieceComesLast() {
        StockMovement own = lot(sellerA, 1, "900", DAY.minusDays(2));
        OrderLine line = orderLine();
        StockMovement fromLot = out(own, sellerA, 1, line);
        StockMovement noLot = out(null, sellerA, 1, line);
        lotLedgerService.afterOutbound(product.getId(), List.of(fromLot, noLot));

        List<LotSlice> slices = lotLedgerService.allocateReturn(line, product, sellerA, 1);

        assertThat(slices).singleElement().satisfies(s -> assertThat(s.source().getId()).isEqualTo(own.getId()));
    }

    /** D149: a new owner of a lot takes the rows that used it; the debt is rewritten. */
    @Test
    void moveOwner_movesUsersAndRewritesDebt() {
        StockMovement lot = lot(sellerB, 2, "1500", DAY.minusDays(1));
        StockMovement used = out(lot, sellerB, 1);
        lotLedgerService.rebuildDebts(product.getId());
        assertThat(sellerDebtRepository.findAll()).hasSize(1);

        lotLedgerService.moveOwner(List.of(lot), List.of(), sellerA);
        em.flush();
        em.clear();

        assertThat(em.find(StockMovement.class, used.getId()).getSeller().getId()).isEqualTo(sellerA.getId());
        assertThat(sellerDebtRepository.findAll()).isEmpty();
    }

    /** D65: stock link off — one slice, no lot. */
    @Test
    void allocateOutbound_stockLinkOff_noLot() {
        given(purchaseSettingService.isStockLinked()).willReturn(false);
        lot(sellerA, 5, "900", DAY.minusDays(1));

        assertThat(lotLedgerService.allocateOutbound(product, sellerA, 2, DAY)).singleElement()
                .satisfies(s -> assertThat(s.source()).isNull());
    }

    // --- rebuild (FEATURE_2612_06) ---

    /** D26 ④: the order seller's own lots oldest first, one outbound row with one piece per lot. */
    @Test
    void rebuild_outTakesOwnLotsOldestFirstInOneRow() {
        StockMovement older = lot(sellerA, 2, "900", DAY.minusDays(2));
        StockMovement newer = lot(sellerA, 5, "800", DAY.minusDays(1));
        lot(sellerB, 5, "2000", DAY.minusDays(3));
        StockMovement out = outOn(DAY, 3, orderLine());

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out)).extracting(this::cell)
                .containsExactly(tuple(older.getId(), -2, "A상사", "900"), tuple(newer.getId(), -1, "A상사", "800"));
        assertThat(em.getEntityManager().createQuery(
                "select count(m) from StockMovement m where m.product.id = :id and m.movementType = :type", Long.class)
                .setParameter("id", product.getId()).setParameter("type", StockMovementType.STOCK_OUT)
                .getSingleResult()).isEqualTo(1L);
        assertThat(sellerDebtRepository.findAll()).isEmpty();
    }

    /** D26 ④ · D29: own first, then the dearest of the others; what nothing covers stays empty. */
    @Test
    void rebuild_borrowsDearestThenLeavesEmpty() {
        StockMovement own = lot(sellerA, 1, "900", DAY.minusDays(2));
        StockMovement cheaper = lot(sellerB, 1, "1500", DAY.minusDays(3));
        StockMovement dear = lot(sellerB, 1, "2000", DAY.minusDays(1));
        StockMovement out = outOn(DAY, 4, orderLine());

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out)).extracting(this::cell).containsExactly(
                tuple(own.getId(), -1, "A상사", "900"),
                tuple(dear.getId(), -1, "B상사", "2000"),
                tuple(cheaper.getId(), -1, "B상사", "1500"));
        assertThat(StockCorrections.emptyQuantity(out, List.of(), allocs(out))).isEqualTo(1);
        assertThat(sellerDebtRepository.findAll()).extracting(SellerDebt::getAmount)
                .containsExactlyInAnyOrder(new BigDecimal("2000.00"), new BigDecimal("1500.00"));
    }

    /** D26 · D29: a lot recorded after an outbound row is not used by it. */
    @Test
    void rebuild_laterLotIsNotUsedByEarlierOut() {
        StockMovement out1 = outOn(DAY, 2, orderLine());
        StockMovement lot = lot(sellerA, 3, "900", DAY.plusDays(1));
        StockMovement out2 = outOn(DAY.plusDays(2), 1, orderLine());

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out1)).isEmpty();
        assertThat(allocs(out2)).extracting(this::cell).containsExactly(tuple(lot.getId(), -1, "A상사", "900"));
    }

    /** D26 · R4: a correction row shrinks its lot; a later outbound row goes empty. */
    @Test
    void rebuild_intakeCorrectionShrinksLotLaterOutGoesEmpty() {
        StockMovement lot = lot(sellerA, 5, "900", DAY.minusDays(1));
        StockMovement out1 = outOn(DAY, 3, orderLine());
        StockMovement out2 = outOn(DAY, 2, orderLine());
        StockMovement correction = correction(lot, -2);

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out1)).extracting(this::cell).containsExactly(tuple(lot.getId(), -3, "A상사", "900"));
        assertThat(allocs(out2)).isEmpty();
        assertThat(allocs(correction)).isEmpty();
    }

    /** D33: a piece a person filled is set aside first and stays pinned. */
    @Test
    void rebuild_keepsPinnedFillFirst() {
        StockMovement lot = lot(sellerA, 2, "900", DAY.minusDays(1));
        StockMovement out1 = outOn(DAY, 2, orderLine());
        StockMovement out2 = outOn(DAY.minusDays(2), 1, orderLine());
        pin(out2, lot, 1);

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out2)).singleElement().satisfies(a -> {
            assertThat(cell(a)).isEqualTo(tuple(lot.getId(), -1, "A상사", "900"));
            assertThat(a.isPinned()).isTrue();
            assertThat(a.getFilledBy()).isEqualTo("admin@test.com");
        });
        assertThat(allocs(out1)).extracting(this::cell).containsExactly(tuple(lot.getId(), -1, "A상사", "900"));
        assertThat(StockCorrections.emptyQuantity(out1, List.of(), allocs(out1))).isEqualTo(1);
    }

    /** D33: a pinned piece shrinks to what its lot can still give. */
    @Test
    void rebuild_pinShrinksWhenLotShrinks() {
        StockMovement lot = lot(sellerA, 2, "900", DAY.minusDays(1));
        StockMovement out2 = outOn(DAY.minusDays(2), 2, orderLine());
        pin(out2, lot, 2);
        correction(lot, -1);

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out2)).singleElement().satisfies(a -> {
            assertThat(cell(a)).isEqualTo(tuple(lot.getId(), -1, "A상사", "900"));
            assertThat(a.isPinned()).isTrue();
        });
        assertThat(StockCorrections.emptyQuantity(out2, List.of(), allocs(out2))).isEqualTo(1);
    }

    /** D33 · 2610_19 D131: a pinned piece of an undecided lot is split over its shares. */
    @Test
    void rebuild_pinnedFillOnUndecidedLotSplitsOverShares() {
        StockMovement undecided = undecidedLot(3, "1000");
        share(undecided, sellerB, 2, "1200");
        StockMovement out = outOn(DAY.minusDays(2), 2, orderLine());
        pin(out, undecided, 2);

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out)).singleElement().satisfies(a -> {
            assertThat(cell(a)).isEqualTo(tuple(undecided.getId(), -2, "B상사", "1200"));
            assertThat(a.isPinned()).isTrue();
            assertThat(a.getShareRecord().getSeller().getSellerName()).isEqualTo("B상사");
        });
        assertThat(sellerDebtRepository.findAll()).singleElement().satisfies(d -> {
            assertThat(d.getLender().getId()).isEqualTo(sellerB.getId());
            assertThat(d.getQuantity()).isEqualTo(2);
            assertThat(d.getAmount()).isEqualByComparingTo("2400.00");
        });
    }

    /** D41 · 2610_19 D131 · D132: an undecided lot gives per share; the other owner's share is a debt. */
    @Test
    void rebuild_undecidedLotSplitsOverSharesAndOwes() {
        StockMovement undecided = undecidedLot(4, "1000");
        share(undecided, sellerA, 1, "1000");
        share(undecided, sellerB, 2, "1200");
        StockMovement out = outOn(DAY, 3, orderLine());

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out)).extracting(this::cell).containsExactly(
                tuple(undecided.getId(), -1, "A상사", "1000"),
                tuple(undecided.getId(), -2, "B상사", "1200"));
        assertThat(sellerDebtRepository.findAll()).singleElement().satisfies(d -> {
            assertThat(d.getLender().getId()).isEqualTo(sellerB.getId());
            assertThat(d.getQuantity()).isEqualTo(2);
            assertThat(d.getAmount()).isEqualByComparingTo("2400.00");
        });
        assertThat(lotShareUsageRepository.findAll()).isEmpty();
    }

    /** 2610_19 D116 ①: the undecided part dearer than another owner's share goes first — no debt. */
    @Test
    void rebuild_undecidedPartDearerThanOtherShareGoesFirst() {
        StockMovement undecided = undecidedLot(4, "1000");
        share(undecided, sellerB, 1, "800");
        StockMovement out = outOn(DAY, 2, orderLine());

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out)).extracting(this::cell).containsExactly(tuple(undecided.getId(), -2, null, "1000"));
        assertThat(sellerDebtRepository.findAll()).isEmpty();
    }

    /** D26 ⑤: a disposal uses its seller's decided lots only. */
    @Test
    void rebuild_disposalUsesOwnDecidedLotsOnly() {
        StockMovement undecided = undecidedLot(3, "1000");
        share(undecided, sellerA, 3, "1000");
        StockMovement own = lot(sellerA, 2, "900", DAY.minusDays(1));
        StockMovement d = disposal(sellerA, 2, DAY);

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(d)).extracting(this::cell).containsExactly(tuple(own.getId(), -2, "A상사", "900"));
    }

    /** D37: a return goes back into the own lot; a borrowed piece becomes a new lot of the order seller. */
    @Test
    void rebuild_returnBackIntoOwnLotBorrowedBecomesNewLot() {
        StockMovement own = lot(sellerA, 1, "900", DAY.minusDays(2));
        lot(sellerB, 1, "2000", DAY.minusDays(3));
        OrderLine line = orderLine();
        outOn(DAY, 2, line);
        StockMovement r = returnIn(line, 2, "1000", DAY.plusDays(1));

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(r)).extracting(this::cell).containsExactly(
                tuple(r.getId(), 1, "A상사", "2000"),
                tuple(own.getId(), 1, "A상사", "900"));
    }

    /** 2610_19 D136 ①: a borrowed lot without a price takes the lender's dearest priced piece left before. */
    @Test
    void rebuild_blankBorrowedLotTakesLenderDearestBefore() {
        StockMovement priced = lot(sellerB, 2, "1500", DAY.minusDays(3));
        StockMovement blank = lot(sellerB, 2, null, DAY.minusDays(2));
        StockMovement out = outOn(DAY, 3, orderLine());

        lotLedgerService.rebuild(product.getId());

        List<StockAllocation> pieces = allocs(out);
        assertThat(pieces).extracting(a -> a.getLotMovement().getId(), StockAllocation::getQuantity)
                .containsExactly(tuple(priced.getId(), -2), tuple(blank.getId(), -1));
        assertThat(pieces.get(0).getUnitPrice()).isEqualByComparingTo("1500");
        assertThat(pieces.get(1).getUnitPrice()).isNull();
        assertThat(pieces.get(1).getFallbackUnitPrice()).isEqualByComparingTo("1500");
        assertThat(sellerDebtRepository.findAll()).extracting(SellerDebt::getAmount)
                .containsExactlyInAnyOrder(new BigDecimal("3000.00"), new BigDecimal("1500.00"));
    }

    /** D41 · R19: the outbound row's seller becomes the order seller. */
    @Test
    void rebuild_outRowSellerBecomesOrderSeller() {
        StockMovement lot = lot(sellerB, 1, "1500", DAY.minusDays(1));
        StockMovement row = out(lot, sellerB, 1);

        lotLedgerService.rebuild(product.getId());
        em.flush();
        em.clear();

        assertThat(em.find(StockMovement.class, row.getId()).getSeller().getId()).isEqualTo(sellerA.getId());
    }

    /** R19 · R2: the outbound row and its correction rows take the order seller together. */
    @Test
    void rebuild_resellersOutboundAndItsCorrections() {
        StockMovement out = out(null, sellerB, 3, orderLine());
        StockMovement c = correction(out, -1);

        lotLedgerService.rebuild(product.getId());
        em.flush();
        em.clear();

        assertThat(em.find(StockMovement.class, out.getId()).getSeller().getId()).isEqualTo(sellerA.getId());
        assertThat(em.find(StockMovement.class, c.getId()).getSeller().getId()).isEqualTo(sellerA.getId());
    }

    /** R18: a row recorded before the stock link was turned on takes no lot. */
    @Test
    void rebuild_preLinkOutKeepsNoLot() {
        given(purchaseSettingService.stockLinkedAt()).willReturn(LocalDateTime.now().plusDays(1));
        lot(sellerA, 5, "900", DAY.minusDays(1));
        StockMovement out = outOn(DAY, 2, orderLine());

        lotLedgerService.rebuild(product.getId());

        assertThat(allocs(out)).isEmpty();
    }

    /** D32: stock link off — nothing is written. */
    @Test
    void rebuild_stockLinkOff_writesNothing() {
        given(purchaseSettingService.isStockLinked()).willReturn(false);
        lot(sellerA, 5, "900", DAY.minusDays(1));
        outOn(DAY, 2, orderLine());

        lotLedgerService.rebuild(product.getId());

        assertThat(stockAllocationRepository.count()).isZero();
    }

    // --- fixtures ---

    private StockMovement lot(Seller owner, int qty, String unitPrice, LocalDate movedOn) {
        return em.persist(StockMovement.builder()
                .product(product).seller(owner).movementType(StockMovementType.STOCK_IN).quantity(qty)
                .location(StockLocation.OWN).reason(StockReason.OPENING)
                .unitPrice(unitPrice == null ? null : new BigDecimal(unitPrice))
                .movedOn(movedOn).createdBy("admin@test.com").build());
    }

    private StockMovement undecidedLot(int qty, String unitPrice) {
        PurchaseRecord record = em.persist(PurchaseRecord.builder()
                .product(product).seller(null).purchasedOn(DAY).quantity(qty)
                .unitPrice(new BigDecimal(unitPrice)).reflectToBasePrice(false).stockLinked(true).build());
        return em.persist(StockMovement.builder()
                .product(product).seller(null).movementType(StockMovementType.STOCK_IN).quantity(qty)
                .location(StockLocation.OWN).reason(StockReason.PURCHASE).unitPrice(new BigDecimal(unitPrice))
                .purchaseRecord(record).movedOn(DAY).createdBy("admin@test.com").build());
    }

    private void share(StockMovement undecided, Seller owner, int qty, String unitPrice) {
        em.persist(PurchaseRecord.builder()
                .product(product).seller(owner).purchasedOn(DAY).quantity(qty)
                .unitPrice(new BigDecimal(unitPrice)).reflectToBasePrice(false).stockLinked(true)
                .sourceMovement(undecided).build());
        em.flush();
    }

    private StockMovement out(StockMovement source, Seller rowSeller, int qty) {
        return out(source, rowSeller, qty, orderLine());
    }

    private StockMovement out(StockMovement source, Seller rowSeller, int qty, OrderLine line) {
        StockMovement saved = em.persist(StockMovement.builder()
                .product(product).seller(rowSeller).movementType(StockMovementType.STOCK_OUT).quantity(-qty)
                .location(StockLocation.OWN).sourceMovement(source).orderLine(line)
                .movedOn(DAY).createdBy("admin@test.com").build());
        em.flush();
        return saved;
    }

    private StockMovement outOn(LocalDate movedOn, int qty, OrderLine line) {
        StockMovement saved = em.persist(StockMovement.builder()
                .product(product).seller(sellerA).movementType(StockMovementType.STOCK_OUT).quantity(-qty)
                .location(StockLocation.OWN).orderLine(line)
                .movedOn(movedOn).createdBy("admin@test.com").build());
        em.flush();
        return saved;
    }

    private StockMovement correction(StockMovement corrected, int qty) {
        StockMovement saved = em.persist(StockMovement.builder()
                .product(product).seller(corrected.getSeller()).movementType(StockMovementType.ADJUST).quantity(qty)
                .location(StockLocation.OWN).reason(StockReason.CORRECTION).correctedMovement(corrected)
                .movedOn(corrected.getMovedOn()).createdBy("admin@test.com").build());
        em.flush();
        return saved;
    }

    private StockMovement disposal(Seller seller, int qty, LocalDate movedOn) {
        StockMovement saved = em.persist(StockMovement.builder()
                .product(product).seller(seller).movementType(StockMovementType.DISPOSAL).quantity(-qty)
                .location(StockLocation.OWN).reason(StockReason.DAMAGED)
                .movedOn(movedOn).createdBy("admin@test.com").build());
        em.flush();
        return saved;
    }

    private StockMovement returnIn(OrderLine line, int qty, String unitPrice, LocalDate movedOn) {
        StockMovement saved = em.persist(StockMovement.builder()
                .product(product).seller(sellerA).movementType(StockMovementType.RETURN_IN).quantity(qty)
                .location(StockLocation.OWN).orderClaim(orderClaim(line, qty)).unitPrice(new BigDecimal(unitPrice))
                .movedOn(movedOn).createdBy("admin@test.com").build());
        em.flush();
        return saved;
    }

    private OrderClaim orderClaim(OrderLine line, int qty) {
        LocalDateTime at = LocalDateTime.of(2026, 11, 20, 10, 0);
        return em.persist(OrderClaim.builder()
                .marketplaceAccount(accountA).platform(Platform.COUPANG).claimType(ClaimType.RETURN)
                .externalClaimId("R-1").externalOrderId(line.getOrder().getExternalOrderId()).externalItemId("vi-1")
                .orderLine(line).orderItemMatchAttempts(0).quantity(qty).status(ClaimStatus.RECEIVED)
                .platformStatus("RU").receivedAt(at).syncedAt(at).build());
    }

    private StockAllocation pin(StockMovement out, StockMovement lot, int qty) {
        StockAllocation saved = em.persist(StockAllocation.builder()
                .product(product).movement(out).lotMovement(lot).ownerSeller(lot.getSeller()).quantity(-qty)
                .filledAt(LocalDateTime.of(2026, 11, 5, 9, 0)).filledBy("admin@test.com").build());
        em.flush();
        return saved;
    }

    private List<StockAllocation> allocs(StockMovement row) {
        return stockAllocationRepository.findByMovementIdInOrderByIdAsc(List.of(row.getId()));
    }

    /** A piece as (lot id, quantity, owner name, unit price). */
    private Tuple cell(StockAllocation a) {
        return tuple(a.getLotMovement().getId(), a.getQuantity(),
                a.getOwnerSeller() == null ? null : a.getOwnerSeller().getSellerName(),
                a.getUnitPrice() == null ? null : a.getUnitPrice().stripTrailingZeros().toPlainString());
    }

    private OrderLine orderLine() {
        Order order = em.persist(Order.builder()
                .marketplaceAccount(accountA).platform(Platform.COUPANG)
                .externalOrderId("O-" + System.nanoTime()).orderedAt(LocalDateTime.of(2026, 11, 2, 10, 0)).build());
        return em.persist(OrderLine.builder()
                .order(order).status(OrderStatus.PAID).itemName("양말세트")
                .orderQty(3).cancelQty(0).holdQty(0).build());
    }
}
