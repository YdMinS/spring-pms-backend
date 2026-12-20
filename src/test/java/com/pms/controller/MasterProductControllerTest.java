package com.pms.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.pms.common.BaseIntegrationTest;
import com.pms.domain.Category;
import com.pms.domain.CategoryMapping;
import com.pms.domain.Platform;
import com.pms.domain.PlatformCategory;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MarginPolicy;
import com.pms.domain.ListingStatus;
import com.pms.domain.MasterImageZoneAssignment;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductImage;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterProductOptionItem;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockState;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.Seller;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.repository.CategoryMappingRepository;
import com.pms.repository.CategoryRepository;
import com.pms.repository.MarginPolicyRepository;
import com.pms.repository.PlatformCategoryRepository;
import com.pms.repository.MarketplaceAccountRepository;
import com.pms.repository.MasterImageZoneAssignmentRepository;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductImageRepository;
import com.pms.repository.MasterProductOptionItemRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.SellerRepository;
import com.pms.service.coupang.CoupangApiClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import com.pms.service.MasterProductService;
import com.pms.service.listing.MasterPropagationService;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MasterProduct list + coverage matrix: authority, matrix happy path (account LEFT JOIN listing),
 * and 404 for a missing master.
 *
 * <p>Cross-tenant ownership (a tenant-2 master → 404) is covered by {@code MasterProductTenantIsolationTest}
 * (non-@Transactional): the @Transactional harness resolves one session tenant and cannot seed a second
 * tenant's row, so cross-tenant scoping is proven with the isolation-test pattern instead.</p>
 */
class MasterProductControllerTest extends BaseIntegrationTest {

    @Autowired private MasterProductRepository masterProductRepository;
    @Autowired private MasterProductComponentRepository componentRepository;
    @Autowired private MasterProductOptionRepository masterProductOptionRepository;
    @Autowired private MasterProductOptionItemRepository masterProductOptionItemRepository;
    @Autowired private MasterProductImageRepository masterProductImageRepository;
    @Autowired private MasterImageZoneAssignmentRepository masterImageZoneAssignmentRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductListingRepository productListingRepository;
    @Autowired private ProductListingOptionRepository productListingOptionRepository;
    @Autowired private MarketplaceAccountRepository marketplaceAccountRepository;
    @Autowired private SellerRepository sellerRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private CategoryMappingRepository categoryMappingRepository;
    @Autowired private PlatformCategoryRepository platformCategoryRepository;
    @Autowired private MarginPolicyRepository marginPolicyRepository;

    // Mocked so category-meta's adapter makes no live Coupang call; unstubbed returns null → empty schema (200).
    @MockBean private CoupangApiClient coupangApiClient;

    // FEATURE_2612_13 / D84: spies record that the propagation runs after the service returned.
    @SpyBean private MasterProductService masterProductService;
    @SpyBean private MasterPropagationService masterPropagationService;

    private static final String PATH = "/api/admin/master-products";
    private Long masterId;
    private Long productId1;
    private Long productId2;
    // 2609_46: the seeded master owns {product1, product2}, so every create test needs a component set
    // that is NOT that one — product3 is the spare that keeps those creates out of the duplicate guard.
    private Long productId3;
    private Long categoryId;

    @BeforeEach
    void seedMatrix() {
        Seller seller = sellerRepository.save(Seller.builder()
                .sellerName("행복상회").businessRegistration("111-22-33333").build());

        MasterProduct master = masterProductRepository.save(MasterProduct.builder()
                .name("마스터A").active(true).build());
        masterId = master.getId();

        // Two component products so option-coverage validation has a concrete target set.
        Product product1 = productRepository.save(Product.builder()
                .productName("상품1").build());
        Product product2 = productRepository.save(Product.builder()
                .productName("상품2").build());
        Product product3 = productRepository.save(Product.builder()
                .productName("상품3").build());
        productId1 = product1.getId();
        productId2 = product2.getId();
        productId3 = product3.getId();
        Category category = categoryRepository.save(Category.builder()
                .name("신발").platform(Platform.COUPANG).platformCategoryId("cat-1").build());
        categoryId = category.getId();
        // setCategory requires the standard category to be a leaf with at least one platform mapping
        // (2610_05/D29), and resolvePlatformCategoryCode reads the mapping's linked PlatformCategory FK (owns
        // code + commission). The category above has no children (leaf); add the Coupang mapping + platform
        // category so both the happy-path setCategory and the category-meta resolution succeed.
        PlatformCategory platformCategory = platformCategoryRepository.save(PlatformCategory.builder()
                .platform(Platform.COUPANG).code("cat-1").name("운동화")
                .commissionRate(new java.math.BigDecimal("0.10")).build());
        categoryMappingRepository.save(CategoryMapping.builder()
                .category(category).platform(Platform.COUPANG).platformCategoryId("cat-1")
                .platformCategory(platformCategory).build());
        componentRepository.save(MasterProductComponent.builder()
                .masterProduct(master).product(product1).build());
        componentRepository.save(MasterProductComponent.builder()
                .masterProduct(master).product(product2).build());

        // 86: option CRUD now re-prices the linked cells (a propagated option must not keep its 0 placeholder),
        // so the seeded cell has to be a realistic *complete* one — in production a cell can only be born via
        // channel-add, which already refuses an unpriceable master. Give the master its standard category and
        // delivery/box defaults, and the seller a COUPANG margin preset, so the price engine resolves.
        master = masterProductRepository.save(master.toBuilder()
                .category(category)
                .defaultDelivery(carrierRateRepository.findById(seededCarrierRateId).orElseThrow())
                .defaultPackage(packageRepository.findById(seededPackageId).orElseThrow())
                .build());
        marginPolicyRepository.save(MarginPolicy.builder()
                .seller(seller).platform(Platform.COUPANG).marginRate(new BigDecimal("0.1500")).build());

        ProductListing listing = productListingRepository.save(ProductListing.builder()
                .platform(Platform.COUPANG).platformProductId("X").name("리스팅").seller(seller)
                .masterProduct(master).build());
        productListingOptionRepository.save(ProductListingOption.builder()
                .productListing(listing).optionName("기본").sellingPrice(new BigDecimal("1000")).build());

        // Two accounts: COUPANG (registered against the listing) + NAVER (uncovered) → LEFT JOIN shape.
        marketplaceAccountRepository.save(MarketplaceAccountFixture.coupangCoreBuilder()
                .seller(seller).platform(Platform.COUPANG).accountAlias("메인")
                .isActive(true).build());
        marketplaceAccountRepository.save(MarketplaceAccountFixture.coupangCoreBuilder()
                .seller(seller).platform(Platform.NAVER).accountAlias("네이버")
                .isActive(true).build());
    }

    @AfterEach
    void unlinkMasterDefaults() {
        // This class is not @Transactional, so seeded rows survive each test. Since 86 the master carries
        // delivery/box FKs (needed to make the seeded cell priceable), and the base teardown deletes those
        // package/carrier_rate rows — unlink first, or the FK blocks the shared cleanup. Runs before
        // tearDownBase (JUnit: subclass @AfterEach first), while the tenant context is still pinned.
        masterProductRepository.findAll().forEach(master -> masterProductRepository.save(
                master.toBuilder().defaultDelivery(null).defaultPackage(null).build()));
    }

    @Test
    void matrix_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/matrix"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void matrix_userToken_returns403() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/matrix")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void matrix_adminToken_returnsAccountsLeftJoinedWithListing() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/matrix")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.masterId").value(masterId))
                .andExpect(jsonPath("$.data.rows.length()").value(2))
                // COUPANG account is registered with a cell; NAVER account is not.
                .andExpect(jsonPath("$.data.rows[?(@.platform=='COUPANG')].registered").value(true))
                .andExpect(jsonPath("$.data.rows[?(@.platform=='COUPANG')].cell.platformProductId").value("X"))
                .andExpect(jsonPath("$.data.rows[?(@.platform=='NAVER')].registered").value(false));
    }

    @Test
    void matrix_missingMaster_returns404() throws Exception {
        mockMvc.perform(get(PATH + "/999999/matrix")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value("FAILURE"));
    }

    @Test
    void channelOptions_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/channel-options"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void channelOptions_userToken_returns403() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/channel-options")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    /**
     * 2609_61: the aggregate must return <b>every</b> cell — two cells here, because with one cell
     * "returns all cells" and "returns the first cell" look identical.
     */
    @Test
    void channelOptions_adminToken_returnsEveryCellAndOption() throws Exception {
        MasterProduct master = masterProductRepository.findById(masterId).orElseThrow();
        MasterProductOption masterOption = masterProductOptionRepository.save(MasterProductOption.builder()
                .masterProduct(master).name("6개입").build());

        // Cell A = the seeded cell (platformProductId "X"): its seeded option "기본" has no master option
        // behind it (channel-only), plus one option linked to the master option and already approved.
        ProductListing cellA = productListingRepository.findByMasterProductId(masterId).get(0);
        productListingOptionRepository.save(ProductListingOption.builder()
                .productListing(cellA).masterProductOption(masterOption).optionName("6개입")
                .sellingPrice(new BigDecimal("2000")).platformOptionId("vendor-1").build());

        // Cell B = a second cell of the same master with no 상품 ID yet (DRAFT) — must not be dropped.
        ProductListing cellB = productListingRepository.save(ProductListing.builder()
                .platform(Platform.COUPANG).name("리스팅2").seller(cellA.getSeller())
                .masterProduct(master).build());
        productListingOptionRepository.save(ProductListingOption.builder()
                .productListing(cellB).masterProductOption(masterOption).optionName("6개입")
                .sellingPrice(new BigDecimal("2000")).platformOptionId("vendor-2").build());

        String body = mockMvc.perform(get(PATH + "/" + masterId + "/channel-options")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.masterId").value(masterId))
                // UTF-8 explicitly: the default ISO-8859-1 decode would mangle the Korean option names.
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        JsonNode cells = objectMapper.readTree(body).path("data").path("cells");
        assertThat(cells.size()).isEqualTo(2);

        JsonNode cellANode = cellById(cells, cellA.getId());
        assertThat(cellANode.path("platformProductId").asText()).isEqualTo("X");
        assertThat(cellANode.path("options").size()).isEqualTo(2);
        JsonNode linked = optionByName(cellANode.path("options"), "6개입");
        assertThat(linked.path("platformOptionId").asText()).isEqualTo("vendor-1");
        assertThat(linked.path("masterOptionId").asLong()).isEqualTo(masterOption.getId());
        assertThat(linked.path("channelOnly").asBoolean()).isFalse();
        JsonNode channelOnly = optionByName(cellANode.path("options"), "기본");
        assertThat(channelOnly.path("masterOptionId").isNull()).isTrue();
        assertThat(channelOnly.path("channelOnly").asBoolean()).isTrue();

        JsonNode cellBNode = cellById(cells, cellB.getId());
        assertThat(cellBNode.path("platformProductId").isNull()).isTrue();   // 승인 전 = 빈 값, 오류 아님
        assertThat(cellBNode.path("options").size()).isEqualTo(1);
        assertThat(cellBNode.path("options").get(0).path("platformOptionId").asText()).isEqualTo("vendor-2");
    }

    @Test
    void channelOptions_missingMaster_returns404() throws Exception {
        mockMvc.perform(get(PATH + "/999999/channel-options")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value("FAILURE"));
    }

    /** Cell lookup by id — the response order is the repository's, so tests must not assume an index. */
    private static JsonNode cellById(JsonNode cells, Long productListingId) {
        for (JsonNode cell : cells) {
            if (cell.path("productListingId").asLong() == productListingId) {
                return cell;
            }
        }
        throw new AssertionError("cell " + productListingId + " missing from the response");
    }

    private static JsonNode optionByName(JsonNode options, String optionName) {
        for (JsonNode option : options) {
            if (optionName.equals(option.path("optionName").asText())) {
                return option;
            }
        }
        throw new AssertionError("option " + optionName + " missing from the response");
    }

    @Test
    void channelSyncPreview_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/channel-sync-preview"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void channelSyncPreview_userToken_returns403() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/channel-sync-preview")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void channelSyncPreview_adminToken_returns200() throws Exception {
        // The seeded cell has no GeneratedProductData, so propagation would skip it — the preview must
        // therefore report inSync (a skipped cell's difference can never be cleared by [일괄 반영]).
        mockMvc.perform(get(PATH + "/" + masterId + "/channel-sync-preview")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.inSync").value(true))
                .andExpect(jsonPath("$.data.channels.length()").value(0))
                .andExpect(jsonPath("$.data.totals.affectedChannels").value(0));
    }

    @Test
    void list_adminToken_returns200() throws Exception {
        // 110: data is a Page object now (was a bare array).
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.content").isArray())
                .andExpect(jsonPath("$.data.totalElements").exists());
    }

    @Test
    void list_honoursSizeParam() throws Exception {
        mockMvc.perform(get(PATH).param("size", "50").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(50));
    }

    /**
     * A server-drawn cover (collage cover, uploaded pool photo) has no product image reference — the list cover
     * query must still return its own URL (an implicit inner join on the reference used to drop it).
     */
    @Test
    void list_coverWithoutProductImageReference_returnsPoolImageUrl() throws Exception {
        MasterProduct master = masterProductRepository.findById(masterId).orElseThrow();
        MasterProductImage image = masterProductImageRepository.save(MasterProductImage.builder()
                .masterProduct(master).sortOrder(0).imageUrl("http://x/collage-cover.png").build());
        masterImageZoneAssignmentRepository.save(MasterImageZoneAssignment.builder()
                .image(image).zoneId(MasterImageZoneAssignment.SOURCE_ZONE).sortOrder(0).build());

        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[?(@.id == " + masterId + ")].sourceImageUrl")
                        .value("http://x/collage-cover.png"));
    }

    @Test
    void list_invalidSort_returns400() throws Exception {
        mockMvc.perform(get(PATH).param("sort", "hack,desc")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------- sold-out tabs (FEATURE_2612_04)

    @Test
    void stockStateCounts_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH + "/stock-state-counts"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void stockStateCounts_userToken_returns403() throws Exception {
        mockMvc.perform(get(PATH + "/stock-state-counts")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void stockStateCounts_adminToken_countsBySearch() throws Exception {
        masterProductRepository.save(MasterProduct.builder()
                .name("탭개수품절").active(true).stockState(MasterStockState.SOLD_OUT).build());

        mockMvc.perform(get(PATH + "/stock-state-counts").param("search", "탭개수품절")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.all").value(1))
                .andExpect(jsonPath("$.data.inStock").value(0))
                .andExpect(jsonPath("$.data.partial").value(0))
                .andExpect(jsonPath("$.data.soldOut").value(1))
                .andExpect(jsonPath("$.data.stopped").value(0));
    }

    /** FEATURE_2612_17 / D8 · D9: a stopped master counts only in its own tab, even when it is sold out too. */
    @Test
    void stockStateCounts_adminToken_countsStopped() throws Exception {
        masterProductRepository.save(MasterProduct.builder().name("탭개수중지").active(true)
                .saleStatus(MasterSaleStatus.STOPPED).stockState(MasterStockState.SOLD_OUT).build());

        mockMvc.perform(get(PATH + "/stock-state-counts").param("search", "탭개수중지")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.all").value(1))
                .andExpect(jsonPath("$.data.soldOut").value(0))
                .andExpect(jsonPath("$.data.stopped").value(1));
    }

    @Test
    void list_stoppedFilter_returnsOnlyStopped() throws Exception {
        masterProductRepository.save(MasterProduct.builder()
                .name("탭필터중지").active(true).saleStatus(MasterSaleStatus.STOPPED).build());
        masterProductRepository.save(MasterProduct.builder().name("탭필터중지아님").active(true).build());

        mockMvc.perform(get(PATH).param("search", "탭필터중지").param("stockState", "STOPPED")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].name").value("탭필터중지"))
                .andExpect(jsonPath("$.data.content[0].stockState").value("STOPPED"));
    }

    @Test
    void list_stockStateFilter_returnsOnlyThatState() throws Exception {
        masterProductRepository.save(MasterProduct.builder()
                .name("탭필터품절").active(true).stockState(MasterStockState.SOLD_OUT).build());
        masterProductRepository.save(MasterProduct.builder()
                .name("탭필터판매").active(true).stockState(MasterStockState.IN_STOCK).build());

        mockMvc.perform(get(PATH).param("search", "탭필터").param("stockState", "SOLD_OUT")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].name").value("탭필터품절"));
    }

    @Test
    void list_partialTab_returnsSoldOutChannels() throws Exception {
        Seller seller = sellerRepository.findAll().stream()
                .filter(found -> "행복상회".equals(found.getSellerName())).findFirst().orElseThrow();
        MasterProduct master = masterProductRepository.save(MasterProduct.builder()
                .name("채널품절탭").active(true).stockState(MasterStockState.IN_STOCK).build());
        ProductListing listing = productListingRepository.save(ProductListing.builder()
                .platform(Platform.COUPANG).name("채널품절탭").seller(seller).masterProduct(master)
                .status(ListingStatus.SELLING).build());
        productListingOptionRepository.save(ProductListingOption.builder().productListing(listing)
                .optionName("1개").sellingPrice(new BigDecimal("1000")).stockQuantity(0).build());
        productListingOptionRepository.save(ProductListingOption.builder().productListing(listing)
                .optionName("2개").sellingPrice(new BigDecimal("2000")).build());

        mockMvc.perform(get(PATH).param("search", "채널품절탭").param("stockState", "PARTIAL")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].stockState").value("PARTIAL"))
                .andExpect(jsonPath("$.data.content[0].soldOutChannels[0].platform").value("COUPANG"))
                .andExpect(jsonPath("$.data.content[0].soldOutChannels[0].sellerName").value("행복상회"))
                .andExpect(jsonPath("$.data.content[0].soldOutChannels[0].optionCount").value(2))
                .andExpect(jsonPath("$.data.content[0].soldOutChannels[0].soldOutOptionCount").value(1));
    }

    @Test
    void list_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH)).andExpect(status().isUnauthorized());
    }

    @Test
    void list_userToken_returns403() throws Exception {
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------- create master authority

    @Test
    void create_noToken_returns401() throws Exception {
        mockMvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(createMasterBody()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void create_userToken_returns403() throws Exception {
        mockMvc.perform(post(PATH).header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(createMasterBody()))
                .andExpect(status().isForbidden());
    }

    @Test
    void create_adminToken_returns201() throws Exception {
        mockMvc.perform(post(PATH).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(createMasterBody()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.components.length()").value(2));
    }

    // ------------------------------------------------------------- duplicate component set (2609_46)
    //
    // Real DB, so these prove the set-equality semantics the mock-level service tests cannot: the seeded
    // master owns exactly {product1, product2}.

    @Test
    void byComponents_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH + "/by-components").param("productIds", productId1 + "," + productId2))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void byComponents_userToken_returns403() throws Exception {
        mockMvc.perform(get(PATH + "/by-components").param("productIds", productId1 + "," + productId2)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void byComponents_sameSet_returnsTheExistingMaster() throws Exception {
        mockMvc.perform(get(PATH + "/by-components").param("productIds", productId1 + "," + productId2)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(masterId))
                .andExpect(jsonPath("$.data[0].name").value("마스터A"));
    }

    @Test
    void byComponents_sameSetReversed_returnsTheExistingMaster() throws Exception {
        // Order-independent: {2, 1} is the same combination as {1, 2}.
        mockMvc.perform(get(PATH + "/by-components").param("productIds", productId2 + "," + productId1)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(masterId));
    }

    @Test
    void byComponents_subset_returnsEmpty() throws Exception {
        // {product1} alone is a different master's job — a subset is never a duplicate.
        mockMvc.perform(get(PATH + "/by-components").param("productIds", String.valueOf(productId1))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void byComponents_superset_returnsEmpty() throws Exception {
        // {product1, product2, product3} contains the seeded set but is not equal to it.
        mockMvc.perform(get(PATH + "/by-components")
                        .param("productIds", productId1 + "," + productId2 + "," + productId3)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ------------------------------------------------------------- any-component masters (2609_79 / UX D74)

    @Test
    void byAnyComponent_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH + "/by-any-component").param("productIds", String.valueOf(productId1)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void byAnyComponent_userToken_returns403() throws Exception {
        mockMvc.perform(get(PATH + "/by-any-component").param("productIds", String.valueOf(productId1))
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void byAnyComponent_subset_returnsMasterWithWholeCombination() throws Exception {
        // {product1} alone is only a PART of the seeded master {product1, product2} — still returned (D74).
        mockMvc.perform(get(PATH + "/by-any-component").param("productIds", String.valueOf(productId1))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(masterId))
                .andExpect(jsonPath("$.data[0].name").value("마스터A"))
                .andExpect(jsonPath("$.data[0].components.length()").value(2));
    }

    @Test
    void byAnyComponent_unusedProduct_returnsEmpty() throws Exception {
        mockMvc.perform(get(PATH + "/by-any-component").param("productIds", String.valueOf(productId3))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void createMasterProduct_sameComponentSet_returns400() throws Exception {
        String body = "{\"name\":\"중복마스터\",\"componentProductIds\":[" + productId1 + "," + productId2 + "],"
                + "\"options\":[{\"name\":\"1세트\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":1},"
                + "{\"productId\":" + productId2 + ",\"quantity\":1}]}]}";
        mockMvc.perform(post(PATH).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("FAILURE"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("마스터A")));
    }

    @Test
    void createMasterProduct_sameComponentSetReversed_returns400() throws Exception {
        // The screen can post the products in any order — sorting must not be a way around the guard.
        String body = "{\"name\":\"역순중복\",\"componentProductIds\":[" + productId2 + "," + productId1 + "],"
                + "\"options\":[{\"name\":\"1세트\",\"items\":["
                + "{\"productId\":" + productId2 + ",\"quantity\":1},"
                + "{\"productId\":" + productId1 + ",\"quantity\":1}]}]}";
        mockMvc.perform(post(PATH).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createMasterProduct_supersetOfAnExistingSet_returns201() throws Exception {
        // Adding a product makes it a different master — the guard must not block it.
        String body = "{\"name\":\"3종마스터\",\"componentProductIds\":["
                + productId1 + "," + productId2 + "," + productId3 + "],"
                + "\"options\":[{\"name\":\"1세트\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":1},"
                + "{\"productId\":" + productId2 + ",\"quantity\":1},"
                + "{\"productId\":" + productId3 + ",\"quantity\":1}]}]}";
        mockMvc.perform(post(PATH).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.components.length()").value(3));
    }

    @Test
    void createMasterProduct_subsetOfAnExistingSet_returns201() throws Exception {
        // {product1} alone is its own master (single-product), even though product1 is inside 마스터A.
        String body = "{\"name\":\"단품마스터\",\"componentProductIds\":[" + productId1 + "],"
                + "\"options\":[{\"name\":\"1개\",\"items\":[{\"productId\":" + productId1 + ",\"quantity\":1}]}]}";
        mockMvc.perform(post(PATH).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.components.length()").value(1));
    }

    // ------------------------------------------------------------- atomic create (master + options, 27)

    @Test
    void createMasterProduct_withOptions_returns201() throws Exception {
        String body = "{\"name\":\"원자마스터\",\"componentProductIds\":[" + productId1 + "," + productId3 + "],"
                + "\"options\":[{\"name\":\"2세트\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":2},"
                + "{\"productId\":" + productId3 + ",\"quantity\":2}]}]}";
        mockMvc.perform(post(PATH).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.components.length()").value(2))
                .andExpect(jsonPath("$.data.options.length()").value(1));
    }

    @Test
    void createMasterProduct_invalidOption_returns400() throws Exception {
        // option omits productId3 → subset of the component set; nothing is persisted (400).
        String body = "{\"name\":\"원자마스터\",\"componentProductIds\":[" + productId1 + "," + productId3 + "],"
                + "\"options\":[{\"name\":\"불완전\",\"items\":[{\"productId\":" + productId1 + ",\"quantity\":2}]}]}";
        mockMvc.perform(post(PATH).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("FAILURE"));
    }

    // ------------------------------------------------------------- create option (coverage validation)

    @Test
    void createOption_fullCoverage_returns200() throws Exception {
        String body = "{\"name\":\"2세트\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":2},"
                + "{\"productId\":" + productId2 + ",\"quantity\":2}]}";
        mockMvc.perform(post(PATH + "/" + masterId + "/options")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items.length()").value(2));
    }

    // 59: per-option category-meta override round-trips through create (stored + exposed in the response).
    @Test
    void createOption_withCategoryMetaOverride_returns200_exposesMaps() throws Exception {
        String body = "{\"name\":\"30포\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":2},"
                + "{\"productId\":" + productId2 + ",\"quantity\":2}],"
                + "\"categoryAttributes\":{\"개당중량\":\"30g\"},"
                + "\"categoryNotices\":{\"용량\":\"30포\"}}";
        mockMvc.perform(post(PATH + "/" + masterId + "/options")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categoryAttributes.개당중량").value("30g"))
                .andExpect(jsonPath("$.data.categoryNotices.용량").value("30포"));
    }

    // 84: an option that is live on the market (the seeded cell has platformProductId + the option's own
    // propagated row, switched on below) is locked for DELETE — but its quantity vector stays editable, which is the
    // only way back from a quantity mistyped at registration time. Wiring only; the judgement matrix and
    // the other guards live in MasterProductServiceTest.
    @Test
    void updateOption_marketRegistered_quantityChange_returns200() throws Exception {
        String create = "{\"name\":\"기본\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":2},"
                + "{\"productId\":" + productId2 + ",\"quantity\":2}]}";
        String created = mockMvc.perform(post(PATH + "/" + masterId + "/options")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(create))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.marketRegistered").value(false))
                .andReturn().getResponse().getContentAsString();
        Long optionId = com.jayway.jsonpath.JsonPath.parse(created).read("$.data.id", Integer.class).longValue();
        // 2609_74/D6: the lock follows the LINK. Switch on the row the create propagated to the seeded
        // on-market cell (platformProductId "X") so this option is carried on the market.
        ProductListingOption linkedRow = productListingOptionRepository.findAll().stream()
                .filter(o -> o.getMasterProductOption() != null
                        && optionId.equals(o.getMasterProductOption().getId()))
                .findFirst().orElseThrow();
        productListingOptionRepository.save(linkedRow.toBuilder().active(true).build());

        String update = "{\"name\":\"기본\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":3},"
                + "{\"productId\":" + productId2 + ",\"quantity\":2}]}";
        mockMvc.perform(patch(PATH + "/" + masterId + "/options/" + optionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.marketRegistered").value(true))    // still locked for delete
                .andExpect(jsonPath("$.data.items[?(@.productId == " + productId1 + ")].quantity").value(3))
                // FEATURE_2611_19 / D27 · D28: the master stock did not move → nothing was sent
                .andExpect(jsonPath("$.data.stockPushResults.length()").value(0));

        // 2609_74/D4: the rename guard is gone — a market-registered option can be renamed.
        String rename = "{\"name\":\"기본2\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":3},"
                + "{\"productId\":" + productId2 + ",\"quantity\":2}]}";
        mockMvc.perform(patch(PATH + "/" + masterId + "/options/" + optionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(rename))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("기본2"))
                .andExpect(jsonPath("$.data.marketRegistered").value(true));
    }

    @Test
    void createOption_missingComponent_returns400() throws Exception {
        // items omit productId2 → subset of the component set
        String body = "{\"name\":\"불완전\",\"items\":[{\"productId\":" + productId1 + ",\"quantity\":1}]}";
        mockMvc.perform(post(PATH + "/" + masterId + "/options")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("FAILURE"));
    }

    @Test
    void update_resendSameComponents_returns200_noUniqueViolation() throws Exception {
        // Regression: PATCH re-sending an unchanged component set does delete + re-insert of the same
        // (master, product) pairs in one transaction. Without a flush between them, Hibernate runs the
        // INSERTs before the entity DELETEs and hits the UQ_MPC unique index (was a 500).
        String body = "{\"componentProductIds\":[" + productId1 + "," + productId2 + "]}";
        mockMvc.perform(patch(PATH + "/" + masterId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.components.length()").value(2));
    }

    /** FEATURE_2612_13 / D84: the controller propagates only after the service (and its transaction) returned. */
    @Test
    void update_propagatesAfterTheServiceReturns() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean serviceReturned = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicBoolean recorded = new java.util.concurrent.atomic.AtomicBoolean(false);
        doAnswer(inv -> {
            Object r = inv.callRealMethod();
            serviceReturned.set(true);
            return r;
        }).when(masterProductService).updateMasterProduct(eq(masterId), any());
        doAnswer(inv -> {
            recorded.set(serviceReturned.get());
            return inv.callRealMethod();
        }).when(masterPropagationService).propagate(masterId);

        mockMvc.perform(patch(PATH + "/" + masterId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"바뀐 이름\"}"))
                .andExpect(status().isOk());

        verify(masterPropagationService, times(1)).propagate(masterId);
        assertThat(recorded.get()).isTrue();
    }

    // ------------------------------------------------------------- standard category (single, 44)

    @Test
    void setCategory_noToken_returns401() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/category")
                        .contentType(MediaType.APPLICATION_JSON).content(categoryBody()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void setCategory_userToken_returns403() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/category")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(categoryBody()))
                .andExpect(status().isForbidden());
    }

    @Test
    void setCategory_thenGet_adminToken_returns200() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/category")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(categoryBody()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categoryId").value(categoryId))
                .andExpect(jsonPath("$.data.categoryName").value("신발"));

        mockMvc.perform(get(PATH + "/" + masterId + "/category")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categoryId").value(categoryId));
    }

    @Test
    void setCategory_leafMappedToNaverOnly_adminToken_returns200() throws Exception {
        // 2610_05/D29: a mapping on any platform is enough — no Coupang mapping needed.
        Category naverOnly = categoryRepository.save(Category.builder().name("네이버전용").build());
        categoryMappingRepository.save(CategoryMapping.builder()
                .category(naverOnly).platform(Platform.NAVER).platformCategoryId("50000803").build());

        mockMvc.perform(put(PATH + "/" + masterId + "/category")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":" + naverOnly.getId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categoryId").value(naverOnly.getId()));
    }

    @Test
    void setCategory_missingMaster_returns404() throws Exception {
        mockMvc.perform(put(PATH + "/999999/category")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(categoryBody()))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------- own platform category (2610_12 / D40)

    private String ownCategoryBody(String code) {
        return "{\"platform\":\"COUPANG\",\"platformCategoryId\":\"" + code
                + "\",\"platformCategoryName\":\"신발>슬리퍼\"}";
    }

    private void seedCoupangPlatformCategory(String code) {
        platformCategoryRepository.save(PlatformCategory.builder()
                .platform(Platform.COUPANG).code(code).name("슬리퍼")
                .commissionRate(new BigDecimal("0.08")).build());
    }

    @Test
    void platformCategories_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/platform-categories"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void platformCategories_userToken_returns403() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/platform-categories")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(ownCategoryBody("cat-2")))
                .andExpect(status().isForbidden());
    }

    @Test
    void platformCategories_put_get_matrixFollows_delete_adminToken() throws Exception {
        seedCoupangPlatformCategory("cat-2");

        mockMvc.perform(put(PATH + "/" + masterId + "/platform-categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(ownCategoryBody("cat-2")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.platform").value("COUPANG"))
                .andExpect(jsonPath("$.data.platformCategoryId").value("cat-2"))
                .andExpect(jsonPath("$.data.platformCategoryName").value("신발>슬리퍼"));

        mockMvc.perform(get(PATH + "/" + masterId + "/platform-categories")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        // D41 ②: the seeded Coupang cell (no own cell category) now resolves to the master's own row.
        mockMvc.perform(get(PATH + "/" + masterId + "/matrix")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows[?(@.platform=='COUPANG')].cell.categoryCode").value("cat-2"));

        mockMvc.perform(delete(PATH + "/" + masterId + "/platform-categories/COUPANG")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get(PATH + "/" + masterId + "/platform-categories")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void platformCategories_putCodeNotInList_returns400() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/platform-categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(ownCategoryBody("no-such-code")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void platformCategories_setAnotherCategory_dropsTheOwnRows() throws Exception {
        // D42: a different standard category → the own rows are gone.
        seedCoupangPlatformCategory("cat-2");
        mockMvc.perform(put(PATH + "/" + masterId + "/platform-categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(ownCategoryBody("cat-2")))
                .andExpect(status().isOk());
        Category other = categoryRepository.save(Category.builder().name("가방").build());
        categoryMappingRepository.save(CategoryMapping.builder()
                .category(other).platform(Platform.NAVER).platformCategoryId("50000803").build());

        mockMvc.perform(put(PATH + "/" + masterId + "/category")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":" + other.getId() + "}"))
                .andExpect(status().isOk());

        mockMvc.perform(get(PATH + "/" + masterId + "/platform-categories")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ------------------------------------------------------------- tags (33)

    @Test
    void updateTags_noToken_returns401() throws Exception {
        mockMvc.perform(patch(PATH + "/" + masterId + "/tags")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"tags\":[\"신상\"]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void updateTags_adminToken_returns200Deduped() throws Exception {
        // Duplicate "신상" collapses (order-preserving dedup) → 2 tags exposed as current value.
        mockMvc.perform(patch(PATH + "/" + masterId + "/tags")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"tags\":[\"신상\",\"신상\",\"봄\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.tags.length()").value(2))
                .andExpect(jsonPath("$.data.tags[0]").value("신상"))
                .andExpect(jsonPath("$.data.tags[1]").value("봄"));
    }

    // ------------------------------------------------------------- 옵션확인 suffix (69)

    @Test
    void updateRegistrationNameSuffix_adminToken_savesReplaceValues_blankToNull() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/registration-name-suffix")
                        .header("Authorization", "Bearer " + adminToken).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", false, "suffix", "옵션참고"))))
                .andExpect(status().isOk());
        MasterProduct saved = masterProductRepository.findById(masterId).orElseThrow();
        assertThat(saved.getOptionCheckSuffixEnabled()).isFalse();
        assertThat(saved.getOptionCheckSuffix()).isEqualTo("옵션참고");

        // Replace with a blank suffix (enabled omitted) → suffix normalized to null (inherit).
        mockMvc.perform(put(PATH + "/" + masterId + "/registration-name-suffix")
                        .header("Authorization", "Bearer " + adminToken).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Collections.singletonMap("suffix", "  "))))
                .andExpect(status().isOk());
        assertThat(masterProductRepository.findById(masterId).orElseThrow().getOptionCheckSuffix()).isNull();
    }

    // ------------------------------------------------------------- shipping override (75)

    @Test
    void updateShippingOverride_userToken_returns403() throws Exception {
        mockMvc.perform(patch(PATH + "/" + masterId + "/shipping-override")
                        .header("Authorization", "Bearer " + userToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"override\":{\"deliveryMethod\":\"MAKE_ORDER\"}}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void updateShippingOverride_noToken_returns401() throws Exception {
        mockMvc.perform(patch(PATH + "/" + masterId + "/shipping-override")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"override\":{\"deliveryMethod\":\"MAKE_ORDER\"}}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void updateShippingOverride_adminToken_savesAndPrefills() throws Exception {
        mockMvc.perform(patch(PATH + "/" + masterId + "/shipping-override")
                        .header("Authorization", "Bearer " + adminToken).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "override", Map.of("deliveryMethod", "MAKE_ORDER", "deliveryCharge", "3000")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.shippingOverride.deliveryMethod").value("MAKE_ORDER"))
                .andExpect(jsonPath("$.data.shippingOverride.deliveryCharge").value("3000"));
        Map<String, String> saved = masterProductRepository.findById(masterId).orElseThrow().getShippingOverride();
        assertThat(saved).containsEntry("deliveryMethod", "MAKE_ORDER").containsEntry("deliveryCharge", "3000");
    }

    // MUST-KEEP (level constraint): a place key on the MASTER override is silently dropped (channel-level only).
    @Test
    void updateShippingOverride_placeKeyOnMaster_silentlyDropped() throws Exception {
        mockMvc.perform(patch(PATH + "/" + masterId + "/shipping-override")
                        .header("Authorization", "Bearer " + adminToken).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "override", Map.of("outboundShippingPlaceCode", "OUT-9",
                                        "deliveryMethod", "MAKE_ORDER")))))
                .andExpect(status().isOk());
        Map<String, String> saved = masterProductRepository.findById(masterId).orElseThrow().getShippingOverride();
        assertThat(saved).containsEntry("deliveryMethod", "MAKE_ORDER")
                .doesNotContainKey("outboundShippingPlaceCode");   // place key dropped, no 400
    }

    @Test
    void updateShippingOverride_missingMaster_returns404() throws Exception {
        mockMvc.perform(patch(PATH + "/999999/shipping-override")
                        .header("Authorization", "Bearer " + adminToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"override\":{\"deliveryMethod\":\"MAKE_ORDER\"}}"))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------- force apply to channels (77)

    @Test
    void applyShippingOverrideToChannels_adminToken_returnsAffectedCount() throws Exception {
        mockMvc.perform(post(PATH + "/" + masterId + "/shipping-override/apply-to-channels")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.affectedChannels").exists());
    }

    @Test
    void applyShippingOverrideToChannels_userToken_returns403() throws Exception {
        mockMvc.perform(post(PATH + "/" + masterId + "/shipping-override/apply-to-channels")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void applyShippingOverrideToChannels_noToken_returns401() throws Exception {
        mockMvc.perform(post(PATH + "/" + masterId + "/shipping-override/apply-to-channels"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void applyShippingOverrideToChannels_missingMaster_returns404() throws Exception {
        mockMvc.perform(post(PATH + "/999999/shipping-override/apply-to-channels")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void applyShippingOverrideToChannels_emptyListingIds_appliesToAll() throws Exception {
        // 79: the body is optional and an empty selection keeps the original "every channel" behaviour
        mockMvc.perform(post(PATH + "/" + masterId + "/shipping-override/apply-to-channels")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"listingIds\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affectedChannels").exists());
    }

    @Test
    void applyShippingOverrideToChannels_listingIdOutsideMaster_returns400() throws Exception {
        mockMvc.perform(post(PATH + "/" + masterId + "/shipping-override/apply-to-channels")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"listingIds\":[999999]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void updateRegistrationNameSuffix_userToken_returns403() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/registration-name-suffix")
                        .header("Authorization", "Bearer " + userToken).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", true, "suffix", "옵션확인"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void updateRegistrationNameSuffix_missingMaster_returns404() throws Exception {
        mockMvc.perform(put(PATH + "/999999/registration-name-suffix")
                        .header("Authorization", "Bearer " + adminToken).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", true, "suffix", "옵션확인"))))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------- category meta (47)

    /**
     * Set the master's standard category so resolvePlatformCategoryCode succeeds. The COUPANG mapping (with a
     * linked PlatformCategory FK) is already created in {@code @BeforeEach} — adding another here would violate
     * UNIQUE(category_id, platform).
     */
    private void prepareMeta() {
        Category category = categoryRepository.findById(categoryId).orElseThrow();
        MasterProduct master = masterProductRepository.findById(masterId).orElseThrow();
        masterProductRepository.save(master.toBuilder().category(category).build());
    }

    @Test
    void categoryMeta_noToken_returns401() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/category-meta?platform=COUPANG"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void categoryMeta_userToken_returns403() throws Exception {
        mockMvc.perform(get(PATH + "/" + masterId + "/category-meta?platform=COUPANG")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void categoryMeta_adminToken_returns200_emptySchemaTolerated() throws Exception {
        prepareMeta();
        // The mocked client returns null → the adapter tolerates it as an empty schema → still 200.
        mockMvc.perform(get(PATH + "/" + masterId + "/category-meta?platform=COUPANG")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.attributes").isArray())
                .andExpect(jsonPath("$.data.values").exists());
    }

    @Test
    void categoryMeta_missingMaster_returns404() throws Exception {
        mockMvc.perform(get(PATH + "/999999/category-meta?platform=COUPANG")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void categoryAttributes_noToken_returns401() throws Exception {
        mockMvc.perform(patch(PATH + "/" + masterId + "/category-attributes")
                        .contentType(MediaType.APPLICATION_JSON).content(attributesBody()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void categoryAttributes_userToken_returns403() throws Exception {
        mockMvc.perform(patch(PATH + "/" + masterId + "/category-attributes")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(attributesBody()))
                .andExpect(status().isForbidden());
    }

    @Test
    void categoryAttributes_adminToken_returns200() throws Exception {
        mockMvc.perform(patch(PATH + "/" + masterId + "/category-attributes")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(attributesBody()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        // flush: the service saves a toBuilder() copy (a merge), so without this findById just
        // returns the managed first-level-cache entity and the column round-trip is not proven.
        masterProductRepository.flush();
        assertThat(masterProductRepository.findById(masterId).orElseThrow().getCategoryNoticeGroup())
                .isEqualTo("가공식품");
    }

    @Test
    void categoryAttributes_missingMaster_returns404() throws Exception {
        mockMvc.perform(patch(PATH + "/999999/category-attributes")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(attributesBody()))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------- 2609_22/D4: [옵션명 일괄 적용]

    @Test
    void applyOptionNames_noToken_returns401() throws Exception {
        mockMvc.perform(post(PATH + "/" + masterId + "/options/apply-names"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void applyOptionNames_userToken_returns403() throws Exception {
        mockMvc.perform(post(PATH + "/" + masterId + "/options/apply-names")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void applyOptionNames_adminToken_returns200WithCounts() throws Exception {
        mockMvc.perform(post(PATH + "/" + masterId + "/options/apply-names")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.updatedCells").exists())
                .andExpect(jsonPath("$.data.updatedOptions").exists())
                .andExpect(jsonPath("$.data.warnings").isArray());
    }

    @Test
    void applyOptionNames_missingMaster_returns404() throws Exception {
        mockMvc.perform(post(PATH + "/999999/options/apply-names")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------- composition replace (2609_64)

    @Test
    void composition_noToken_returns401() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/composition")
                        .contentType(MediaType.APPLICATION_JSON).content(compositionBody()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void composition_userToken_returns403() throws Exception {
        mockMvc.perform(put(PATH + "/" + masterId + "/composition")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(compositionBody()))
                .andExpect(status().isForbidden());
    }

    @Test
    void composition_adminToken_replacesComposition() throws Exception {
        // Real DB: the seeded master owns {product1, product2} and has no master option yet, so this proves
        // the component swap and the option creation land in one request.
        mockMvc.perform(put(PATH + "/" + masterId + "/composition")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(compositionBody()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.components.length()").value(2))
                .andExpect(jsonPath("$.data.components[?(@.productId==" + productId1 + ")]").exists())
                .andExpect(jsonPath("$.data.components[?(@.productId==" + productId3 + ")]").exists())
                .andExpect(jsonPath("$.data.options.length()").value(1))
                .andExpect(jsonPath("$.data.options[0].name").value("1세트"))
                .andExpect(jsonPath("$.data.options[0].items.length()").value(2))
                .andExpect(jsonPath("$.data.options[0].items[?(@.productId==" + productId3
                        + ")].quantity").value(2));
    }

    /** {product1, product3} — different from the seeded master's own set, so the 2609_46 guard stays out. */
    private String compositionBody() {
        return "{\"componentProductIds\":[" + productId1 + "," + productId3 + "],"
                + "\"options\":[{\"name\":\"1세트\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":1},"
                + "{\"productId\":" + productId3 + ",\"quantity\":2}]}]}";
    }

    private String attributesBody() {
        return "{\"attributes\":{\"원산지\":\"국내산\"},\"notices\":{},\"noticeGroup\":\"가공식품\"}";
    }

    private String categoryBody() {
        return "{\"categoryId\":" + categoryId + "}";
    }

    /** 84: a master must be created with at least one option covering the full component set. */
    /** {product1, product3} — deliberately NOT the seeded master's set, so the 2609_46 guard stays out. */
    private String createMasterBody() {
        return "{\"name\":\"신규마스터\",\"componentProductIds\":[" + productId1 + "," + productId3 + "],"
                + "\"options\":[{\"name\":\"1세트\",\"items\":["
                + "{\"productId\":" + productId1 + ",\"quantity\":1},"
                + "{\"productId\":" + productId3 + ",\"quantity\":1}]}]}";
    }

    // ------------------------------------------------------------- hard delete (2609_72)

    /**
     * 🔴 이 조각의 유일한 실DB 안전망 — 자식 전종류를 만들어 넣고 FK 를 실제로 밟는다.
     * 목 테스트는 순서만 보고, H2 에는 {@code ON DELETE SET NULL} 이 없다.
     */
    @Test
    void deleteMaster_unregisteredOnly_hardDeletesMasterAndChildren() throws Exception {
        Seller seller = sellerRepository.findAll().get(0);
        Product product1 = productRepository.findById(productId1).orElseThrow();

        MasterProduct target = masterProductRepository.save(MasterProduct.builder()
                .name("삭제대상").active(true).build());
        Long newId = target.getId();
        componentRepository.save(MasterProductComponent.builder()
                .masterProduct(target).product(product1).build());
        MasterProductOption option = masterProductOptionRepository.save(MasterProductOption.builder()
                .masterProduct(target).name("1세트").build());
        masterProductOptionItemRepository.save(
                MasterProductOptionItem.builder().option(option).product(product1).quantity(1).build());
        MasterProductImage image = masterProductImageRepository.save(MasterProductImage.builder()
                .masterProduct(target).sortOrder(0).imageUrl("http://x/y.jpg").build());
        masterImageZoneAssignmentRepository.save(MasterImageZoneAssignment.builder()
                .image(image).zoneId(MasterImageZoneAssignment.SOURCE_ZONE).sortOrder(0).build());
        ProductListing cell = productListingRepository.save(ProductListing.builder()
                .platform(Platform.COUPANG).platformProductId(null).status(ListingStatus.DRAFT)
                .name("미전송셀").seller(seller).masterProduct(target).build());
        productListingOptionRepository.save(ProductListingOption.builder()
                .productListing(cell).optionName("1세트").masterProductOption(option)
                .sellingPrice(new BigDecimal("1000")).build());

        mockMvc.perform(delete(PATH + "/" + newId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        // ⚠️ 이 클래스는 @Transactional 이라 벌크 삭제(@Modifying) 행은 1차 캐시에 남는다 — findById 로는
        //    지워진 것이 보이지 않는다. 그래서 전부 DB 를 다시 읽는 조회 쿼리로 단언한다.
        assertThat(masterProductRepository.findScopedById(newId)).isEmpty();
        assertThat(componentRepository.findByMasterProductId(newId)).isEmpty();
        assertThat(masterProductOptionRepository.findByMasterProductId(newId)).isEmpty();
        assertThat(masterProductOptionItemRepository.findByOptionId(option.getId())).isEmpty();
        assertThat(masterProductImageRepository.findByMasterProductIdOrderBySortOrderAsc(newId)).isEmpty();
        assertThat(masterImageZoneAssignmentRepository
                .findByImage_MasterProductIdOrderByZoneIdAscSortOrderAsc(newId)).isEmpty();
        assertThat(productListingRepository.findByMasterProductId(newId)).isEmpty();
        assertThat(productListingOptionRepository.findByProductListingId(cell.getId())).isEmpty();
    }

    @Test
    void deleteMaster_marketRegisteredCell_returns409() throws Exception {
        // 시드 셀은 platformProductId = "X" 라 가드에 걸린다.
        mockMvc.perform(delete(PATH + "/" + masterId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("연결 해제")));

        assertThat(masterProductRepository.findById(masterId)).isPresent();
    }

    @Test
    void deleteMaster_userToken_returns403() throws Exception {
        mockMvc.perform(delete(PATH + "/" + masterId)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }
}
