package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.domain.ListingStatus;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterImageZoneAssignment;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterProductImage;
import com.pms.domain.MasterProductOptionItem;
import com.pms.domain.CoupangOrderLine;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderShipment;
import com.pms.domain.OrderStatus;
import com.pms.domain.ParcelStatus;
import com.pms.domain.Platform;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.Seller;
import com.pms.domain.ShipmentParcel;
import com.pms.domain.ShipmentParcelItem;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.repository.CoupangAccountCredentialRepository;
import com.pms.repository.MarketplaceAccountRepository;
import com.pms.repository.MasterImageZoneAssignmentRepository;
import com.pms.repository.MasterProductImageRepository;
import com.pms.repository.MasterProductOptionItemRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.CoupangOrderLineRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.OrderRepository;
import com.pms.repository.OrderShipmentRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.SellerRepository;
import com.pms.repository.ShipmentParcelItemRepository;
import com.pms.repository.ShipmentParcelRepository;
import com.pms.service.coupang.CoupangApiClient;
import com.pms.service.coupang.OrderSyncFacade;
import com.pms.service.coupang.OrderSyncPreset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OrderController 통합 테스트 — 인증(401), 목록 조회(raw/secretKey 미노출), 기간 조회, 월별 건수, 동기화 트리거.
 * 외부 호출(CoupangApiClient)은 @MockBean 으로 빈 응답 처리(네트워크 차단).
 */
class OrderControllerTest extends BaseIntegrationTest {

    @Autowired private SellerRepository sellerRepository;
    @Autowired private MarketplaceAccountRepository marketplaceAccountRepository;
    @Autowired private CoupangAccountCredentialRepository credentialRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderShipmentRepository orderShipmentRepository;
    @Autowired private OrderLineRepository orderLineRepository;
    @Autowired private CoupangOrderLineRepository coupangOrderLineRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ShipmentParcelRepository shipmentParcelRepository;
    @Autowired private ShipmentParcelItemRepository shipmentParcelItemRepository;
    @Autowired private MasterProductRepository masterProductRepository;
    @Autowired private MasterProductOptionRepository masterProductOptionRepository;
    @Autowired private MasterProductOptionItemRepository masterProductOptionItemRepository;
    @Autowired private ProductListingRepository productListingRepository;
    @Autowired private ProductListingOptionRepository productListingOptionRepository;
    @Autowired private MasterProductImageRepository masterProductImageRepository;
    @Autowired private MasterImageZoneAssignmentRepository masterImageZoneAssignmentRepository;

    @MockBean private CoupangApiClient coupangApiClient;   // 동기화 시 빈 데이터 반환

    /** 실제 동기화는 그대로 돌리되, 컨트롤러가 어떤 프리셋을 넘겼는지 확인하기 위한 스파이. */
    @SpyBean private OrderSyncFacade syncFacade;

    @BeforeEach
    void seedOrder() {
        given(coupangApiClient.get(anyString(), anyString(), any()))
                .willReturn("{\"data\":[],\"nextToken\":\"\"}");

        Seller seller = sellerRepository.save(Seller.builder()
                .sellerName("테스트셀러").businessRegistration("123-45-67890").build());
        MarketplaceAccount account = marketplaceAccountRepository.save(MarketplaceAccountFixture.coupangCoreBuilder()
                .seller(seller).platform(Platform.COUPANG).accountAlias("쿠팡본점")
                .isActive(true)
                // 반품/교환 화면이 "마지막 동기화" 를 여기서 읽는다(2609_70 / D16).
                .lastClaimSyncAt(LocalDateTime.of(2026, 9, 22, 9, 30)).build());
        // 자격증명은 별도 행이다(2609_26) — 동기화 경로가 vendorId 를 읽으므로 함께 시드한다.
        MarketplaceAccountFixture.saveCredential(credentialRepository, account, "A00012345", null);
        // 주문 3층 + 쿠팡 거울 (2609_26) — 조회 윈도우(syncDays) 안에 들도록 ordered_at 은 지금.
        Order order = orderRepository.save(Order.builder()
                .marketplaceAccount(account).platform(Platform.COUPANG)
                .externalOrderId("O1").orderedAt(LocalDateTime.now())
                .ordererName("홍길동").receiverName("김철수").build());
        OrderShipment shipment = orderShipmentRepository.save(OrderShipment.builder()
                .order(order).externalShipmentId("B1").build());
        OrderLine line = orderLineRepository.save(OrderLine.builder()
                .order(order).orderShipment(shipment)
                .status(OrderStatus.PAID).itemName("양말")
                .orderQty(10).cancelQty(2).holdQty(1).build());
        coupangOrderLineRepository.save(CoupangOrderLine.builder()
                .orderLine(line).marketplaceAccount(account)
                .shipmentBoxId("B1").orderIdRaw("O1").vendorItemId("I1")
                .platformStatus("ACCEPT")
                .raw("{\"secret\":\"should-not-leak\"}").build());
    }

    @Test
    void getOrders_requiresAuth() throws Exception {
        mockMvc.perform(get("/api/orders"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getOrders_returnsList_withoutRawOrSecret() throws Exception {
        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].externalItemId").value("I1"))
                .andExpect(jsonPath("$.data[0].purchasableQty").value(7))   // 10-(2+1)
                .andExpect(jsonPath("$.data[0].ordererName").value("홍길동"))
                .andExpect(jsonPath("$.data[0].receiverName").value("김철수"))
                .andExpect(jsonPath("$.data[0].sellerName").value("테스트셀러"))
                .andExpect(jsonPath("$.data[0].accountAlias").value("쿠팡본점"))
                .andExpect(jsonPath("$.data[0].unexpandedReason").value("UNMAPPED_OPTION"))
                .andExpect(jsonPath("$.data[0].masterProductName").doesNotExist())
                .andExpect(jsonPath("$.data[0].masterCoverImageUrl").doesNotExist())
                .andExpect(jsonPath("$.data[0].raw").doesNotExist())
                .andExpect(jsonPath("$.data[0].secretKey").doesNotExist());
    }

    @Test
    void syncTargets_returns200_withoutCredentials() throws Exception {
        String body = mockMvc.perform(get("/api/orders/sync/targets")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].accountAlias").value("쿠팡본점"))
                .andExpect(jsonPath("$.data[0].sellerName").value("테스트셀러"))
                // 2609_70 / D16 — 새 API 를 만들지 않고 이 응답에 얹는다
                .andExpect(jsonPath("$.data[0].lastClaimSyncAt").exists())
                .andReturn().getResponse().getContentAsString();

        // D2 보안 회귀: 동기화 화면에 자격증명을 흘리지 않는다
        assertThat(body).doesNotContain("accessKey")
                .doesNotContain("secretKey")
                .doesNotContain("vendorId");
    }

    @Test
    void syncTargets_returns401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/orders/sync/targets"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void postSync_returnsOrders() throws Exception {
        mockMvc.perform(post("/api/orders/sync").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.syncedAt").exists())
                .andExpect(jsonPath("$.data.orders[0].externalItemId").value("I1"))
                .andExpect(jsonPath("$.data.orders[0].sellerName").value("테스트셀러"))
                .andExpect(jsonPath("$.data.orders[0].accountAlias").value("쿠팡본점"))
                .andExpect(jsonPath("$.data.orders[0].raw").doesNotExist());
    }

    @Test
    void postSync_withoutPreset_defaultsToQuick() throws Exception {
        // 🔴 기본값이 뒤집혔다(FEATURE_2609_49 / D6) — 예전 기본은 전 상태였다.
        // preset 은 계정 단건에만 적용된다(2609_16 D4) → accountId 를 반드시 함께 보낸다.
        Long accountId = marketplaceAccountRepository.findAll().get(0).getId();

        mockMvc.perform(post("/api/orders/sync")
                        .param("accountId", String.valueOf(accountId))
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk());

        ArgumentCaptor<OrderSyncPreset> preset = ArgumentCaptor.forClass(OrderSyncPreset.class);
        verify(syncFacade).sync(eq(accountId), preset.capture());
        assertThat(preset.getValue()).isEqualTo(OrderSyncPreset.QUICK);
    }

    @Test
    void postSync_withReconcilePreset_passesItThrough() throws Exception {
        Long accountId = marketplaceAccountRepository.findAll().get(0).getId();

        mockMvc.perform(post("/api/orders/sync")
                        .param("accountId", String.valueOf(accountId))
                        .param("preset", "RECONCILE")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk());

        verify(syncFacade).sync(accountId, OrderSyncPreset.RECONCILE);
    }

    @Test
    void postSync_withUnknownPreset_returns400() throws Exception {
        Long accountId = marketplaceAccountRepository.findAll().get(0).getId();

        mockMvc.perform(post("/api/orders/sync")
                        .param("accountId", String.valueOf(accountId))
                        .param("preset", "NOPE")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void postSync_requiresAuth() throws Exception {
        mockMvc.perform(post("/api/orders/sync"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void postSyncPeriod_returnsCounts() throws Exception {
        Long accountId = marketplaceAccountRepository.findAll().get(0).getId();

        mockMvc.perform(post("/api/orders/sync/period")
                        .param("accountId", String.valueOf(accountId))
                        .param("from", "2026-08-01")
                        .param("to", "2026-08-31")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.syncedAt").exists())
                .andExpect(jsonPath("$.data.newOrders").value(0))
                .andExpect(jsonPath("$.data.canceledUpdated").value(0));   // 취소 보정 없음(D4)
    }

    @Test
    void postSyncPeriod_missingFrom_returns400() throws Exception {
        Long accountId = marketplaceAccountRepository.findAll().get(0).getId();

        mockMvc.perform(post("/api/orders/sync/period")
                        .param("accountId", String.valueOf(accountId))
                        .param("to", "2026-08-31")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void postSyncPeriod_rangeTooWide_returns400() throws Exception {
        Long accountId = marketplaceAccountRepository.findAll().get(0).getId();

        mockMvc.perform(post("/api/orders/sync/period")
                        .param("accountId", String.valueOf(accountId))
                        .param("from", "2026-08-01")
                        .param("to", "2026-09-01")          // 31일 차이 = 쿠팡 상한 초과
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void postSyncPeriod_requiresAuth() throws Exception {
        mockMvc.perform(post("/api/orders/sync/period")
                        .param("accountId", "1")
                        .param("from", "2026-08-01")
                        .param("to", "2026-08-31"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getOrders_withTodayPeriod_includesSeededOrder() throws Exception {
        // to 당일이 포함된다는 증거 — seed 주문의 paidAt 은 오늘이다
        String today = LocalDate.now().format(DateTimeFormatter.ISO_DATE);

        mockMvc.perform(get("/api/orders")
                        .param("from", today)
                        .param("to", today)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].externalItemId").value("I1"));
    }

    @Test
    void getOrders_withPastPeriod_returnsEmpty() throws Exception {
        mockMvc.perform(get("/api/orders")
                        .param("from", "2020-01-01")
                        .param("to", "2020-01-31")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void getOrders_withOnlyFrom_returns400() throws Exception {
        mockMvc.perform(get("/api/orders")
                        .param("from", LocalDate.now().format(DateTimeFormatter.ISO_DATE))
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void months_returns401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/orders/months"))
                .andExpect(status().isUnauthorized());
    }

    // ── 주문 최신화 (FEATURE_2609_50) ─────────────────────────────────────

    @Test
    void postRefresh_requiresAuth() throws Exception {
        mockMvc.perform(post("/api/orders/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderItemIds\":[1]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void postRefresh_allowsNonAdminUser() throws Exception {
        // 🔴 D2 회귀 방지 — 조회해서 로컬만 갱신하므로 ADMIN 이 아니다.
        //    쿠팡 조회는 @MockBean 이 빈 봉투를 돌려준다(0박스 = empty, 실패 아님).
        Long lineId = orderLineRepository.findAll().get(0).getId();

        mockMvc.perform(post("/api/orders/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderItemIds\":[" + lineId + "]}")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requestedOrders").value(1))
                .andExpect(jsonPath("$.data.empty[0]").value("O1"));
    }

    @Test
    void postRefresh_emptySelection_returns400() throws Exception {
        mockMvc.perform(post("/api/orders/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderItemIds\":[]}")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void months_returnsSeededMonth() throws Exception {
        String thisMonth = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM"));

        mockMvc.perform(get("/api/orders/months").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].ym").value(thisMonth))
                .andExpect(jsonPath("$.data[0].count").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));
    }

    // ── FEATURE_2611_07: shared order detail (PLAN D17 · D18 · D22 · D30 · D31) ──────────────────────

    @Test
    void getOrderDetail_returnsSellerAliasLinesAndParcels() throws Exception {
        OrderLine line = orderLineRepository.findAll().get(0);
        Product product = productRepository.save(Product.builder().productName("양말").imageUrl("products/s.png")
                .active(true).build());
        ShipmentParcel parcel = shipmentParcelRepository.save(ShipmentParcel.builder()
                .orderShipment(line.getOrderShipment()).invoiceNumber("123456789012").carrierName("롯데택배")
                .parcelSeq(1).status(ParcelStatus.PACKED).packedAt(LocalDateTime.of(2026, 11, 3, 1, 30)).build());
        shipmentParcelItemRepository.save(ShipmentParcelItem.builder()
                .shipmentParcel(parcel).orderLine(line).product(product).quantity(2).build());

        // A USER token — same role as the order list (D22).
        mockMvc.perform(get("/api/orders/lines/" + line.getId() + "/detail")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.externalOrderId").value("O1"))
                .andExpect(jsonPath("$.data.sellerName").value("테스트셀러"))
                .andExpect(jsonPath("$.data.platform").value("COUPANG"))
                .andExpect(jsonPath("$.data.accountAlias").value("쿠팡본점"))
                .andExpect(jsonPath("$.data.receiverName").value("김철수"))
                .andExpect(jsonPath("$.data.lines[0].id").value(line.getId()))
                .andExpect(jsonPath("$.data.lines[0].externalItemId").value("I1"))
                .andExpect(jsonPath("$.data.parcels[0].invoiceNumber").value("123456789012"))
                .andExpect(jsonPath("$.data.parcels[0].status").value("PACKED"))
                .andExpect(jsonPath("$.data.parcels[0].packedAt").value("2026-11-03T10:30:00"))
                .andExpect(jsonPath("$.data.parcels[0].items[0].productName").value("양말"))
                .andExpect(jsonPath("$.data.parcels[0].items[0].quantity").value(2))
                .andExpect(jsonPath("$.data.lines[0].raw").doesNotExist())
                // FEATURE_2611_15 / D5 · D20: the seeded line has no listing option → the reason only; USER = not admin.
                .andExpect(jsonPath("$.data.lineMasters[0].orderLineId").value(line.getId()))
                .andExpect(jsonPath("$.data.lineMasters[0].unexpandedReason").value("UNMAPPED_OPTION"))
                .andExpect(jsonPath("$.data.lineMasters[0].masterProductName").doesNotExist())
                .andExpect(jsonPath("$.data.lines[0].unexpandedReason").value("UNMAPPED_OPTION"))
                .andExpect(jsonPath("$.data.lines[0].masterOptionName").doesNotExist())
                .andExpect(jsonPath("$.data.admin").value(false));
    }

    /**
     * FEATURE_2611_15 / D1 · D3 · D18 · D20: an ADMIN reads admin = true; a linked line names its master product and
     * master option and lists the components with the real quantity (BOM 2 × purchasable 3 = 6).
     */
    @Test
    void getOrderDetail_asAdmin_linkedLineHasMasterOptionComponentsAndAdminTrue() throws Exception {
        OrderLine seeded = orderLineRepository.findAll().get(0);
        Product product = productRepository.save(Product.builder().productName("노란 수세미")
                .imageUrl("products/y.png").active(true).build());
        MasterProduct master = masterProductRepository.save(
                MasterProduct.builder().name("수세미 세트").active(true).sourceImageUrl("http://x/legacy-cover.png").build());
        MasterProductOption masterOption = masterProductOptionRepository.save(
                MasterProductOption.builder().masterProduct(master).name("2개 묶음").build());
        masterProductOptionItemRepository.save(MasterProductOptionItem.builder()
                .option(masterOption).product(product).quantity(2).build());
        ProductListing cell = productListingRepository.save(ProductListing.builder()
                .platform(Platform.COUPANG).name("셀").status(ListingStatus.SELLING)
                .seller(seeded.getOrder().getMarketplaceAccount().getSeller()).masterProduct(master).build());
        ProductListingOption listingOption = productListingOptionRepository.save(ProductListingOption.builder()
                .productListing(cell).optionName("2개 묶음").sellingPrice(new BigDecimal("6000"))
                .platformOptionId("vi-sponge")
                .masterProductOption(masterOption).build());
        // Ordered 5, cancelled 1, refund-hold 1 → purchasable 3 (D18).
        OrderLine linked = orderLineRepository.save(OrderLine.builder()
                .order(seeded.getOrder()).orderShipment(seeded.getOrderShipment())
                .status(OrderStatus.PAID).itemName("수세미 2개 묶음")
                .orderQty(5).cancelQty(1).holdQty(1)
                .productListingOption(listingOption).build());
        MasterProductImage image = masterProductImageRepository.save(MasterProductImage.builder()
                .masterProduct(master).sortOrder(0).imageUrl("http://x/order-collage-cover.png").build());
        masterImageZoneAssignmentRepository.save(MasterImageZoneAssignment.builder()
                .image(image).zoneId(MasterImageZoneAssignment.SOURCE_ZONE).sortOrder(0).build());

        mockMvc.perform(get("/api/orders/lines/" + linked.getId() + "/detail")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.admin").value(true))
                .andExpect(jsonPath("$.data.lineMasters[1].orderLineId").value(linked.getId()))
                .andExpect(jsonPath("$.data.lineMasters[1].masterProductId").value(master.getId()))
                .andExpect(jsonPath("$.data.lineMasters[1].masterProductName").value("수세미 세트"))
                .andExpect(jsonPath("$.data.lineMasters[1].masterOptionName").value("2개 묶음"))
                .andExpect(jsonPath("$.data.lineMasters[1].products[0].productId").value(product.getId()))
                .andExpect(jsonPath("$.data.lineMasters[1].products[0].productName").value("노란 수세미"))
                .andExpect(jsonPath("$.data.lineMasters[1].products[0].imageUrl").value("products/y.png"))
                .andExpect(jsonPath("$.data.lineMasters[1].products[0].quantity").value(6))
                .andExpect(jsonPath("$.data.lineMasters[1].unexpandedReason").doesNotExist())
                .andExpect(jsonPath("$.data.lineMasters[1].masterStockState").value("IN_STOCK"))
                // The same line as an order list row: name × real quantity and the master names (FEATURE_2611_30 / D30).
                .andExpect(jsonPath("$.data.lines[1].components[0].productName").value("노란 수세미"))
                .andExpect(jsonPath("$.data.lines[1].components[0].quantity").value(6))
                .andExpect(jsonPath("$.data.lines[1].masterProductName").value("수세미 세트"))
                .andExpect(jsonPath("$.data.lines[1].masterOptionName").value("2개 묶음"))
                // Edited cover image beats the legacy column, a broken line has none, product fields stay (FEATURE_2611_31 / D1 · D3 · D11).
                .andExpect(jsonPath("$.data.lines[1].masterCoverImageUrl").value("http://x/order-collage-cover.png"))
                .andExpect(jsonPath("$.data.lines[0].masterCoverImageUrl").doesNotExist())
                .andExpect(jsonPath("$.data.lines[1].thumbnailProductId").value(product.getId()))
                .andExpect(jsonPath("$.data.lines[1].unexpandedReason").doesNotExist());
    }

    @Test
    void getOrderDetail_requiresAuth() throws Exception {
        mockMvc.perform(get("/api/orders/lines/1/detail"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getOrderDetail_unknownLine_returns404() throws Exception {
        mockMvc.perform(get("/api/orders/lines/999999/detail").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isNotFound());
    }

    // ── FEATURE_2612_03: one order line as a list row (PLAN D52) ──────────────────────

    @Test
    void getOrderRow_returnsListRow() throws Exception {
        OrderLine line = orderLineRepository.findAll().get(0);

        mockMvc.perform(get("/api/orders/lines/" + line.getId()).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(line.getId()))
                .andExpect(jsonPath("$.data.externalOrderId").value("O1"))
                .andExpect(jsonPath("$.data.sellerName").value("테스트셀러"));
    }

    @Test
    void getOrderRow_requiresAuth() throws Exception {
        OrderLine line = orderLineRepository.findAll().get(0);

        mockMvc.perform(get("/api/orders/lines/" + line.getId()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getOrderRow_unknownLine_returns404() throws Exception {
        mockMvc.perform(get("/api/orders/lines/999999").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isNotFound());
    }
}
