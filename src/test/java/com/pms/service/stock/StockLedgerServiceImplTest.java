package com.pms.service.stock;

import com.pms.domain.ClaimType;
import com.pms.domain.OrderClaim;
import com.pms.domain.Product;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.PurchaseRecord;
import com.pms.domain.Seller;
import com.pms.domain.StockLocation;
import com.pms.domain.StockMovement;
import com.pms.domain.StockMovementType;
import com.pms.domain.StockReason;
import com.pms.dto.request.StockMovementRequest;
import com.pms.dto.response.AllocationTransfer;
import com.pms.dto.response.StockBalanceView;
import com.pms.repository.OrderClaimRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.PurchaseRecordRepository;
import com.pms.repository.SellerRepository;
import com.pms.repository.StockAllocationRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.masterstock.MasterUnitStockAdjuster;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * StockLedgerServiceImpl — the combination rules (prompt 04 Step 4) and the server-owned fields.
 *
 * <p>Everything here is asserted on the {@link StockMovement} handed to {@code save}: sign, unit
 * price, location and createdBy are decided by the server, so the saved row is the only place the
 * decision is visible.
 *
 * <p>Candidate-list semantics (left joins, remaining quantity, correction rows) are NOT here — a
 * mocked repository would assert nothing about the query. They live in
 * {@code repository/StockMovementRepositoryTest} against a real database.
 */
@ExtendWith(MockitoExtension.class)
class StockLedgerServiceImplTest {

    private static final Long PRODUCT_ID = 7L;
    private static final Long SELLER_ID = 3L;
    private static final LocalDate MOVED_ON = LocalDate.of(2026, 9, 9);

    @Mock private StockMovementRepository stockMovementRepository;
    @Mock private ProductRepository productRepository;
    @Mock private PurchaseRecordRepository purchaseRecordRepository;
    @Mock private OrderClaimRepository orderClaimRepository;
    @Mock private SellerRepository sellerRepository;
    @Mock private PurchaseSettingService purchaseSettingService;
    @Mock private LotLedgerService lotLedgerService;
    @Mock private StockAllocationRepository stockAllocationRepository;
    @Mock private MasterUnitStockAdjuster masterUnitStockAdjuster;

    @InjectMocks private StockLedgerServiceImpl service;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static final Product PRODUCT = Product.builder().id(PRODUCT_ID).productName("양말A")
            .price(new BigDecimal("3000")).build();
    private static final Seller SELLER = Seller.builder().id(SELLER_ID).sellerName("셀러A").build();

    /** Stubs the write path: product + seller lookup and save echoing its argument back. */
    private void stubSave() {
        given(productRepository.findById(PRODUCT_ID)).willReturn(Optional.of(PRODUCT));
        given(sellerRepository.findById(SELLER_ID)).willReturn(Optional.of(SELLER));
        given(stockMovementRepository.save(any(StockMovement.class)))
                .willAnswer(invocation -> invocation.getArgument(0));
    }

    /** Same, for the RETURN_IN path where the seller is derived instead of looked up. */
    private void stubSaveWithoutSeller() {
        given(productRepository.findById(PRODUCT_ID)).willReturn(Optional.of(PRODUCT));
        given(stockMovementRepository.save(any(StockMovement.class)))
                .willAnswer(invocation -> invocation.getArgument(0));
    }

    private StockMovement captureSaved() {
        ArgumentCaptor<StockMovement> captor = ArgumentCaptor.forClass(StockMovement.class);
        verify(stockMovementRepository).save(captor.capture());
        return captor.getValue();
    }

    private StockMovementRequest stockIn(StockReason reason, int qty, BigDecimal unitPrice,
                                         Long purchaseRecordId) {
        return new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.STOCK_IN, qty, reason,
                null, unitPrice, null, purchaseRecordId, MOVED_ON);
    }

    private PurchaseRecord purchaseRecord(Long id, Seller owner, BigDecimal unitPrice) {
        return PurchaseRecord.builder().id(id).quantity(3).seller(owner).unitPrice(unitPrice).build();
    }

    @Test
    void testStockInPurchaseInheritsUnitPriceFromPurchaseRecord() {
        stubSave();
        given(purchaseRecordRepository.findById(11L))
                .willReturn(Optional.of(purchaseRecord(11L, SELLER, new BigDecimal("4000.0000"))));

        // The request carries a bogus price on purpose: the purchase ledger is the source of truth.
        service.record(stockIn(StockReason.PURCHASE, 3, new BigDecimal("99999"), 11L));

        StockMovement saved = captureSaved();
        assertThat(saved.getUnitPrice()).isEqualByComparingTo("4000.0000");
        assertThat(saved.getPurchaseRecord().getId()).isEqualTo(11L);
    }

    @Test
    void testStockInPurchaseWithUnknownAmountSavesNullUnitPrice() {
        stubSave();
        given(purchaseRecordRepository.findById(11L))
                .willReturn(Optional.of(purchaseRecord(11L, SELLER, null)));

        service.record(stockIn(StockReason.PURCHASE, 3, null, 11L));

        // null means "amount unknown"; zero would claim the goods were free.
        assertThat(captureSaved().getUnitPrice()).isNull();
    }

    /** FEATURE_2610_09 D71 (round 12): stock link off -> a PURCHASE check-in needs no purchase record. */
    @Test
    void testStockInPurchaseWithoutRecordSavedWhenStockLinkOff() {
        stubSave();
        given(purchaseSettingService.isStockLinked()).willReturn(false);

        service.record(stockIn(StockReason.PURCHASE, 3, null, null));

        StockMovement saved = captureSaved();
        assertThat(saved.getPurchaseRecord()).isNull();
        assertThat(saved.getQuantity()).isEqualTo(3);
        verify(purchaseRecordRepository, never()).findById(any());
    }

    /** FEATURE_2610_09 D71 (round 13): no record + no typed price -> the product's registered price, as OPENING. */
    @Test
    void testStockInPurchaseWithoutRecordFallsBackToProductPrice() {
        stubSave();
        given(purchaseSettingService.isStockLinked()).willReturn(false);

        service.record(stockIn(StockReason.PURCHASE, 3, null, null));

        assertThat(captureSaved().getUnitPrice()).isEqualByComparingTo("3000");
    }

    /** FEATURE_2610_09 D71 (round 12): stock link on -> the purchase record stays mandatory. */
    @Test
    void testStockInPurchaseWithoutRecordRejectedWhenStockLinkOn() {
        given(purchaseSettingService.isStockLinked()).willReturn(true);

        assertThatThrownBy(() -> service.record(stockIn(StockReason.PURCHASE, 3, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("구매기록을 선택하세요");
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void testStockInOpeningWithoutUnitPriceFallsBackToProductPrice() {
        stubSave();

        service.record(stockIn(StockReason.OPENING, 5, null, null));

        // No price typed -> the product's registered price is snapshotted (D10).
        assertThat(captureSaved().getUnitPrice()).isEqualByComparingTo("3000");
    }

    @Test
    void testStockInOpeningKeepsTypedUnitPrice() {
        stubSave();

        service.record(stockIn(StockReason.OPENING, 5, new BigDecimal("2500"), null));

        // The fallback never overrides what the user typed — old stock can have a different price.
        assertThat(captureSaved().getUnitPrice()).isEqualByComparingTo("2500");
    }

    @Test
    void testStockInFreeForcesZeroUnitPrice() {
        stubSave();

        service.record(stockIn(StockReason.FREE, 2, new BigDecimal("500"), null));

        assertThat(captureSaved().getUnitPrice()).isEqualByComparingTo("0");
    }

    @Test
    void testDisposalStoresNegativeQuantity() {
        stubSave();

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.DISPOSAL, 3,
                StockReason.DAMAGED, null, null, null, null, MOVED_ON));

        // Entered as "3 discarded" — the client never sends the sign.
        assertThat(captureSaved().getQuantity()).isEqualTo(-3);
    }

    /** FEATURE_2611_22 D34 · FEATURE_2612_06 R6: the smaller of on-hand and the own lots left is the limit. */
    @Test
    void testDisposalOverOwnStockLimitRejected() {
        given(purchaseSettingService.isStockLinked()).willReturn(true);
        given(productRepository.findById(PRODUCT_ID)).willReturn(Optional.of(PRODUCT));
        given(sellerRepository.findById(SELLER_ID)).willReturn(Optional.of(SELLER));
        given(lotLedgerService.ownLeft(PRODUCT, SELLER)).willReturn(1);
        given(stockMovementRepository.findBalances(PRODUCT_ID, null, null))
                .willReturn(List.of(new StockBalanceView(PRODUCT_ID, "양말A", null, SELLER_ID, "셀러A", 5)));

        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID,
                StockMovementType.DISPOSAL, 2, StockReason.DAMAGED, null, null, null, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("남은 재고 수량(1개)보다 많습니다.");
        verify(lotLedgerService, never()).rebuild(any());
    }

    /** FEATURE_2612_06 D30 · D25: one row, no source, then the product is rebuilt. */
    @Test
    void testRecordWritesOneRowThenRebuilds() {
        given(purchaseSettingService.isStockLinked()).willReturn(true);
        stubSave();
        given(lotLedgerService.ownLeft(PRODUCT, SELLER)).willReturn(10);
        given(stockMovementRepository.findBalances(PRODUCT_ID, null, null))
                .willReturn(List.of(new StockBalanceView(PRODUCT_ID, "양말A", null, SELLER_ID, "셀러A", 10)));

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.DISPOSAL, 3,
                StockReason.DAMAGED, null, null, null, null, MOVED_ON));

        StockMovement saved = captureSaved();
        assertThat(saved.getQuantity()).isEqualTo(-3);
        assertThat(saved.getSourceMovement()).isNull();
        verify(lotLedgerService).rebuild(PRODUCT_ID);
    }

    @Test
    void testAdjustAcceptsNegativeQuantity() {
        stubSave();

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.ADJUST, -2,
                StockReason.COUNT_DIFF, null, null, null, null, MOVED_ON));

        assertThat(captureSaved().getQuantity()).isEqualTo(-2);
    }

    @Test
    void testAdjustRejectsZeroQuantity() {
        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID,
                StockMovementType.ADJUST, 0, StockReason.COUNT_DIFF, null, null, null, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void testReasonNotBelongingToTypeRejected() {
        assertThatThrownBy(() -> service.record(stockIn(StockReason.DAMAGED, 1, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void testEtcReasonRequiresNote() {
        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID,
                StockMovementType.DISPOSAL, 1, StockReason.ETC, "   ", null, null, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void testReturnInRequiresClaimId() {
        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID,
                StockMovementType.RETURN_IN, 1, null, null, null, null, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void testReturnInStoresClaimAndPositiveQuantity() {
        stubSaveWithoutSeller();
        MarketplaceAccount account = MarketplaceAccount.builder().id(1L).seller(SELLER).build();
        given(orderClaimRepository.findById(21L))
                .willReturn(Optional.of(OrderClaim.builder().id(21L).quantity(2).marketplaceAccount(account).build()));

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.RETURN_IN, 2,
                null, null, null, 21L, null, MOVED_ON));

        StockMovement saved = captureSaved();
        assertThat(saved.getQuantity()).isEqualTo(2);
        assertThat(saved.getOrderClaim().getId()).isEqualTo(21L);
        assertThat(saved.getReason()).isNull();
    }

    /** FEATURE_2612_06 D37: with the stock link on a return row carries the registered price. */
    @Test
    void testReturnInStoresRegisteredPriceWhenLinked() {
        given(purchaseSettingService.isStockLinked()).willReturn(true);
        Product priced = Product.builder().id(PRODUCT_ID).productName("양말A").price(new BigDecimal("1000")).build();
        given(productRepository.findById(PRODUCT_ID)).willReturn(Optional.of(priced));
        given(stockMovementRepository.save(any(StockMovement.class)))
                .willAnswer(invocation -> invocation.getArgument(0));
        MarketplaceAccount account = MarketplaceAccount.builder().id(1L).seller(SELLER).build();
        given(orderClaimRepository.findById(21L))
                .willReturn(Optional.of(OrderClaim.builder().id(21L).quantity(2).marketplaceAccount(account).build()));

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.RETURN_IN, 2,
                null, null, null, 21L, null, MOVED_ON));

        StockMovement saved = captureSaved();
        assertThat(saved.getUnitPrice()).isEqualByComparingTo("1000");
        assertThat(saved.getQuantity()).isEqualTo(2);
    }

    /** FEATURE_2612_06 R15: the pieces of other products never move a line of the filtered product. */
    @Test
    void testBalancesWithProductFilterIgnoresOtherProductsTransfers() {
        given(stockMovementRepository.findBalances(2L, null, null)).willReturn(List.of(
                new StockBalanceView(2L, "P2", null, 10L, "A상사", 5),
                new StockBalanceView(2L, "P2", null, 20L, "B상사", 3)));
        given(stockAllocationRepository.findOwnerTransfers()).willReturn(List.of(
                new AllocationTransfer(1L, 20L, 10L, -2),
                new AllocationTransfer(2L, 20L, 10L, -1)));

        List<StockBalanceView> lines = service.balances(2L, 10L, null);

        assertThat(lines).singleElement().satisfies(l -> {
            assertThat(l.productId()).isEqualTo(2L);
            assertThat(l.sellerId()).isEqualTo(10L);
            assertThat(l.onHand()).isEqualTo(6);
        });
        verify(sellerRepository, never()).findAllById(any());
    }

    /**
     * Inbound rows are never tied to a single order (D6) — one delivery is consumed by many orders.
     * The request cannot even carry an {@code orderLineId} (that field belongs to STOCK_OUT), so the
     * claim reference is what has to be rejected here.
     */
    @Test
    void testStockInRejectsOrderLineReference() {
        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID,
                StockMovementType.STOCK_IN, 1, StockReason.FREE, null, null, 21L, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void testStockOutRejectedOnThisEndpoint() {
        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID,
                StockMovementType.STOCK_OUT, 1, null, null, null, null, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void testCreatedByFilledFromSecurityContext() {
        stubSave();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin@test.com", null, List.of()));

        service.record(stockIn(StockReason.FREE, 1, null, null));

        assertThat(captureSaved().getCreatedBy()).isEqualTo("admin@test.com");
    }

    @Test
    void testLocationAlwaysOwn() {
        stubSave();

        service.record(stockIn(StockReason.FREE, 1, null, null));

        assertThat(captureSaved().getLocation()).isEqualTo(StockLocation.OWN);
    }

    // --- seller axis (PLAN 2609_29 D4·D5·D22) ---

    @Test
    void testRecordStampsSeller() {
        stubSave();

        service.record(stockIn(StockReason.FREE, 1, null, null));

        assertThat(captureSaved().getSeller().getId()).isEqualTo(SELLER_ID);
    }

    @Test
    void testRecordRequiresSeller() {
        given(productRepository.findById(PRODUCT_ID)).willReturn(Optional.of(PRODUCT));

        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, null,
                StockMovementType.STOCK_IN, 1, StockReason.FREE, null, null, null, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(stockMovementRepository, never()).save(any());
    }

    /**
     * 🔴 If the two ledgers may disagree on the owner, nobody can decide afterwards which one was
     * right — so a mismatch is rejected instead of stored.
     */
    @Test
    void testRecordRejectsSellerMismatch() {
        given(productRepository.findById(PRODUCT_ID)).willReturn(Optional.of(PRODUCT));
        given(sellerRepository.findById(SELLER_ID)).willReturn(Optional.of(SELLER));
        Seller other = Seller.builder().id(99L).sellerName("셀러B").build();
        given(purchaseRecordRepository.findById(11L))
                .willReturn(Optional.of(purchaseRecord(11L, other, new BigDecimal("4000.0000"))));

        assertThatThrownBy(() -> service.record(stockIn(StockReason.PURCHASE, 3, null, 11L)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(stockMovementRepository, never()).save(any());
    }

    /** D22: the screen never asks who a return belongs to — the claim's order already says it. */
    @Test
    void testReturnInDerivesSellerFromClaim() {
        stubSaveWithoutSeller();
        Seller orderSeller = Seller.builder().id(42L).sellerName("셀러C").build();
        MarketplaceAccount account = MarketplaceAccount.builder().id(1L).seller(orderSeller).build();
        OrderLine line = OrderLine.builder().id(5L)
                .order(Order.builder().id(50L).marketplaceAccount(account).build()).build();
        given(orderClaimRepository.findById(21L))
                .willReturn(Optional.of(OrderClaim.builder().id(21L).quantity(2).orderLine(line).build()));

        service.record(new StockMovementRequest(PRODUCT_ID, null, StockMovementType.RETURN_IN, 2,
                null, null, null, 21L, null, MOVED_ON));

        assertThat(captureSaved().getSeller().getId()).isEqualTo(42L);
    }

    /**
     * FEATURE_2610_19 D140: an order-unmatched claim belongs to its sales channel's seller — the request's seller is
     * not used — and becomes a new lot at the registered price while the stock link is on.
     */
    @Test
    void testReturnInWithoutOrderLineUsesChannelSeller() {
        stubSaveWithoutSeller();
        given(purchaseSettingService.isStockLinked()).willReturn(true);
        Seller channelSeller = Seller.builder().id(43L).sellerName("셀러D").build();
        MarketplaceAccount account = MarketplaceAccount.builder().id(2L).seller(channelSeller).build();
        given(orderClaimRepository.findById(21L)).willReturn(Optional.of(
                OrderClaim.builder().id(21L).quantity(2).orderLine(null).marketplaceAccount(account).build()));

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID,
                StockMovementType.RETURN_IN, 2, null, null, null, 21L, null, MOVED_ON));

        StockMovement saved = captureSaved();
        assertThat(saved.getSeller().getId()).isEqualTo(43L);
        assertThat(saved.getUnitPrice()).isEqualByComparingTo("3000");
    }

    /** FEATURE_2611_34 D5 · D6: 「매입처 반품」 is a disposal reason — same path as DAMAGED. */
    @Test
    void testSupplierReturnIsDisposalReason() {
        stubSave();

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.DISPOSAL, 3,
                StockReason.SUPPLIER_RETURN, null, null, null, null, MOVED_ON));

        StockMovement saved = captureSaved();
        assertThat(saved.getQuantity()).isEqualTo(-3);
        assertThat(saved.getReason()).isEqualTo(StockReason.SUPPLIER_RETURN);
        assertThat(saved.getSeller().getId()).isEqualTo(3L);
    }

    /** FEATURE_2611_34 D40: 「교환 발송」 needs an exchange claim. */
    @Test
    void testExchangeShipRequiresClaim() {
        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, null, StockMovementType.DISPOSAL,
                1, StockReason.EXCHANGE_SHIP, null, null, null, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("교환 건을 선택하세요");
        verify(stockMovementRepository, never()).save(any());
    }

    /** FEATURE_2611_34 D40: 「교환 발송」 accepts an exchange claim only. */
    @Test
    void testExchangeShipRejectsReturnClaim() {
        given(productRepository.findById(PRODUCT_ID)).willReturn(Optional.of(PRODUCT));
        given(orderClaimRepository.findById(21L)).willReturn(Optional.of(
                OrderClaim.builder().id(21L).claimType(ClaimType.RETURN).quantity(1).build()));

        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, null, StockMovementType.DISPOSAL,
                1, StockReason.EXCHANGE_SHIP, null, null, 21L, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("교환 발송은 교환 건에만 쓸 수 있습니다");
        verify(stockMovementRepository, never()).save(any());
    }

    /** FEATURE_2611_34 D41: the seller comes from the exchange claim (the request seller is ignored). */
    @Test
    void testExchangeShipDerivesSellerAndStoresClaim() {
        stubSaveWithoutSeller();
        Seller orderSeller = Seller.builder().id(42L).sellerName("셀러C").build();
        MarketplaceAccount account = MarketplaceAccount.builder().id(1L).seller(orderSeller).build();
        OrderLine line = OrderLine.builder().id(5L)
                .order(Order.builder().id(50L).marketplaceAccount(account).build()).build();
        given(orderClaimRepository.findById(21L)).willReturn(Optional.of(OrderClaim.builder().id(21L)
                .claimType(ClaimType.EXCHANGE).quantity(2).orderLine(line).build()));

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.DISPOSAL, 2,
                StockReason.EXCHANGE_SHIP, null, null, 21L, null, MOVED_ON));

        StockMovement saved = captureSaved();
        assertThat(saved.getQuantity()).isEqualTo(-2);
        assertThat(saved.getSeller().getId()).isEqualTo(42L);
        assertThat(saved.getOrderClaim().getId()).isEqualTo(21L);
        assertThat(saved.getReason()).isEqualTo(StockReason.EXCHANGE_SHIP);
    }

    /** FEATURE_2612_03 / D40: a return intake reports its product and quantity to the unit stock adjuster. */
    @Test
    void testReturnInReportsClaimStock() {
        stubSaveWithoutSeller();
        OrderLine line7 = claimLine();
        given(orderClaimRepository.findById(21L)).willReturn(Optional.of(OrderClaim.builder().id(21L)
                .claimType(ClaimType.RETURN).quantity(3).orderLine(line7).build()));

        service.record(new StockMovementRequest(PRODUCT_ID, null, StockMovementType.RETURN_IN, 3,
                null, null, null, 21L, null, MOVED_ON));

        verify(masterUnitStockAdjuster).onClaimStockRecorded(line7, PRODUCT_ID, 3);
    }

    /** FEATURE_2612_03 / D42: an exchange shipment reports a negative quantity. */
    @Test
    void testExchangeShipReportsNegativeQuantity() {
        stubSaveWithoutSeller();
        OrderLine line7 = claimLine();
        given(orderClaimRepository.findById(21L)).willReturn(Optional.of(OrderClaim.builder().id(21L)
                .claimType(ClaimType.EXCHANGE).quantity(2).orderLine(line7).build()));

        service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID, StockMovementType.DISPOSAL, 2,
                StockReason.EXCHANGE_SHIP, null, null, 21L, null, MOVED_ON));

        verify(masterUnitStockAdjuster).onClaimStockRecorded(line7, PRODUCT_ID, -2);
    }

    /** FEATURE_2612_03 / R12: intakes do not touch the unit stock. */
    @Test
    void testStockInDoesNotReport() {
        stubSave();
        given(purchaseRecordRepository.findById(11L))
                .willReturn(Optional.of(purchaseRecord(11L, SELLER, new BigDecimal("4000"))));

        service.record(stockIn(StockReason.PURCHASE, 3, null, 11L));

        verify(masterUnitStockAdjuster, never()).onClaimStockRecorded(any(), any(), anyInt());
    }

    private static OrderLine claimLine() {
        Seller orderSeller = Seller.builder().id(42L).sellerName("셀러C").build();
        MarketplaceAccount account = MarketplaceAccount.builder().id(1L).seller(orderSeller).build();
        return OrderLine.builder().id(7L)
                .order(Order.builder().id(70L).marketplaceAccount(account).build()).build();
    }

    /** FEATURE_2611_34 D40: every other disposal reason still may not reference a claim. */
    @Test
    void testDisposalOtherReasonStillRejectsClaim() {
        assertThatThrownBy(() -> service.record(new StockMovementRequest(PRODUCT_ID, SELLER_ID,
                StockMovementType.DISPOSAL, 1, StockReason.DAMAGED, null, null, 21L, null, MOVED_ON)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("이 이동 유형은 주문·클레임을 참조할 수 없습니다");
    }
}
