package com.pms.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.pms.common.BaseIntegrationTest;
import com.pms.domain.ClaimStatus;
import com.pms.domain.ClaimType;
import com.pms.domain.CostBasis;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Order;
import com.pms.domain.OrderClaim;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.domain.Platform;
import com.pms.domain.Product;
import com.pms.domain.PurchaseReceipt;
import com.pms.domain.PurchaseRecord;
import com.pms.domain.Seller;
import com.pms.domain.StockLocation;
import com.pms.domain.StockMovement;
import com.pms.domain.StockMovementType;
import com.pms.domain.StockReason;
import com.pms.domain.TenantPurchaseSetting;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.repository.MarketplaceAccountRepository;
import com.pms.repository.OrderClaimRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.OrderRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.PurchaseReceiptRepository;
import com.pms.repository.PurchaseRecordRepository;
import com.pms.repository.SellerRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.repository.TenantPurchaseSettingRepository;
import com.pms.service.masterstock.MasterUnitStockAdjuster;
import com.pms.service.stock.LotLedgerService;
import com.pms.service.stock.OrderLineExpander;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FEATURE_2612_06: correction rows of 「일별 입출고 내역」 (D3 · D5 · D9 · D10 · D12 · D22 · D23 · D40 · D44 · R3 ~ R6 · R9 ·
 * R10 · R11 · R14 · R21) and their new daily columns, on the real schema plus ADMIN authority (401/403). The order
 * lines expand through a mocked {@link OrderLineExpander} (one product, the order quantity); the master unit stock is
 * a mocked {@link MasterUnitStockAdjuster}.
 */
class StockCorrectionControllerTest extends BaseIntegrationTest {

    private static final String DAILY = "/api/admin/stock/daily";
    private static final LocalDate DAY_3 = LocalDate.of(2026, 11, 3);

    @Autowired private SellerRepository sellerRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private StockMovementRepository stockMovementRepository;
    @Autowired private TenantPurchaseSettingRepository tenantPurchaseSettingRepository;
    @Autowired private MarketplaceAccountRepository marketplaceAccountRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderLineRepository orderLineRepository;
    @Autowired private OrderClaimRepository orderClaimRepository;
    @Autowired private PurchaseRecordRepository purchaseRecordRepository;
    @Autowired private PurchaseReceiptRepository purchaseReceiptRepository;
    @Autowired private LotLedgerService lotLedgerService;
    @MockBean private OrderLineExpander orderLineExpander;
    @MockBean private MasterUnitStockAdjuster masterUnitStockAdjuster;

    private Seller sellerA;
    private Seller sellerB;
    private Product product;
    private MarketplaceAccount accountA;

    @BeforeEach
    void seed() {
        sellerA = sellerRepository.save(Seller.builder()
                .sellerName("A상사").businessRegistration("111-11-11111").build());
        sellerB = sellerRepository.save(Seller.builder()
                .sellerName("B상사").businessRegistration("222-22-22222").build());
        product = productRepository.save(Product.builder().productName("양말").barcodeId("8800000000333")
                .price(new BigDecimal("1000")).build());
        tenantPurchaseSettingRepository.save(TenantPurchaseSetting.builder().stockLinked(true).build());
        accountA = marketplaceAccountRepository.save(MarketplaceAccountFixture.coupangCoreBuilder().seller(sellerA)
                .build());
        marketplaceAccountRepository.save(MarketplaceAccountFixture.coupangCoreBuilder().seller(sellerB).build());
        given(orderLineExpander.expand(anyCollection(), any())).willAnswer(invocation -> {
            Map<Long, OrderLineExpander.LineExpansion> result = new LinkedHashMap<>();
            for (Object item : (Collection<?>) invocation.getArgument(0)) {
                OrderLine line = (OrderLine) item;
                result.put(line.getId(), new OrderLineExpander.LineExpansion(line.getId(), List.of(
                        new OrderLineExpander.ExpandedProduct(product.getId(), "양말", line.getOrderQty(), null)),
                        null));
            }
            return result;
        });
    }

    private OrderLine orderLine(MarketplaceAccount account, String orderId, int qty) {
        Order order = orderRepository.save(Order.builder().marketplaceAccount(account).platform(Platform.COUPANG)
                .externalOrderId(orderId).orderedAt(DAY_3.atTime(9, 0)).build());
        return orderLineRepository.save(OrderLine.builder().order(order).status(OrderStatus.PAID).itemName("양말")
                .orderQty(qty).cancelQty(0).holdQty(0).costBasis(CostBasis.LISTED)
                .costAmount(new BigDecimal("1000").multiply(BigDecimal.valueOf(qty))).build());
    }

    private StockMovement emptyOut(OrderLine line, Seller seller, int qty, LocalDate day) {
        return stockMovementRepository.save(StockMovement.builder().product(product).seller(seller)
                .movementType(StockMovementType.STOCK_OUT).location(StockLocation.OWN).quantity(-qty)
                .orderLine(line).movedOn(day).build());
    }

    private StockMovement lot(StockMovementType type, StockReason reason, Seller seller, int qty, LocalDate day) {
        return stockMovementRepository.save(StockMovement.builder().product(product).seller(seller).movementType(type)
                .reason(reason).location(StockLocation.OWN).quantity(qty).unitPrice(new BigDecimal("1000"))
                .movedOn(day).build());
    }

    private StockMovement minus(StockMovementType type, StockReason reason, Seller seller, int qty, LocalDate day) {
        return stockMovementRepository.save(StockMovement.builder().product(product).seller(seller).movementType(type)
                .reason(reason).location(StockLocation.OWN).quantity(qty).movedOn(day).createdBy(ADMIN_EMAIL)
                .build());
    }

    private StockMovement purchaseIntake(PurchaseRecord record, Seller seller, int qty) {
        return stockMovementRepository.save(StockMovement.builder().product(product).seller(seller)
                .movementType(StockMovementType.STOCK_IN).reason(StockReason.PURCHASE).location(StockLocation.OWN)
                .quantity(qty).unitPrice(new BigDecimal("1000")).purchaseRecord(record).movedOn(DAY_3)
                .createdBy(ADMIN_EMAIL).build());
    }

    private JsonNode data(ResultActions actions) throws Exception {
        String body = actions.andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body).get("data");
    }

    private JsonNode daily(LocalDate day) throws Exception {
        return data(mockMvc.perform(get(DAILY).param("date", day.toString())
                .header("Authorization", "Bearer " + adminToken))).get("rows");
    }

    private JsonNode rowOf(JsonNode rows, Long movementId) {
        for (JsonNode row : rows) {
            if (row.get("movementId").asLong() == movementId) {
                return row;
            }
        }
        throw new AssertionError("no row " + movementId);
    }

    private ResultActions correct(Long movementId, int quantity) throws Exception {
        return mockMvc.perform(post(DAILY + "/correct").contentType(MediaType.APPLICATION_JSON)
                .content("{\"movementId\":" + movementId + ",\"quantity\":" + quantity + "}")
                .header("Authorization", "Bearer " + adminToken));
    }

    private ResultActions attachLots(Long movementId) throws Exception {
        return mockMvc.perform(get(DAILY + "/attach-lots").param("movementId", movementId.toString())
                .header("Authorization", "Bearer " + adminToken));
    }

    private ResultActions attach(Long movementId, Long lotId) throws Exception {
        return mockMvc.perform(post(DAILY + "/attach").contentType(MediaType.APPLICATION_JSON)
                .content("{\"movementId\":" + movementId + ",\"lotId\":" + lotId + "}")
                .header("Authorization", "Bearer " + adminToken));
    }

    /** D9 · D10 · R9 · R10: a count-only correction of a priced purchase keeps its amount — 19 → 4 at 4,750. */
    @Test
    void testRowEditCorrectsPurchaseIntakeKeepingAmount() throws Exception {
        PurchaseRecord record = purchaseRecordRepository.save(PurchaseRecord.builder().product(product).seller(sellerA)
                .purchasedOn(DAY_3).quantity(19).unitPrice(new BigDecimal("1000"))
                .totalAmount(new BigDecimal("19000.00")).reflectToBasePrice(false).stockLinked(true).build());
        StockMovement intake = purchaseIntake(record, sellerA, 19);

        String json = "{\"movementId\":" + intake.getId() + ",\"correctedQuantity\":4}";
        mockMvc.perform(multipart(DAILY + "/row-edit")
                        .file(new MockMultipartFile("request", "", "application/json",
                                json.getBytes(StandardCharsets.UTF_8)))
                        .param("movedOn", DAY_3.toString()).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        JsonNode row = rowOf(daily(DAY_3), intake.getId());
        assertThat(row.get("correctedQuantity").asInt()).isEqualTo(4);
        assertThat(row.get("corrections")).hasSize(1);
        assertThat(row.get("corrections").get(0).get("quantity").asInt()).isEqualTo(-15);
        assertThat(row.get("amount").decimalValue()).isEqualByComparingTo("19000.00");
        assertThat(row.get("unitPrices").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("4750");
        assertThat(purchaseRecordRepository.findAll()).filteredOn(r -> r.getQuantity() == -15)
                .singleElement().satisfies(r -> assertThat(r.getUnitPrice()).isEqualTo(new BigDecimal("4750.0000")));
    }

    /** D11 · D29 · D36 · R12: an outbound corrected up keeps its lot piece and shows the rest as empty. */
    @Test
    void testCorrectOutboundIncreaseRebuildsAndLeavesEmpty() throws Exception {
        StockMovement lot = lot(StockMovementType.STOCK_IN, StockReason.OPENING, sellerA, 3, DAY_3.minusDays(1));
        StockMovement out = emptyOut(orderLine(accountA, "ORD-2612-C", 2), sellerA, 2, DAY_3);
        lotLedgerService.rebuild(product.getId());

        correct(out.getId(), 5).andExpect(status().isOk());

        JsonNode row = rowOf(daily(DAY_3), out.getId());
        assertThat(row.get("correctedQuantity").asInt()).isEqualTo(-5);
        assertThat(row.get("allocations")).hasSize(1);
        assertThat(row.get("allocations").get(0).get("lotId").asLong()).isEqualTo(lot.getId());
        assertThat(row.get("allocations").get(0).get("quantity").asInt()).isEqualTo(3);
        assertThat(row.get("emptyQuantity").asInt()).isEqualTo(2);
        assertThat(row.get("fillable").asBoolean()).isTrue();
    }

    /** R3: the same count is refused. */
    @Test
    void testCorrectSameCountRejected() throws Exception {
        lot(StockMovementType.STOCK_IN, StockReason.OPENING, sellerA, 3, DAY_3.minusDays(1));
        StockMovement out = emptyOut(orderLine(accountA, "ORD-2612-S", 2), sellerA, 2, DAY_3);
        lotLedgerService.rebuild(product.getId());

        correct(out.getId(), 2).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("지금 개수와 같습니다."));
    }

    /** D5 · D21: an intake bound to a receipt with its photo is not corrected. */
    @Test
    void testCorrectPhotoReceiptIntakeRejected() throws Exception {
        PurchaseReceipt receipt = purchaseReceiptRepository.save(PurchaseReceipt.builder().purchasedOn(DAY_3)
                .payerSeller(sellerA).photoUrl("https://example.com/r.jpg").createdBy(ADMIN_EMAIL).build());
        PurchaseRecord record = purchaseRecordRepository.save(PurchaseRecord.builder().product(product).seller(sellerA)
                .purchasedOn(DAY_3).quantity(3).unitPrice(new BigDecimal("1000")).reflectToBasePrice(false)
                .stockLinked(true).receipt(receipt).build());
        StockMovement intake = purchaseIntake(record, sellerA, 3);

        correct(intake.getId(), 1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("사진 영수증으로 들어온 입고는 정정할 수 없습니다."));
    }

    /** R5: an undecided intake gives back no more than its undecided part. */
    @Test
    void testCorrectUndecidedBeyondUndecidedRejected() throws Exception {
        PurchaseRecord undecidedRecord = purchaseRecordRepository.save(PurchaseRecord.builder().product(product)
                .seller(null).purchasedOn(DAY_3).quantity(10).unitPrice(new BigDecimal("1000"))
                .reflectToBasePrice(false).stockLinked(true).build());
        StockMovement undecided = purchaseIntake(undecidedRecord, null, 10);
        purchaseRecordRepository.save(PurchaseRecord.builder().product(product).seller(sellerA).purchasedOn(DAY_3)
                .quantity(8).unitPrice(new BigDecimal("1000")).reflectToBasePrice(false).stockLinked(true)
                .sourceMovement(undecided).build());

        correct(undecided.getId(), 1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("판매자를 정하지 않은 수량(2개)보다 많이 뺄 수 없습니다."));
    }

    /** R6 · D40: a disposal corrected up takes no more than the seller has. */
    @Test
    void testCorrectDisposalOverStockRejected() throws Exception {
        lot(StockMovementType.STOCK_IN, StockReason.OPENING, sellerA, 3, DAY_3.minusDays(1));
        StockMovement disposal = minus(StockMovementType.DISPOSAL, StockReason.DAMAGED, sellerA, -1, DAY_3);

        correct(disposal.getId(), 5).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("남은 재고 수량(2개)보다 많습니다."));
    }

    /** D20: a row with an amount field is corrected in the row popup, not here. */
    @Test
    void testCorrectPricedRowOnCorrectEndpointRejected() throws Exception {
        StockMovement opening = stockMovementRepository.save(StockMovement.builder().product(product).seller(sellerA)
                .movementType(StockMovementType.STOCK_IN).reason(StockReason.OPENING).location(StockLocation.OWN)
                .quantity(5).unitPrice(new BigDecimal("900")).movedOn(DAY_3).build());

        correct(opening.getId(), 4).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("금액이 있는 입고는 「입고 정보 수정」 창에서 정정합니다."));
    }

    /** D23 · R11: an exchange shipment correction moves the master unit stock; an order outbound one does not. */
    @Test
    void testExchangeShipCorrectionMovesUnitStockOrderOutboundDoesNot() throws Exception {
        lot(StockMovementType.STOCK_IN, StockReason.OPENING, sellerA, 5, DAY_3.minusDays(1));
        OrderLine line1 = orderLine(accountA, "ORD-2612-X", 1);
        LocalDateTime at = DAY_3.atTime(10, 0);
        OrderClaim claim = orderClaimRepository.save(OrderClaim.builder()
                .marketplaceAccount(accountA).platform(Platform.COUPANG).claimType(ClaimType.EXCHANGE)
                .externalClaimId("X-1").externalOrderId(line1.getOrder().getExternalOrderId()).externalItemId("vi-1")
                .orderLine(line1).orderItemMatchAttempts(0).quantity(1).status(ClaimStatus.RECEIVED)
                .platformStatus("RU").receivedAt(at).syncedAt(at).build());
        StockMovement exchange = stockMovementRepository.save(StockMovement.builder().product(product).seller(sellerA)
                .movementType(StockMovementType.DISPOSAL).reason(StockReason.EXCHANGE_SHIP)
                .location(StockLocation.OWN).quantity(-1).orderClaim(claim).movedOn(DAY_3).createdBy(ADMIN_EMAIL)
                .build());
        StockMovement out = emptyOut(orderLine(accountA, "ORD-2612-O", 2), sellerA, 2, DAY_3);
        lotLedgerService.rebuild(product.getId());

        correct(exchange.getId(), 2).andExpect(status().isOk());
        correct(out.getId(), 3).andExpect(status().isOk());

        verify(masterUnitStockAdjuster, times(1)).onClaimStockRecorded(
                argThat(l -> l != null && l.getId().equals(line1.getId())), eq(product.getId()), eq(-1));
        verify(masterUnitStockAdjuster, times(1)).onClaimStockRecorded(any(), anyLong(), anyInt());
    }

    /** D12 · D22 · R14: an old adjust − is tied to a lot of its seller and shows under that lot. */
    @Test
    void testAttachTiesOldAdjustToLot() throws Exception {
        StockMovement lot = lot(StockMovementType.STOCK_IN, StockReason.OPENING, sellerA, 5, DAY_3.minusDays(2));
        StockMovement adjust = minus(StockMovementType.ADJUST, StockReason.COUNT_DIFF, sellerA, -2, DAY_3);
        lotLedgerService.rebuild(product.getId());

        JsonNode lots = data(attachLots(adjust.getId()));
        assertThat(lots).hasSize(1);
        assertThat(lots.get(0).get("lotId").asLong()).isEqualTo(lot.getId());
        assertThat(lots.get(0).get("sellerName").asText()).isEqualTo("A상사");
        assertThat(lots.get(0).get("quantity").asInt()).isEqualTo(3);

        attach(adjust.getId(), lot.getId()).andExpect(status().isOk());

        JsonNode dayRows = daily(DAY_3);
        for (JsonNode row : dayRows) {
            assertThat(row.get("movementId").asLong()).isNotEqualTo(adjust.getId());
        }
        JsonNode lotRow = rowOf(daily(DAY_3.minusDays(2)), lot.getId());
        assertThat(lotRow.get("correctedQuantity").asInt()).isEqualTo(3);
        assertThat(lotRow.get("corrections").get(0).get("quantity").asInt()).isEqualTo(-2);
    }

    /** D44 · R21: a lot row lists what left it, per outgoing row; the outgoing rows list nothing. */
    @Test
    void testDailyLotRowListsWhatLeftIt() throws Exception {
        StockMovement lot = lot(StockMovementType.STOCK_IN, StockReason.OPENING, sellerA, 5, DAY_3.minusDays(1));
        StockMovement out = emptyOut(orderLine(accountA, "ORD-2612-L", 2), sellerA, 2, DAY_3);
        StockMovement disposal = minus(StockMovementType.DISPOSAL, StockReason.DAMAGED, sellerA, -1, DAY_3);
        lotLedgerService.rebuild(product.getId());

        JsonNode uses = rowOf(daily(LocalDate.of(2026, 11, 2)), lot.getId()).get("lotUses");
        assertThat(uses).hasSize(2);
        JsonNode first = uses.get(0);
        assertThat(first.get("movementId").asLong()).isEqualTo(out.getId());
        assertThat(first.get("movedOn").asText()).isEqualTo("2026-11-03");
        assertThat(first.get("movementType").asText()).isEqualTo("STOCK_OUT");
        assertThat(first.get("reason").isNull()).isTrue();
        assertThat(first.get("orderNumber").asText()).isEqualTo("ORD-2612-L");
        assertThat(first.get("orderSellerName").asText()).isEqualTo("A상사");
        assertThat(first.get("quantity").asInt()).isEqualTo(2);
        JsonNode second = uses.get(1);
        assertThat(second.get("movementId").asLong()).isEqualTo(disposal.getId());
        assertThat(second.get("movedOn").asText()).isEqualTo("2026-11-03");
        assertThat(second.get("movementType").asText()).isEqualTo("DISPOSAL");
        assertThat(second.get("reason").asText()).isEqualTo("DAMAGED");
        assertThat(second.get("orderNumber").isNull()).isTrue();
        assertThat(second.get("orderSellerName").isNull()).isTrue();
        assertThat(second.get("quantity").asInt()).isEqualTo(1);

        JsonNode dayRows = daily(DAY_3);
        assertThat(rowOf(dayRows, out.getId()).get("lotUses")).isEmpty();
        assertThat(rowOf(dayRows, disposal.getId()).get("lotUses")).isEmpty();
    }

    /** D22: an adjust − that already has a correction row is not tied. */
    @Test
    void testAttachRejectsCorrectedAdjust() throws Exception {
        lot(StockMovementType.STOCK_IN, StockReason.OPENING, sellerA, 5, DAY_3.minusDays(2));
        StockMovement adjust = minus(StockMovementType.ADJUST, StockReason.COUNT_DIFF, sellerA, -2, DAY_3);
        lotLedgerService.rebuild(product.getId());
        correct(adjust.getId(), 1).andExpect(status().isOk());

        attachLots(adjust.getId()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이을 수 없는 줄입니다."));
    }

    /** D12 (round 9): a lot of another seller is not a 「고친 입고」. */
    @Test
    void testAttachRejectsOtherSellerLot() throws Exception {
        StockMovement lotB = lot(StockMovementType.STOCK_IN, StockReason.OPENING, sellerB, 4, DAY_3.minusDays(1));
        StockMovement adjust = minus(StockMovementType.ADJUST, StockReason.COUNT_DIFF, sellerA, -1, DAY_3);

        attach(adjust.getId(), lotB.getId()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("고른 입고에 이을 수 없습니다."));
    }

    @Test
    void testCorrectionEndpoints_noToken_returns401() throws Exception {
        mockMvc.perform(post(DAILY + "/correct").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"movementId\":1,\"quantity\":1}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(DAILY + "/attach-lots").param("movementId", "1"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(DAILY + "/attach").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"movementId\":1,\"lotId\":2}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testCorrectionEndpoints_user_returns403() throws Exception {
        mockMvc.perform(post(DAILY + "/correct").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"movementId\":1,\"quantity\":1}").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(DAILY + "/attach-lots").param("movementId", "1")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(DAILY + "/attach").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"movementId\":1,\"lotId\":2}").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }
}
