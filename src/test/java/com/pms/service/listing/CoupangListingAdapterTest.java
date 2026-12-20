package com.pms.service.listing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pms.domain.Category;
import com.pms.domain.GeneratedProductData;
import com.pms.domain.ListingMarketValueGroup;
import com.pms.domain.ListingStatus;
import com.pms.domain.ListingUpdateItem;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Platform;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.dto.response.ListingUpdatePreviewResponse;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.service.MasterChannelConfigService;
import com.pms.service.MasterProductService;
import com.pms.service.RegistrationNameGenerator;
import com.pms.service.listing.category.CategoryAttribute;
import com.pms.service.listing.category.CategoryMetaSchema;
import com.pms.service.listing.category.CategoryNotice;
import com.pms.service.listing.category.CoupangCategoryMeta;
import com.pms.service.listing.shipping.ResolvedShippingConfig;
import com.pms.service.listing.shipping.CoupangShippingConfigResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.endsWith;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Coupang adapter (FEATURE_2608_06 / 3c): register returns the parsed sellerProductId; fetchStatus maps the
 * market statusName → ListingStatus and parses per-option ids. ObjectMapper is real; the HTTP client and the
 * option repo are mocked.
 */
@ExtendWith(MockitoExtension.class)
class CoupangListingAdapterTest {

    @Mock private com.pms.service.coupang.CoupangApiClient client;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
    @Mock private MasterProductOptionRepository masterProductOptionRepository;
    @Mock private CoupangCategoryMeta metaAdapter;
    @Mock private MasterChannelConfigService masterChannelConfigService;
    @Mock private TagMergeService tagMergeService;
    @Mock private RegistrationNameGenerator registrationNameGenerator;
    @Mock private com.pms.service.OptionCheckSuffixResolver optionCheckSuffixResolver;
    @Mock private MasterProductService masterProductService;
    @Mock private CoupangShippingConfigResolver shippingConfigResolver;
    @Mock private com.pms.repository.ListingMarketImageRepository marketImageRepository;
    @org.mockito.Spy private ObjectMapper objectMapper = new ObjectMapper();
    @InjectMocks private CoupangListingAdapter adapter;

    @BeforeEach
    void metaDefault() {
        // buildPayload derives the notice group map from getMeta unconditionally (61); default = empty schema so
        // register tests without notices don't NPE. The notice test overrides this with a "cat-1" group.
        lenient().when(metaAdapter.getMeta(any(), anyString()))
                .thenReturn(new CategoryMetaSchema(List.of(), List.of()));
        // 73/75: buildPayload requires the resolved shipping config; default = a fully-populated one so register
        // tests pass. The "배송설정 미완료" tests override this with an all-null / partial resolved config.
        lenient().when(shippingConfigResolver.resolve(any())).thenReturn(fullResolved());
    }

    private ProductListing cell() {
        return ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789")
                .category(Category.builder().platformCategoryId("cat-1").build())
                .build();
    }

    private MarketplaceAccount acct() {
        // 73: vendorUserId (WING login id) is register-required.
        return MarketplaceAccountFixture.coupangStubBuilder("V1", "wing-user")
                .isActive(true).build();
    }

    /**
     * 2609_45/D10: the adapter now asks the resolver for {code, own} in one call. {@code own=false} = the cell
     * follows the master category, which is what every pre-existing test assumes (merge base intact).
     */
    private MasterChannelConfigService.ChannelCategory channelCategory(String code, boolean own) {
        return new MasterChannelConfigService.ChannelCategory(
                com.pms.domain.PlatformCategory.builder().platform(Platform.COUPANG).code(code).build(), own);
    }

    /** A fully-populated resolved shipping config (75) — no missing required field. extraInfoMessage null. */
    private ResolvedShippingConfig fullResolved() {
        return new ResolvedShippingConfig(
                "OUT-1",
                "RC-1", "반품담당", "021234567", "06000", "서울시", "1층",
                new BigDecimal("2500"), new BigDecimal("2500"),
                "SEQUENCIAL", "KGB", "FREE", new BigDecimal("0"), null, "N", "NOT_UNION_DELIVERY",
                null);
    }

    @Test
    void register_parsesSellerProductIdFromResponse() {
        lenient().when(productListingOptionRepository.findByProductListingId(100L))
                .thenReturn(List.of(ProductListingOption.builder().optionName("1세트")
                        .sellingPrice(new BigDecimal("6000")).build()));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        // Category code now comes from the master's standard category × platform mapping (44).
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any()))
                .willReturn("{\"code\":\"SUCCESS\",\"data\":987654321}");

        String sellerProductId = adapter.register(cell(), gen, acct());

        assertThat(sellerProductId).isEqualTo("987654321");
        // displayCategoryCode = resolveChannelCategory result (44 → 2609_45/D9).
        assertThat(payload.getValue()).contains("\"displayCategoryCode\":\"cat-1\"");
    }

    @Test
    void register_usesPerChannelGeneratedRegistrationNameForSellerProductName() {
        // 67: with no stored 「등록상품명」 (FEATURE_2611_11 / D4), sellerProductName is the auto-generated per-channel name.
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨").build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        // 2609_22/D7: the generator receives the cell's active option ROWS (it resolves the master option
        // through each row's FK, and falls back to the cell BOM for a channel-only option).
        given(registrationNameGenerator.generate(eq(master), anyList(), any()))
                .willReturn("노브랜드 생수 x 6");

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        assertThat(payload.getValue()).contains("\"sellerProductName\":\"노브랜드 생수 x 6\"");
    }

    // 47/59: attributes + notices are assembled PER item (vendorItem) = merge(master, option). Option A
    // overrides 원산지; option B has no override → master value. No payload-level attributes.
    @Test
    void register_payloadItemsCarryMergedCategoryAttributesAndNotices() throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨")
                .categoryAttributes(Map.of("원산지", "국내산"))
                .categoryNotices(Map.of("제품소재", "면 100%")).build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).build();
        // 2609_22/D1: option A is LINKED to master option 5; option B carries no link (channel-only, D2) →
        // it has no master option override, so it falls back to the master's shared value.
        MasterProductOption moA = MasterProductOption.builder().id(5L).name("A")
                .categoryAttributes(Map.of("원산지", "수입산")).build();
        ProductListingOption optA = ProductListingOption.builder().id(1L).optionName("A")
                .masterProductOption(moA)
                .sellingPrice(new BigDecimal("6000")).active(true).build();
        ProductListingOption optB = ProductListingOption.builder().id(2L).optionName("B")
                .sellingPrice(new BigDecimal("6000")).active(true).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(optA, optB));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of(moA));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        // 61: the notice group (noticeCategoryName) is derived from the category meta for this code.
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(), List.of(new CategoryNotice("제품소재", "제품소재", true, "의류"))));

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("attributes").isMissingNode()).isTrue();  // moved to per-item
        JsonNode itemA = json.path("items").get(0);
        JsonNode itemB = json.path("items").get(1);
        assertThat(itemA.path("attributes").get(0).path("attributeValueName").asText()).isEqualTo("수입산");
        assertThat(itemA.path("notices").get(0).path("content").asText()).isEqualTo("면 100%");
        // 61: every notice item carries the required noticeCategoryName group.
        assertThat(itemA.path("notices").get(0).path("noticeCategoryName").asText()).isEqualTo("의류");
        assertThat(itemB.path("attributes").get(0).path("attributeValueName").asText()).isEqualTo("국내산");
    }

    // 총 수량 must equal 개당 수량 × 수량; a stored 총 수량 equal to 수량 (old screens) is recomputed at send time.
    @Test
    void withUsableUnitCase_matchesListedUnitIgnoringCase() {
        List<String> volume = List.of("L", "ml");
        assertThat(CoupangListingAdapter.withUsableUnitCase("2.1l", volume)).isEqualTo("2.1L");
        assertThat(CoupangListingAdapter.withUsableUnitCase("500ML", volume)).isEqualTo("500ml");
        assertThat(CoupangListingAdapter.withUsableUnitCase("500ml", volume)).isEqualTo("500ml");
        // no case-insensitive match / bare number / no list → unchanged
        assertThat(CoupangListingAdapter.withUsableUnitCase("2cc", volume)).isEqualTo("2cc");
        assertThat(CoupangListingAdapter.withUsableUnitCase("4", volume)).isEqualTo("4");
        assertThat(CoupangListingAdapter.withUsableUnitCase("2.1l", List.of())).isEqualTo("2.1l");
        assertThat(CoupangListingAdapter.withUsableUnitCase("비건", List.of("개"))).isEqualTo("비건");
    }

    @Test
    void withConsistentGrandTotal_recomputesFromPerUnitTimesQuantity() {
        Map<String, String> sent = CoupangListingAdapter.withConsistentGrandTotal(new java.util.LinkedHashMap<>(
                Map.of("수량", "2", "총 수량", "2", "개당 수량", "12", "최소 중량", "1.3g")));
        assertThat(sent).containsEntry("총 수량", "24").containsEntry("수량", "2").containsEntry("개당 수량", "12");
        // No 총 수량 → nothing added; non-count input → sent unchanged.
        assertThat(CoupangListingAdapter.withConsistentGrandTotal(Map.of("수량", "2", "개당 수량", "12")))
                .doesNotContainKey("총 수량");
        assertThat(CoupangListingAdapter.withConsistentGrandTotal(Map.of("수량", "2", "총 수량", "2", "개당 수량", "약 12")))
                .containsEntry("총 수량", "2");
        assertThat(CoupangListingAdapter.withConsistentGrandTotal(Map.of("수량", "2개", "총 수량", "2개", "개당 수량", "12개")))
                .containsEntry("총 수량", "24");
    }

    // 2026-10-07 tea category: 개당 수량 basic unit 개 is not among usableUnits (개입/EA) → send 개입;
    // a stored 총 수량 is sent even when the meta marks it OPTIONAL (2026-10-16: Coupang rejected the update without it).
    @Test
    void register_usesAcceptedUnitAndKeepsOptionalGrandTotal() throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨").build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        MasterProductOption mo = MasterProductOption.builder().id(5L).name("2")
                .categoryAttributes(new java.util.LinkedHashMap<>(Map.of(
                        "수량", "2", "총 수량", "2", "개당 수량", "12", "최소 중량", "1.3g"))).build();
        ProductListingOption opt = ProductListingOption.builder().id(1L).optionName("2")
                .masterProductOption(mo).sellingPrice(new BigDecimal("6000")).active(true).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(opt));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of(mo));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(List.of(
                new CategoryAttribute("개당 수량", true, "NUMBER", List.of(), "개", null, List.of("개입", "EA")),
                new CategoryAttribute("수량", true, "NUMBER", List.of(), "개", null, List.of("개")),
                new CategoryAttribute("총 수량", false, "NUMBER", List.of(), "개", null, List.of("개")),
                new CategoryAttribute("최소 중량", true, "NUMBER", List.of(), "g", "1", List.of("g", "kg"))),
                List.of()));
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        Map<String, String> sent = new java.util.HashMap<>();
        for (JsonNode a : objectMapper.readTree(payload.getValue()).path("items").get(0).path("attributes")) {
            sent.put(a.path("attributeTypeName").asText(), a.path("attributeValueName").asText());
        }
        assertThat(sent).containsEntry("개당 수량", "12개입").containsEntry("수량", "2개")
                .containsEntry("최소 중량", "1.3g").containsEntry("총 수량", "24개");
    }

    @Test
    void categoryAttribute_sendUnit_fallsBackToFirstUsableUnit() {
        assertThat(new CategoryAttribute("개당 수량", true, "NUMBER", List.of(), "개", null, List.of("개입", "EA"))
                .sendUnit()).isEqualTo("개입");
        assertThat(new CategoryAttribute("최소 중량", true, "NUMBER", List.of(), "g", null, List.of("g", "kg"))
                .sendUnit()).isEqualTo("g");
        assertThat(new CategoryAttribute("수량", true, "NUMBER", List.of(), "개").sendUnit()).isEqualTo("개");
        assertThat(new CategoryAttribute("동물종류", false, "TEXT", List.of(), null).sendUnit()).isNull();
    }

    // FEATURE_2610_37 / D21: a rejected register (no data) is a 400 with Coupang's message — no longer a 500.
    @Test
    void register_rejectedWithoutData_throws400WithCoupangMessage() {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨").build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        MasterProductOption mo = MasterProductOption.builder().id(5L).name("A")
                .categoryAttributes(Map.of("최소 중량", "11.33g")).build();
        ProductListingOption opt = ProductListingOption.builder().id(1L).optionName("A")
                .masterProductOption(mo).sellingPrice(new BigDecimal("6000")).active(true).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(opt));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of(mo));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(List.of(), List.of()));
        given(client.post(anyString(), anyString(), any())).willReturn(
                "{\"code\":\"ERROR\",\"message\":\"유효하지 않은 구매 옵션 값 혹은 단위가 존재합니다.\",\"data\":null}");

        assertThatThrownBy(() -> adapter.register(cell, gen, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("쿠팡이 상품 등록을 거부했습니다: 유효하지 않은 구매 옵션 값 혹은 단위가 존재합니다.");
    }

    // FEATURE_2610_37 / D21: a 4xx rejection that is not retried is a 400 with Coupang's message too.
    @Test
    void register_rejected4xx_throws400WithCoupangMessage() {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(client.post(anyString(), anyString(), any())).willThrow(HttpClientErrorException.create(
                HttpStatus.BAD_REQUEST, "Bad Request", HttpHeaders.EMPTY,
                "{\"code\":\"ERROR\",\"message\":\"아이템의 속성값을 입력하지 않았습니다.\"}".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();

        assertThatThrownBy(() -> adapter.register(cell(), gen, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("쿠팡이 상품 등록을 거부했습니다: 아이템의 속성값을 입력하지 않았습니다.");
    }

    // FEATURE_2610_37 / D21: a 5xx stays the client's exception.
    @Test
    void register_server5xx_isRethrown() {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(client.post(anyString(), anyString(), any())).willThrow(HttpServerErrorException.create(
                HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", HttpHeaders.EMPTY,
                "{}".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();

        assertThatThrownBy(() -> adapter.register(cell(), gen, acct()))
                .isInstanceOf(HttpServerErrorException.class);
    }

    // 61: a notice detail with no group mapping (unknown/legacy key) is skipped — the item carries no notices.
    @Test
    void register_noticeWithoutGroupMapping_isSkipped() throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨")
                .categoryNotices(Map.of("미매핑detail", "x")).build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).build();
        ProductListingOption optA = ProductListingOption.builder().id(1L).optionName("A")
                .sellingPrice(new BigDecimal("6000")).active(true).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(optA));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        // Meta only knows "제품소재" → "미매핑detail" has no group → skipped.
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(), List.of(new CategoryNotice("제품소재", "제품소재", true, "의류"))));

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        JsonNode itemA = objectMapper.readTree(payload.getValue()).path("items").get(0);
        assertThat(itemA.path("notices").isMissingNode()).isTrue();
    }

    // 42: register payload items[] = active options only (inactive excluded).
    @Test
    void register_payloadItems_onlyActiveOptions() {
        ProductListingOption active1 = ProductListingOption.builder().id(1L).optionName("A")
                .sellingPrice(new BigDecimal("6000")).active(true).build();
        ProductListingOption inactive = ProductListingOption.builder().id(2L).optionName("B")
                .sellingPrice(new BigDecimal("6000")).active(false).build();
        ProductListingOption active2 = ProductListingOption.builder().id(3L).optionName("C")
                .sellingPrice(new BigDecimal("6000")).active(true).build();
        given(productListingOptionRepository.findByProductListingId(100L))
                .willReturn(List.of(active1, inactive, active2));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());

        assertThat(payload.getValue()).contains("\"itemName\":\"A\"").contains("\"itemName\":\"C\"");
        assertThat(payload.getValue()).doesNotContain("\"itemName\":\"B\"");
    }

    // 63 · FEATURE_2610_36 / D2: SINGLE (1 component) → bundleInfo.bundleType=SINGLE, item carries attributes +
    // unitCount=1.
    @Test
    void register_single_payloadHasSingleWithAttributesAndUnitCount() throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("라벨")
                .categoryAttributes(Map.of("원산지", "국내산")).build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123").masterProduct(master).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("6개입")
                        .sellingPrice(new BigDecimal("12000")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(masterProductService.isBundle(1L)).willReturn(false);   // 1 component → SINGLE
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("bundleInfo").path("bundleType").asText()).isEqualTo("SINGLE");
        assertThat(json.has("bundleType")).isFalse();                       // D2: no top-level key
        JsonNode item = json.path("items").get(0);
        assertThat(item.has("attributes")).isTrue();
        assertThat(item.path("attributes").get(0).has("exposed")).isFalse();   // 2610_38: SINGLE unchanged
        assertThat(item.path("unitCount").asInt()).isEqualTo(1);
    }

    // 63 · FEATURE_2610_36 / D2 · FEATURE_2610_38 / D24: AB (2+ components) → bundleInfo.bundleType=AB, the item
    // carries search options only (exposed=NONE) — the stored purchase option 수량 is dropped; unitCount=1, notices
    // unchanged.
    @Test
    void register_ab_payloadHasAbWithSearchOptionsOnlyUnitCountAndNotices() throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("라벨")
                .categoryAttributes(Map.of("원산지", "국내산", "수량", "4"))
                .categoryNotices(Map.of("제품소재", "면 100%")).build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123").masterProduct(master).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("혼합구성")
                        .sellingPrice(new BigDecimal("20000")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(masterProductService.isBundle(1L)).willReturn(true);   // 2+ components → AB
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        // 61: notices need a noticeCategoryName group mapping to survive the payload — stub it so the AB notice
        // is emitted.
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                abAttributes(), List.of(new CategoryNotice("제품소재", "제품소재", false, "의류"))));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("bundleInfo").path("bundleType").asText()).isEqualTo("AB");
        JsonNode item = json.path("items").get(0);
        assertThat(item.path("attributes")).hasSize(1);
        assertThat(item.path("attributes").get(0).path("attributeTypeName").asText()).isEqualTo("원산지");
        assertThat(item.path("attributes").get(0).path("attributeValueName").asText()).isEqualTo("국내산");
        assertThat(item.path("attributes").get(0).path("exposed").asText()).isEqualTo("NONE");
        assertThat(item.path("unitCount").asInt()).isEqualTo(1);
        assertThat(item.path("notices").get(0).path("content").asText()).isEqualTo("면 100%");
    }

    // 63: master==null (backfill transition) → SINGLE default path (isBundle(null)=false).
    @Test
    void register_masterNull_defaultsToSingle() throws Exception {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());   // cell() has no master

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("bundleInfo").path("bundleType").asText()).isEqualTo("SINGLE");
        assertThat(json.path("items").get(0).path("unitCount").asInt()).isEqualTo(1);
    }

    // FEATURE_2610_38 / D24: an AB master holding purchase-option values only → 400 naming the search options to fill.
    @Test
    void validateRegistrable_ab_withoutSearchOptionValue_throws() {
        MasterProduct master = MasterProduct.builder().id(1L)
                .categoryAttributes(Map.of("수량", "4")).build();   // purchase option only
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        given(masterProductService.isBundle(1L)).willReturn(true);   // 2+ components → AB
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(abAttributes(), List.of()));
        givenOneActiveOption();

        assertThatThrownBy(() -> adapter.validateRegistrable(cell, null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(CoupangListingAdapter.AB_SEARCH_ATTRIBUTE_REQUIRED
                        + "A — 마스터 상세의 쿠팡 카테고리 속성에서 하나를 입력하세요: 원산지");
    }

    // FEATURE_2610_38 / D24: AB does not ask for a required purchase option (수량 empty) once a search option is set.
    @Test
    void validateRegistrable_ab_skipsRequiredPurchaseOption() {
        MasterProduct master = MasterProduct.builder().id(1L)
                .categoryAttributes(Map.of("원산지", "국내산")).build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        given(masterProductService.isBundle(1L)).willReturn(true);
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(abAttributes(), List.of()));
        givenOneActiveOption();

        assertThatCode(() -> adapter.validateRegistrable(cell, null, acct())).doesNotThrowAnyException();
    }

    // 63: validateRegistrable — SINGLE with a required attribute left blank → 400 (schema enforced).
    @Test
    void validateRegistrable_single_enforcesRequiredAttribute() {
        // 93: carries an attribute value unrelated to the schema → the "at least one attribute" guard passes and
        // only the required-attribute guard can fire (the two guards stay distinguishable by message).
        MasterProduct master = MasterProduct.builder().id(1L)
                .categoryAttributes(Map.of("색상", "흰색")).build();   // no value for the required attr
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(new CategoryAttribute("원산지", true, "TEXT", List.of(), null)), List.of()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));

        assertThatThrownBy(() -> adapter.validateRegistrable(cell, null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("필수 카테고리 속성 누락");
    }

    // ⑤: 같은 groupNumber 의 MANDATORY 속성은 **그룹 중 하나만** 채우면 통과한다.
    // 실측 차단(2026-08-30): `최소 중량`·`최소 용량` 이 둘 다 MANDATORY + groupNumber "1" 인데 프론트는
    // 중량/용량을 택1 로 받으므로, 개별 검사하면 어떤 상품도 등록할 수 없었다.
    @Test
    void validateRegistrable_requiredAttributeGroup_satisfiedByOneMember() {
        MasterProduct master = MasterProduct.builder().id(1L)
                .categoryAttributes(Map.of("최소 중량", "100g")).build();   // 용량은 비어 있음
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(new CategoryAttribute("최소 중량", true, "NUMBER", List.of(), "g", "1"),
                        new CategoryAttribute("최소 용량", true, "NUMBER", List.of(), "ml", "1")),
                List.of()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));

        assertThatCode(() -> adapter.validateRegistrable(cell, null, acct()))
                .doesNotThrowAnyException();
    }

    // ⑤: 그룹 전체가 비면 여전히 막는다(완화가 "검사 삭제"가 아님). 메시지는 그룹 구성원을 모두 알려준다.
    @Test
    void validateRegistrable_requiredAttributeGroup_blocksWhenWholeGroupBlank() {
        MasterProduct master = MasterProduct.builder().id(1L)
                .categoryAttributes(Map.of("색상", "흰색")).build();   // 그룹 두 칸 모두 비어 있음
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(new CategoryAttribute("최소 중량", true, "NUMBER", List.of(), "g", "1"),
                        new CategoryAttribute("최소 용량", true, "NUMBER", List.of(), "ml", "1")),
                List.of()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));

        assertThatThrownBy(() -> adapter.validateRegistrable(cell, null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("최소 중량 또는 최소 용량 중 하나");
    }

    // 73: top-level required fields (sale period, vendorUserId, shipping/return/outbound block, requested=true)
    // + item defaults (originalPrice, maximumBuyCount, adultOnly …). images/searchTags/contents at item level.
    @Test
    void register_payloadCarriesRequiredTopLevelAndItemDefaults() throws Exception {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("10000")).originalPrice(new BigDecimal("12500"))
                        .active(true).build()));
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());

        JsonNode json = objectMapper.readTree(payload.getValue());
        // top-level
        assertThat(json.path("requested").asBoolean()).isTrue();   // 108/D1: approval request is the default
        assertThat(json.path("saleEndedAt").asText()).isEqualTo("2099-12-31T23:59:59");
        assertThat(json.has("saleStartedAt")).isTrue();
        assertThat(json.path("vendorUserId").asText()).isEqualTo("wing-user");
        assertThat(json.path("returnCenterCode").asText()).isEqualTo("RC-1");
        assertThat(json.path("outboundShippingPlaceCode").asText()).isEqualTo("OUT-1");
        assertThat(json.path("companyContactNumber").asText()).isEqualTo("021234567");
        assertThat(json.path("remoteAreaDeliverable").asText()).isEqualTo("N");
        // images/searchTags/contents moved off top-level → item level
        assertThat(json.path("images").isMissingNode()).isTrue();
        assertThat(json.path("searchTags").isMissingNode()).isTrue();
        // item defaults
        JsonNode item = json.path("items").get(0);
        assertThat(item.path("originalPrice").asInt()).isEqualTo(12500);
        assertThat(item.path("maximumBuyCount").asInt()).isEqualTo(9999);
        assertThat(item.path("adultOnly").asText()).isEqualTo("EVERYONE");
        assertThat(item.path("taxType").asText()).isEqualTo("TAX");
        assertThat(item.path("parallelImported").asText()).isEqualTo("NOT_PARALLEL_IMPORTED");
        assertThat(item.path("pccNeeded").asBoolean()).isFalse();
        assertThat(item.path("images").get(0).path("imageType").asText()).isEqualTo("REPRESENTATION");
        // 93: contents is an array of {contentsType, contentDetails[{content, detailType}]} — not a raw String.
        assertThat(item.path("contents").isArray()).isTrue();
        assertThat(item.path("contents").get(0).path("contentsType").asText()).isEqualTo("TEXT");
        JsonNode contentDetail = item.path("contents").get(0).path("contentDetails").get(0);
        assertThat(contentDetail.path("content").asText()).isEqualTo("<p>셀</p>");
        assertThat(contentDetail.path("detailType").asText()).isEqualTo("TEXT");
        // 93: certifications is required → NOT_REQUIRED sentinel on every item.
        assertThat(item.path("certifications").get(0).path("certificationType").asText())
                .isEqualTo("NOT_REQUIRED");
        assertThat(item.path("certifications").get(0).path("certificationCode").asText()).isEmpty();
    }

    // 73: originalPrice null on the option → falls back to salePrice.
    @Test
    void register_itemOriginalPriceNull_fallsBackToSalePrice() throws Exception {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("10000")).active(true).build()));   // no originalPrice
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());

        JsonNode item = objectMapper.readTree(payload.getValue()).path("items").get(0);
        assertThat(item.path("originalPrice").asInt()).isEqualTo(10000);
    }

    // 73/75: nothing resolved (no account config, no overrides) → required fields null → 400 before the push.
    @Test
    void register_missingShippingConfig_throws400() {
        given(shippingConfigResolver.resolve(any())).willReturn(
                new ResolvedShippingConfig(null, null, null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null, null));
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();

        assertThatThrownBy(() -> adapter.register(cell(), gen, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("배송설정");
    }

    // 73: a required shipping field left null (after resolution) → 400 naming the missing field.
    @Test
    void register_shippingConfigMissingRequiredField_throws400() {
        given(shippingConfigResolver.resolve(any())).willReturn(new ResolvedShippingConfig(
                "OUT-1", null, "반품담당", "021234567", "06000", "서울시", "1층",
                new BigDecimal("2500"), new BigDecimal("2500"),
                "SEQUENCIAL", "KGB", "FREE", new BigDecimal("0"), null, "N", "NOT_UNION_DELIVERY", null));
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();

        assertThatThrownBy(() -> adapter.register(cell(), gen, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("배송설정")
                .hasMessageContaining("returnCenterCode");
    }

    // 75: extraInfoMessage attached to the top-level payload only when the resolved value is non-blank.
    @Test
    void register_extraInfoMessage_attachedWhenPresent() throws Exception {
        given(shippingConfigResolver.resolve(any())).willReturn(new ResolvedShippingConfig(
                "OUT-1", "RC-1", "반품담당", "021234567", "06000", "서울시", "1층",
                new BigDecimal("2500"), new BigDecimal("2500"),
                "SEQUENCIAL", "KGB", "FREE", new BigDecimal("0"), null, "N", "NOT_UNION_DELIVERY",
                "설치배송입니다"));
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());

        assertThat(objectMapper.readTree(payload.getValue()).path("extraInfoMessage").asText())
                .isEqualTo("설치배송입니다");
    }

    // 75: extraInfoMessage null/blank → key absent from the payload (optional).
    @Test
    void register_extraInfoMessage_absentWhenBlank() throws Exception {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());   // fullResolved() has extraInfoMessage null

        assertThat(objectMapper.readTree(payload.getValue()).path("extraInfoMessage").isMissingNode()).isTrue();
    }

    // 75: 묶음배송(UNION_DELIVERY) + 착불(CHARGE_RECEIVED) at once → Coupang forbids → 400 before the push.
    @Test
    void register_unionDeliveryWithChargeReceived_throws400() {
        given(shippingConfigResolver.resolve(any())).willReturn(new ResolvedShippingConfig(
                "OUT-1", "RC-1", "반품담당", "021234567", "06000", "서울시", "1층",
                new BigDecimal("2500"), new BigDecimal("2500"),
                "SEQUENCIAL", "KGB", "CHARGE_RECEIVED", new BigDecimal("0"), null, "N", "UNION_DELIVERY", null));
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();

        assertThatThrownBy(() -> adapter.register(cell(), gen, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("묶음배송");
    }

    // 73: vendorUserId unset on the account → 400 before the HTTP push.
    @Test
    void register_missingVendorUserId_throws400() {
        MarketplaceAccount noUser = MarketplaceAccountFixture.coupangStubBuilder("V1", null)
                .isActive(true).build();   // no vendorUserId
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();

        assertThatThrownBy(() -> adapter.register(cell(), gen, noUser))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vendorUserId");
    }

    @Test
    void fetchStatus_approved_mapsSellingAndOptionIds() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\","
                        + "\"items\":[{\"itemName\":\"1세트\",\"vendorItemId\":111,\"sellerProductItemId\":222}]}}");

        FetchResult result = adapter.fetchStatus(cell(), acct());

        assertThat(result.status()).isEqualTo(ListingStatus.SELLING);
        assertThat(result.options()).hasSize(1);
        assertThat(result.options().get(0).optionName()).isEqualTo("1세트");
        assertThat(result.options().get(0).vendorItemId()).isEqualTo("111");
        assertThat(result.options().get(0).sellerProductItemId()).isEqualTo("222");
    }

    @Test
    void fetchStatus_underReview_mapsSubmitted() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"심사중\",\"items\":[]}}");

        FetchResult result = adapter.fetchStatus(cell(), acct());

        assertThat(result.status()).isEqualTo(ListingStatus.SUBMITTED);
        assertThat(result.options()).isEmpty();
    }


    @Test
    void fetchStatus_coupangDefault400_becomesRetryableMessage() {
        given(client.get(anyString(), eq(""), any())).willThrow(org.springframework.web.client.HttpClientErrorException.create(
                org.springframework.http.HttpStatus.BAD_REQUEST, "Bad Request", null,
                "{\"code\":\"DEFAULT\",\"message\":\"오류가 발생하였습니다\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                java.nio.charset.StandardCharsets.UTF_8));

        assertThatThrownBy(() -> adapter.fetchStatus(cell(), acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("상품 수정 진행중입니다. 잠시 후 다시 시도해주십시오.");
    }

    @Test
    void fetchStatus_otherCoupang400_isRethrown() {
        given(client.get(anyString(), eq(""), any())).willThrow(org.springframework.web.client.HttpClientErrorException.create(
                org.springframework.http.HttpStatus.BAD_REQUEST, "Bad Request", null,
                "{\"code\":\"ERROR\",\"message\":\"x\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                java.nio.charset.StandardCharsets.UTF_8));

        assertThatThrownBy(() -> adapter.fetchStatus(cell(), acct()))
                .isInstanceOf(org.springframework.web.client.HttpClientErrorException.BadRequest.class);
    }

    @Test
    void fetchStatus_carriesStatusName() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"부분승인완료\","
                        + "\"items\":[{\"itemName\":\"1세트\",\"vendorItemId\":111,\"sellerProductItemId\":222}]}}");

        FetchResult result = adapter.fetchStatus(cell(), acct());

        assertThat(result.status()).isEqualTo(ListingStatus.SELLING);
        assertThat(result.statusName()).isEqualTo("부분승인완료");
    }

    // ---- FEATURE_2610_27 / D13 · D16: the market price read reuses the status GET ----

    @Test
    void readMarketPrices_reusesStatusGet_pairsByPlatformOptionId() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\",\"items\":["
                        + "{\"itemName\":\"1세트\",\"vendorItemId\":111,\"sellerProductItemId\":222,\"salePrice\":12900},"
                        + "{\"itemName\":\"2세트\",\"vendorItemId\":333,\"sellerProductItemId\":444,\"salePrice\":23900}]}}");
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트").sellingPrice(new BigDecimal("12000"))
                        .platformOptionId("111").build(),
                ProductListingOption.builder().id(2L).optionName("새 옵션").sellingPrice(new BigDecimal("5000")).build()));

        FetchResult fetched = adapter.fetchStatus(cell(), acct());
        MarketPrices prices = adapter.readMarketPrices(cell(), acct(), fetched);

        assertThat(prices.byOptionId()).containsOnlyKeys(1L);
        assertThat(prices.byOptionId().get(1L).price()).isEqualByComparingTo("12900");
        verify(client).get(anyString(), eq(""), any());
    }

    // ---------------------------------------------------------------- 2609_74: 심사 사유 조회

    /** Order deliberately shuffled — the newest-first assumption must not be what makes this pass. */
    private static final String MIXED_HISTORY = "{\"code\":\"SUCCESS\",\"data\":["
            + "{\"status\":\"승인반려\",\"comment\":\"옛 사유\",\"createdAt\":\"2026-09-01T10:00:00\"},"
            + "{\"status\":\"심사중\",\"comment\":\"컨텐츠 확인 대기중\",\"createdAt\":\"2026-09-20T10:00:00\"},"
            + "{\"status\":\"승인반려\",\"comment\":\"고시 누락\",\"createdAt\":\"2026-09-10T10:00:00\"}]}";

    @Test
    void fetchReviewNote_rejected_readsNewestRejectionRow() {
        given(client.get(endsWith("/histories"), eq(""), any())).willReturn(MIXED_HISTORY);

        ReviewNote note = adapter.fetchReviewNote(cell(), acct(), "승인반려");

        assertThat(note.state()).isEqualTo(ReviewNote.State.FOUND);
        assertThat(note.text()).isEqualTo("고시 누락");
    }

    @Test
    void fetchReviewNote_partial_readsNewestRowOfAnyStatus() {
        given(client.get(endsWith("/histories"), eq(""), any())).willReturn(MIXED_HISTORY);

        ReviewNote note = adapter.fetchReviewNote(cell(), acct(), "부분승인완료");

        assertThat(note.state()).isEqualTo(ReviewNote.State.FOUND);
        assertThat(note.text()).isEqualTo("컨텐츠 확인 대기중");
    }

    @Test
    void fetchReviewNote_rejectedWithoutRejectionRow_notFound() {
        given(client.get(endsWith("/histories"), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":["
                        + "{\"status\":\"임시저장\",\"comment\":\"판매자 임시저장\",\"createdAt\":\"2026-09-01T10:00:00\"}]}");

        ReviewNote note = adapter.fetchReviewNote(cell(), acct(), "승인반려");

        assertThat(note.state()).isEqualTo(ReviewNote.State.NOT_FOUND);
        assertThat(note.text()).isNull();
    }

    @Test
    void fetchReviewNote_otherStatus_makesNoCall() {
        ReviewNote note = adapter.fetchReviewNote(cell(), acct(), "승인완료");

        assertThat(note).isNull();
        verify(client, never()).get(anyString(), anyString(), any());
    }

    // ---------------------------------------------------------------- 2609_67: 상품명 검색

    /** 목록 응답에는 이미지가 없다(쿠팡 스펙) — 상태는 단건 조회와 같은 {@code mapStatus} 를 쓴다. */
    @Test
    void searchProductsParsesListResponse() {
        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        given(client.get(anyString(), query.capture(), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"nextToken\":\"tok-2\",\"data\":["
                        + "{\"sellerProductId\":222333444,\"sellerProductName\":\"노브랜드 생수 2L 6입\","
                        + "\"brand\":\"노브랜드\",\"statusName\":\"승인완료\","
                        + "\"createdAt\":\"2026-08-01T13:20:11\"},"
                        + "{\"sellerProductId\":222333555,\"sellerProductName\":\"노브랜드 생수 2L 12입\","
                        + "\"statusName\":\"심사중\",\"createdAt\":\"2026-08-02T09:05:40\"}]}");

        ChannelProductPage page = adapter.searchProducts("생수", null, acct());

        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).platformProductId()).isEqualTo("222333444");
        assertThat(page.items().get(0).brand()).isEqualTo("노브랜드");
        assertThat(page.items().get(0).status()).isEqualTo(ListingStatus.SELLING);
        assertThat(page.items().get(0).createdAt()).isEqualTo("2026-08-01T13:20:11");
        assertThat(page.items().get(1).brand()).isNull();
        assertThat(page.items().get(1).status()).isEqualTo(ListingStatus.SUBMITTED);
        assertThat(page.nextToken()).isEqualTo("tok-2");
        // 필수 파라미터가 전부 실렸는지 — vendorId 는 이 목록 API 에서만 필요하다.
        assertThat(query.getValue()).contains("vendorId=V1").contains("sellerProductName=")
                .contains("maxPerPage=50");
    }

    /** 🔴 20자 초과는 조용히 자르지 않는다 — 잘린 줄 모르면 엉뚱한 결과를 보게 된다(마켓 호출 0회). */
    @Test
    void searchProductsRejectsTooLongName() {
        assertThatThrownBy(() -> adapter.searchProducts("가".repeat(21), null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("20자");
        verify(client, never()).get(anyString(), anyString(), any());
    }

    // ---------------------------------------------------------------- 2609_45: import-time attributes/notices

    /** 2609_45/D4 실측 응답: 속성은 items[] 마다 오고 attributeValueName 에 단위가 붙어 있다. */
    private static final String IMPORT_WITH_ATTRIBUTES =
            "{\"code\":\"SUCCESS\",\"data\":{\"sellerProductName\":\"생수\",\"displayCategoryCode\":\"73170\","
                    + "\"statusName\":\"승인완료\",\"items\":[{\"itemName\":\"6입\",\"vendorItemId\":8123,"
                    + "\"sellerProductItemId\":9123,\"salePrice\":12900,\"maximumBuyCount\":85,"
                    + "\"attributes\":["
                    + "{\"attributeTypeName\":\"수량\",\"attributeValueName\":\"6개\"},"
                    + "{\"attributeTypeName\":\"개당 중량\",\"attributeValueName\":\"1.5kg\"},"
                    + "{\"attributeTypeName\":\"식품 프리미엄\",\"attributeValueName\":\"비건\"},"
                    + "{\"attributeTypeName\":\"동물종류\",\"attributeValueName\":\"\"}],"
                    + "\"notices\":[{\"noticeCategoryName\":\"가공식품\",\"noticeCategoryDetailName\":\"제품명\","
                    + "\"content\":\"상품 상세페이지 참조\"},"
                    + "{\"noticeCategoryName\":\"가공식품\",\"noticeCategoryDetailName\":\"생산자\","
                    + "\"content\":\"\"}]}]}}";

    /**
     * 🔴 2609_45/D4 단위 왕복 가드. 저장 규약은 "숫자만" 이므로 값의 후행 문자열이 그 속성의 basicUnit 과
     * <b>정확히 같을 때만</b> 떼고(`"6개"`→`"6"`), 다르면 원문 그대로 둔다(`"1.5kg"`, basicUnit=g — 떼면
     * 1.5g 이 되어 뜻이 바뀐다). 숫자가 아닌 값은 언제나 원문, 빈 값은 버린다.
     */
    @Test
    void fetchProduct_stripsBasicUnitOnlyWhenItMatches() {
        given(client.get(anyString(), eq(""), any())).willReturn(IMPORT_WITH_ATTRIBUTES);
        given(metaAdapter.getMeta(any(), eq("73170"))).willReturn(new CategoryMetaSchema(List.of(
                new CategoryAttribute("수량", true, "NUMBER", List.of(), "개"),
                new CategoryAttribute("개당 중량", true, "NUMBER", List.of(), "g"),
                new CategoryAttribute("식품 프리미엄", false, "SELECT", List.of("비건"), null)), List.of()));

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        ImportedProduct.Option option = product.options().get(0);
        assertThat(option.attributes()).containsOnly(
                Map.entry("수량", "6"),           // basicUnit 과 같은 접미사 → 뗀다
                Map.entry("개당 중량", "1.5kg"),   // basicUnit(g) 과 다른 단위 → 원문 그대로
                Map.entry("식품 프리미엄", "비건")); // 숫자가 아니면 언제나 원문 (빈 값은 버려졌다)
        assertThat(option.notices()).containsExactly(Map.entry("제품명", "상품 상세페이지 참조"));
        assertThat(product.noticeGroup()).isEqualTo("가공식품");
        assertThat(product.categoryCode()).isEqualTo("73170");
    }

    /** 🔴 왕복의 반대 방향: 저장된 "6" 은 전송 시 다시 "6개" 가 되고, "1.5kg" 는 그대로 나간다. */
    @Test
    void register_reattachesBasicUnitToStoredNumber() throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("라벨")
                .categoryAttributes(Map.of("수량", "6", "개당 중량", "1.5kg")).build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123").masterProduct(master).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("6입")
                        .sellingPrice(new BigDecimal("12900")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(masterProductService.isBundle(1L)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("73170", false));
        given(metaAdapter.getMeta(any(), eq("73170"))).willReturn(new CategoryMetaSchema(List.of(
                new CategoryAttribute("수량", true, "NUMBER", List.of(), "개"),
                new CategoryAttribute("개당 중량", true, "NUMBER", List.of(), "g")), List.of()));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        JsonNode attributes = objectMapper.readTree(payload.getValue()).path("items").get(0).path("attributes");
        Map<String, String> byName = new java.util.LinkedHashMap<>();
        attributes.forEach(a -> byName.put(a.path("attributeTypeName").asText(),
                a.path("attributeValueName").asText()));
        assertThat(byName).containsEntry("수량", "6개").containsEntry("개당 중량", "1.5kg");
    }

    /**
     * 2609_45: 단위를 뗄 후보가 없으면 카테고리 메타를 부르지 않는다 — fetchStatus 가 같은 메서드를 타므로
     * 무조건 조회하면 승인 새로고침마다 쿠팡 GET 이 2배가 된다.
     */
    @Test
    void fetchProduct_noUnitCandidate_skipsMetaLookup() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"displayCategoryCode\":\"73170\",\"statusName\":\"승인완료\","
                        + "\"items\":[{\"itemName\":\"6입\",\"vendorItemId\":8123,\"salePrice\":12900,"
                        + "\"attributes\":[{\"attributeTypeName\":\"식품 프리미엄\","
                        + "\"attributeValueName\":\"비건\"}]}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        assertThat(product.options().get(0).attributes()).containsExactly(Map.entry("식품 프리미엄", "비건"));
        verify(metaAdapter, never()).getMeta(any(), anyString());
    }

    // ---------------------------------------------------------------- 온보딩(2026-09-19): 이미지 파싱

    /**
     * 🔴 두 목록은 절대 합치지 않는다. 대표/썸네일({@code images[].cdnPath})은 마켓 가공본(문구·테두리)이고,
     * 제품 사진에 가까운 것은 상세 콘텐츠 안에 있다. 같은 이미지가 옵션마다 반복돼도 한 번만 담고,
     * 순서는 응답 순서(= 대표 순서·설명 흐름) 그대로다.
     */
    @Test
    void fetchProduct_readsDisplayProductNameSeparatelyFromRegistrationName() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\","
                        + "\"sellerProductName\":\"등록상품명\",\"displayProductName\":\"노출상품명\","
                        + "\"items\":[{\"itemName\":\"6입\",\"vendorItemId\":8123,\"salePrice\":12900}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        assertThat(product.productName()).isEqualTo("등록상품명");
        assertThat(product.displayProductName()).isEqualTo("노출상품명");
        assertThat(product.displayName()).isEqualTo("노출상품명");
    }

    @Test
    void fetchProduct_splitsThumbnailAndDetailImages() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\",\"items\":["
                        + "{\"itemName\":\"6입\",\"vendorItemId\":8123,\"salePrice\":12900,"
                        + "\"images\":[{\"imageOrder\":0,\"imageType\":\"REPRESENTATION\","
                        + "\"cdnPath\":\"https://cdn/rep.jpg\",\"vendorPath\":\"https://ours/rep.jpg\"},"
                        + "{\"imageOrder\":1,\"cdnPath\":\"https://cdn/sub.jpg\"}],"
                        + "\"contents\":[{\"contentsType\":\"IMAGE\",\"contentDetails\":["
                        + "{\"content\":\"https://cdn/detail-1.jpg\",\"detailType\":\"IMAGE\"}]}]},"
                        + "{\"itemName\":\"12입\",\"vendorItemId\":8124,\"salePrice\":22900,"
                        + "\"images\":[{\"imageOrder\":0,\"cdnPath\":\"https://cdn/rep.jpg\"}],"
                        + "\"contents\":[{\"contentsType\":\"TEXT\",\"contentDetails\":["
                        + "{\"content\":\"<p>설명</p><img src='https://cdn/detail-2.jpg'>\","
                        + "\"detailType\":\"TEXT\"}]}]}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        // 가공본. cdnPath 가 있으면 vendorPath 는 쓰지 않는다. 옵션 2개가 공유하는 대표는 한 번만.
        assertThat(product.thumbnailImages())
                .containsExactly("https://cdn/rep.jpg", "https://cdn/sub.jpg");
        // detailType=IMAGE 는 content 자체가 URL, TEXT 는 HTML 안의 img src.
        assertThat(product.detailImages())
                .containsExactly("https://cdn/detail-1.jpg", "https://cdn/detail-2.jpg");
    }

    /** 상세 HTML 한 덩이에 사진이 여러 장이면 <b>문서 순서</b>가 곧 설명 흐름이다 — 그대로 보존한다. */
    @Test
    void fetchProduct_detailHtmlWithManyImages_keepsDocumentOrder() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\",\"items\":["
                        + "{\"itemName\":\"6입\",\"salePrice\":12900,"
                        + "\"contents\":[{\"contentsType\":\"TEXT\",\"contentDetails\":["
                        + "{\"content\":\"<div><IMG SRC=\\\"https://cdn/a.jpg?w=1&amp;h=2\\\">"
                        + "<img\\n  src='https://cdn/b.jpg' alt='x'/>"
                        + "<img src=https://cdn/c.jpg></div>\",\"detailType\":\"TEXT\"}]}]}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        assertThat(product.detailImages()).containsExactly(
                "https://cdn/a.jpg?w=1&h=2",   // 속성 안의 &amp; 는 URL 에선 &
                "https://cdn/b.jpg",
                "https://cdn/c.jpg");
        assertThat(product.thumbnailImages()).isEmpty();
    }

    /** 사진 키가 아예 없는 응답도 정상이다 — 빈 목록이지 null 이 아니다. */
    @Test
    void fetchProduct_withoutImageKeys_returnsEmptyLists() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\",\"items\":["
                        + "{\"itemName\":\"6입\",\"vendorItemId\":8123,\"salePrice\":12900}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        assertThat(product.thumbnailImages()).isEmpty();
        assertThat(product.detailImages()).isEmpty();
    }

    /**
     * 🔴 쿠팡이 주는 사진 경로는 대개 <b>호스트가 없다</b>(실측: 썸네일 22/22, 상세 15/75) — 그대로는 주소가 아니다.
     * 스킴이 없으면 {@code https://image1.coupangcdn.com/image/} 를 붙이고(앞의 {@code /} 는 이중 슬래시가 안 되게 제거),
     * 🔴 {@code http://} 는 {@code https://} 로 <b>올린다</b>(2026-09-21 정정) — 이 주소는 화면에 그려지고
     * 사용자가 끌어다 물품에 넣는 값이라, http 로 두면 브라우저엔 보이는데 가져오기에선 막힌다.
     */
    @Test
    void fetchProduct_relativeImagePaths_getHostPrefix() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\",\"items\":["
                        + "{\"itemName\":\"6입\",\"vendorItemId\":8123,\"salePrice\":12900,"
                        + "\"images\":[{\"imageOrder\":0,\"cdnPath\":\"vendor_inventory/0e21/rep.jpg\"},"
                        + "{\"imageOrder\":1,\"cdnPath\":\"/vendor_inventory/0e21/sub.jpg\"},"
                        + "{\"imageOrder\":2,\"cdnPath\":\"http://image1.coupangcdn.com/image/keep.jpg\"}],"
                        + "\"contents\":[{\"contentsType\":\"IMAGE\",\"contentDetails\":["
                        + "{\"content\":\"vendor_inventory/b424/detail-1.jpg\",\"detailType\":\"IMAGE\"},"
                        + "{\"content\":\"https://image1.coupangcdn.com/image/detail-2.jpg\","
                        + "\"detailType\":\"IMAGE\"},"
                        + "{\"content\":\"<img src='vendor_inventory/b424/detail-3.jpg'>\","
                        + "\"detailType\":\"TEXT\"}]}]}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        // 썸네일: 상대 → 접두어, 앞의 / 는 이중 슬래시 없이, http 절대 URL 은 https 로 승격.
        assertThat(product.thumbnailImages()).containsExactly(
                "https://image1.coupangcdn.com/image/vendor_inventory/0e21/rep.jpg",
                "https://image1.coupangcdn.com/image/vendor_inventory/0e21/sub.jpg",
                "https://image1.coupangcdn.com/image/keep.jpg");
        // 상세도 같은 규칙 — content 자체가 URL 인 경우와 HTML 안의 img src 양쪽 모두.
        assertThat(product.detailImages()).containsExactly(
                "https://image1.coupangcdn.com/image/vendor_inventory/b424/detail-1.jpg",
                "https://image1.coupangcdn.com/image/detail-2.jpg",
                "https://image1.coupangcdn.com/image/vendor_inventory/b424/detail-3.jpg");
    }

    // 77: read-only mirror of requireShippingConfig — same rules, never throws.
    @Test
    void isShippingReady_completeConfig_returnsTrue() {
        given(shippingConfigResolver.resolve(any())).willReturn(fullResolved());

        assertThat(adapter.isShippingReady(cell())).isTrue();
    }

    @Test
    void isShippingReady_missingRequiredField_returnsFalseWithoutThrowing() {
        given(shippingConfigResolver.resolve(any())).willReturn(new ResolvedShippingConfig(
                "OUT-1", null, "반품담당", "021234567", "06000", "서울시", "1층",
                new BigDecimal("2500"), new BigDecimal("2500"),
                "SEQUENCIAL", "KGB", "FREE", new BigDecimal("0"), null, "N", "NOT_UNION_DELIVERY", null));

        assertThat(adapter.isShippingReady(cell())).isFalse();
    }

    // 93: contents is required → a cell whose detail HTML was never generated fails BEFORE any HTTP call.
    @Test
    void register_blankDetailHtml_throws() {
        // the @BeforeEach getMeta stub matches anyString() → the category code must be non-null to reach the guard
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").build();   // no detailHtml

        assertThatThrownBy(() -> adapter.register(cell(), gen, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("상세 HTML");
        verify(client, never()).post(any(), any(), any());
    }

    // 93: Coupang requires at least one attribute per item. Schema defines an OPTIONAL attribute (so the
    // empty-schema early return does not apply) and nothing is filled in → 400, distinct from the required-
    // attribute message.
    @Test
    void validateRegistrable_attributesEmpty_throws() {
        MasterProduct master = MasterProduct.builder().id(1L).build();   // no attribute values at all
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(new CategoryAttribute("사이즈", false, "TEXT", List.of(), null)), List.of()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));

        assertThatThrownBy(() -> adapter.validateRegistrable(cell, null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("카테고리 속성 미입력");
    }

    // 93: sellerProductName over Coupang's 100-char cap is hard-cut in the adapter (the generator keeps the
    // full name for the UI).
    @Test
    void register_longName_truncatedTo100() throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨").build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        String longName = "가".repeat(120);
        given(registrationNameGenerator.generate(eq(master), anyList(), any()))
                .willReturn(longName);

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        String sent = objectMapper.readTree(payload.getValue()).path("sellerProductName").asText();
        assertThat(sent).hasSize(100);
        assertThat(sent).isEqualTo(longName.substring(0, 100));
    }

    // ── 96 ④: attribute values carry the category's 기본 단위 ────────────────────────────────────────────

    @Test
    void register_bareNumericAttribute_getsBasicUnitAppended() throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨")
                .categoryAttributes(new java.util.LinkedHashMap<>(Map.of(
                        "개당 중량", "100",        // bare number + unit in the schema  → "100g"
                        "개당 용량", "500ml",      // already carries a unit             → untouched
                        "원산지", "국내산")))       // no basicUnit in the schema         → untouched
                .build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(new CategoryAttribute("개당 중량", true, "NUMBER", List.of(), "g"),
                        new CategoryAttribute("개당 용량", true, "NUMBER", List.of(), "ml"),
                        new CategoryAttribute("원산지", false, "TEXT", List.of(), null)),
                List.of()));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        Map<String, String> sent = sentAttributes(payload.getValue());
        assertThat(sent).containsEntry("개당 중량", "100g")      // unit appended at send time
                .containsEntry("개당 용량", "500ml")             // user's own unit not overwritten
                .containsEntry("원산지", "국내산");               // no basicUnit → verbatim
    }

    /** items[0].attributes[] → {attributeTypeName: attributeValueName}. */
    private Map<String, String> sentAttributes(String payload) throws Exception {
        Map<String, String> sent = new java.util.LinkedHashMap<>();
        for (JsonNode attribute : objectMapper.readTree(payload).path("items").get(0).path("attributes")) {
            sent.put(attribute.path("attributeTypeName").asText(),
                    attribute.path("attributeValueName").asText());
        }
        return sent;
    }

    // ── 96 ⑩: the notice group map is narrowed to the 품목군 the user picked ──────────────────────────────

    /** Two 품목군 sharing a notice key — 농수축산물 comes first in the schema. */
    private CategoryMetaSchema sharedNoticeKeySchema() {
        return new CategoryMetaSchema(List.of(), List.of(
                new CategoryNotice("소비기한", "소비기한", true, "농수축산물"),
                new CategoryNotice("소비기한", "소비기한", true, "가공식품"),
                new CategoryNotice("포장단위별 용량", "포장단위별 용량", true, "가공식품")));
    }

    private ProductListing cellWithNoticeGroup(String group) {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨")
                .categoryNotices(Map.of("소비기한", "2026-12-31"))
                .categoryNoticeGroup(group).build();
        return ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).build();
    }

    @Test
    void register_sharedNoticeKey_usesSelectedGroupNotTheFirstOne() throws Exception {
        // NOT the first group in the schema. Both 가공식품 required notices are filled (the payload builder now
        // enforces them, same as validateRegistrable).
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨")
                .categoryNotices(Map.of("소비기한", "2026-12-31", "포장단위별 용량", "320g"))
                .categoryNoticeGroup("가공식품").build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(sharedNoticeKeySchema());
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        JsonNode notices = objectMapper.readTree(payload.getValue()).path("items").get(0).path("notices");
        assertThat(notices).hasSize(2);
        notices.forEach(n -> assertThat(n.path("noticeCategoryName").asText()).isEqualTo("가공식품"));
    }

    @Test
    void register_noticeGroupUnset_keepsFirstWins() throws Exception {
        ProductListing cell = cellWithNoticeGroup(null);   // legacy master, no group stored
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(sharedNoticeKeySchema());
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        assertThat(objectMapper.readTree(payload.getValue())
                .path("items").get(0).path("notices").get(0).path("noticeCategoryName").asText())
                .isEqualTo("농수축산물");
    }

    // ── 96 ⑧: 무료배송(FREE) sends 0 for both charge fields instead of null ──────────────────────────────

    @Test
    void register_freeShipping_sendsZeroForBothChargeFields() throws Exception {
        given(shippingConfigResolver.resolve(any())).willReturn(new ResolvedShippingConfig(
                "OUT-1", "RC-1", "반품담당", "021234567", "06000", "서울시", "1층",
                new BigDecimal("2500"), new BigDecimal("2500"),
                "SEQUENCIAL", "KGB", "FREE", null, null,   // deliveryCharge + freeShipOverAmount both null
                "N", "NOT_UNION_DELIVERY", null));
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("deliveryCharge").asInt()).isZero();
        assertThat(json.path("freeShipOverAmount").asInt()).isZero();
    }

    // ── 96 ⑨: required 고시 are validated for every active option, whatever the attribute situation ──────

    /** An active option on a cell whose master picked 가공식품 but left a required notice empty. */
    private ProductListing cellMissingRequiredNotice() {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨")
                .categoryAttributes(Map.of("원산지", "국내산"))
                .categoryNotices(Map.of("소비기한", "2026-12-31"))   // 포장단위별 용량 left blank
                .categoryNoticeGroup("가공식품").build();
        return ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀").masterProduct(master).build();
    }

    private void givenOneActiveOption() {
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
    }

    @Test
    void validateRegistrable_requiredNoticeBlank_throws() {
        ProductListing cell = cellMissingRequiredNotice();
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(new CategoryAttribute("원산지", true, "TEXT", List.of(), null)),
                sharedNoticeKeySchema().notices()));
        givenOneActiveOption();

        assertThatThrownBy(() -> adapter.validateRegistrable(cell, null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("필수 고시 누락")
                .hasMessageContaining("포장단위별 용량");
    }

    // 47: a schema with no notices at all (NAVER placeholder) has nothing to enforce.
    @Test
    void validateRegistrable_emptyNoticeSchema_skips() {
        ProductListing cell = cellMissingRequiredNotice();
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(new CategoryAttribute("원산지", true, "TEXT", List.of(), null)), List.of()));
        givenOneActiveOption();

        assertThatCode(() -> adapter.validateRegistrable(cell, null, acct()))
                .doesNotThrowAnyException();
    }

    // 96 ⑨ regression: the two early returns (AB / empty attribute schema) used to skip the notice check too.
    @Test
    void validateRegistrable_abMaster_stillValidatesNotices() {
        ProductListing cell = cellMissingRequiredNotice();
        lenient().when(masterProductService.isBundle(1L)).thenReturn(true);   // AB — checked like SINGLE (D16)
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(new CategoryAttribute("원산지", true, "TEXT", List.of(), null)),
                sharedNoticeKeySchema().notices()));
        givenOneActiveOption();

        assertThatThrownBy(() -> adapter.validateRegistrable(cell, null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("필수 고시 누락");
    }

    @Test
    void validateRegistrable_emptyAttributeSchema_stillValidatesNotices() {
        ProductListing cell = cellMissingRequiredNotice();
        given(masterChannelConfigService.resolveChannelCategory(cell)).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(
                List.of(), sharedNoticeKeySchema().notices()));   // notices-only category
        givenOneActiveOption();

        assertThatThrownBy(() -> adapter.validateRegistrable(cell, null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("필수 고시 누락");
    }

    // 2026-10-19 (master 1705): [수정 요청] skips validateRegistrable (108/D4), and a notice stored under a key
    // the picked 품목군 does not have was silently dropped by toNotices → Coupang rejected with
    // "'1 번 옵션 의 고시정보' 다시 확인해 주세요". The payload builder now stops it before the PUT.
    @Test
    void update_requiredNoticeOnlyUnderStaleKey_throwsBeforePut() {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨")
                .categoryAttributes(Map.of("원산지", "국내산"))
                .categoryNotices(Map.of(
                        "소비기한", "2026-12-31",
                        "포장단위별 내용물의 용량(중량),수량,크기", "320g 1개"))   // not a 가공식품 key
                .categoryNoticeGroup("가공식품").build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).marketBundleType("SINGLE").build();
        // FEATURE_2611_25: a revision reads the product first; option A has no Coupang pair → a new option line.
        given(client.get(endsWith("/123456789"), eq(""), any())).willReturn(COUPANG_PRODUCT);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(sharedNoticeKeySchema());
        givenOneActiveOption();
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();

        assertThatThrownBy(() -> adapter.update(cell, gen, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("필수 고시 누락")
                .hasMessageContaining("포장단위별 용량");
        verify(client, never()).put(anyString(), anyString(), any());
    }

    // ---- 108: displayProductName + requested=true (register) / update identifiers (PUT) ----

    // 108/D2 + D1: the register payload carries the display name and asks for approval; the update-only
    // identifier must NOT leak into it.
    @Test
    void register_sendsDisplayNameAndRequestedTrue() throws Exception {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("10000")).active(true).build()));
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("displayProductName").asText()).isEqualTo("셀");
        assertThat(json.path("requested").asBoolean()).isTrue();
        assertThat(json.has("sellerProductId")).isFalse();          // update-only identifier
        assertThat(json.path("items").get(0).has("sellerProductItemId")).isFalse();
    }

    // 108/D3 · FEATURE_2611_25 / D1: the revision identifies the existing product and keeps the read Coupang option ids.
    @Test
    void update_sendsSellerProductIdAndItemIds() throws Exception {
        given(client.get(endsWith("/123456789"), eq(""), any())).willReturn(COUPANG_PRODUCT);
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(pairedOption()));
        lenient().when(masterChannelConfigService.resolveChannelCategory(any()))
                .thenReturn(channelCategory("56137", false));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.put(anyString(), payload.capture(), any())).willReturn("{\"code\":\"SUCCESS\"}");

        adapter.update(cell(), gen, acct());

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("sellerProductId").asText()).isEqualTo("123456789");
        JsonNode item = json.path("items").get(0);
        assertThat(item.path("sellerProductItemId").asText()).isEqualTo("777");
        assertThat(item.path("vendorItemId").asText()).isEqualTo("888");
    }

    // 108/D3 · FEATURE_2611_25 / D24: a new option goes out after the kept Coupang option without any id key.
    @Test
    void update_omitsItemIdsForNewOption() throws Exception {
        given(client.get(endsWith("/123456789"), eq(""), any())).willReturn(COUPANG_PRODUCT);
        given(productListingOptionRepository.findByProductListingId(100L))
                .willReturn(List.of(pairedOption(), newOption()));
        lenient().when(masterChannelConfigService.resolveChannelCategory(any()))
                .thenReturn(channelCategory("56137", false));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.put(anyString(), payload.capture(), any())).willReturn("{\"code\":\"SUCCESS\"}");

        adapter.update(cell(), gen, acct());

        JsonNode items = objectMapper.readTree(payload.getValue()).path("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(1).has("sellerProductItemId")).isFalse();
        assertThat(items.get(1).has("vendorItemId")).isFalse();
    }

    // ---------------------------------------------------------------- 102: option stock quantity

    /**
     * Registers one option with the given channel/master stock and returns the item's maximumBuyCount.
     * 2609_22/D1: the master option is matched through {@code master_product_option_id}, the same axis the
     * adapter's byMasterOptionId map uses — the option name plays no part.
     */
    private int registeredMaxBuyCount(Integer channelStock, Integer masterStock) throws Exception {
        return registeredMaxBuyCount(channelStock, masterStock, MasterSaleStatus.SELLING);
    }

    private int registeredMaxBuyCount(Integer channelStock, Integer masterStock, MasterSaleStatus saleStatus)
            throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터").saleStatus(saleStatus).build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).build();
        MasterProductOption masterOption = MasterProductOption.builder().id(5L).name("1세트")
                .stockQuantity(masterStock).build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .masterProductOption(masterOption)
                        .sellingPrice(new BigDecimal("10000")).active(true)
                        .stockQuantity(channelStock).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of(masterOption));
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        return objectMapper.readTree(payload.getValue())
                .path("items").get(0).path("maximumBuyCount").asInt();
    }

    // Neither side carries a stock value → the 9999 fallback. Every pre-102 option row is null, so losing this
    // fallback would push every re-registered product as sold out.
    @Test
    void register_stockUnsetOnBothSides_fallsBackTo9999() throws Exception {
        assertThat(registeredMaxBuyCount(null, null)).isEqualTo(9999);
    }

    @Test
    void register_masterStockOnly_isInherited() throws Exception {
        assertThat(registeredMaxBuyCount(null, 50)).isEqualTo(50);
    }

    @Test
    void register_channelStockOverridesMaster() throws Exception {
        assertThat(registeredMaxBuyCount(10, 50)).isEqualTo(10);
    }

    // 0 is a deliberate "push as sold out" value, never treated as "unset" (D2).
    @Test
    void register_channelStockZero_isSentAsZeroNotInherited() throws Exception {
        assertThat(registeredMaxBuyCount(0, 50)).isZero();
    }

    // FEATURE_2612_17 / D10: a stopped master is registered as sold out.
    @Test
    void register_stoppedMaster_sendsZero() throws Exception {
        assertThat(registeredMaxBuyCount(10, 50, MasterSaleStatus.STOPPED)).isZero();
    }

    // ---------------------------------------------------------------- 2609_19: item price change

    /**
     * Regression for the 2026-09-05 live-account 404: the price endpoint is a <b>product</b> API, so it lives
     * under {@code seller_api} like seller-products — not under {@code openapi} (orders/returns). The adapter
     * is given a REAL {@link com.pms.config.CoupangProperties} on purpose: stubbing the path would only assert
     * the value the test itself supplied, which is exactly what let the wrong namespace ship.
     */
    @Test
    void updateOptionPrice_usesSellerApiNamespaceAndWholeWonPath() {
        org.springframework.test.util.ReflectionTestUtils.setField(
                adapter, "properties", new com.pms.config.CoupangProperties());
        given(client.put(anyString(), anyString(), any())).willReturn("{}");
        ProductListingOption option = ProductListingOption.builder()
                .id(1L).optionName("기본").platformOptionId("96018433332")
                .sellingPrice(new BigDecimal("10990.00")).build();

        adapter.updateOptionPrice(option, new BigDecimal("10990.00"), MarketplaceAccount.builder().build());

        ArgumentCaptor<String> path = ArgumentCaptor.forClass(String.class);
        verify(client).put(path.capture(), eq("{}"), any());
        assertThat(path.getValue())
                .isEqualTo("/v2/providers/seller_api/apis/api/v1/marketplace/vendor-items/96018433332/prices/10990");
    }

    /** A non-SUCCESS code in a 2xx body is still a failure — the message is surfaced verbatim. */
    @Test
    void updateOptionPrice_errorCodeInBody_throwsWithCoupangMessage() {
        org.springframework.test.util.ReflectionTestUtils.setField(
                adapter, "properties", new com.pms.config.CoupangProperties());
        given(client.put(anyString(), anyString(), any()))
                .willReturn("{\"code\":\"ERROR\",\"message\":\"판매중인 상품이 아닙니다\"}");
        ProductListingOption option = ProductListingOption.builder()
                .id(1L).optionName("기본").platformOptionId("96018433332").build();

        assertThatThrownBy(() -> adapter.updateOptionPrice(
                option, new BigDecimal("10990.00"), MarketplaceAccount.builder().build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("판매중인 상품이 아닙니다");
    }

    // ---- 2609_45/D12·D12-1: channel-owned category isolates the merge base ----

    /** Master values that must NOT leak into a foreign category's payload. */
    private MasterProduct masterWithOwnCategoryValues() {
        return MasterProduct.builder().id(1L).name("마스터")
                .categoryAttributes(Map.of("즉석밥 크기", "210g"))
                .categoryNotices(Map.of("제품소재", "쌀 100%"))
                .categoryNoticeGroup("가공식품")
                .build();
    }

    /** Register with one active option and return the captured payload. */
    private JsonNode registerAndCapture(ProductListing cell, ProductListingOption option,
                                        List<MasterProductOption> masterOptions,
                                        CategoryMetaSchema schema, boolean own) throws Exception {
        given(productListingOptionRepository.findByProductListingId(cell.getId()))
                .willReturn(List.of(option));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(masterOptions);
        given(masterChannelConfigService.resolveChannelCategory(any()))
                .willReturn(channelCategory("73170", own));
        given(metaAdapter.getMeta(any(), eq("73170"))).willReturn(schema);
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        return objectMapper.readTree(payload.getValue());
    }

    // A. The channel uses its own category → the master's (other category's) attributes are NOT sent.
    @Test
    void register_channelOwnCategory_dropsMasterAttributesFromTheMergeBase() throws Exception {
        MasterProduct master = masterWithOwnCategoryValues();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master)
                .platformCategoryCode("73170").categoryNoticeGroup("가공식품").build();
        ProductListingOption option = ProductListingOption.builder().id(1L).optionName("A")
                .sellingPrice(new BigDecimal("6000")).active(true)
                .categoryAttributes(Map.of("수량", "6")).build();

        JsonNode item = registerAndCapture(cell, option, List.of(),
                new CategoryMetaSchema(List.of(), List.of()), true).path("items").get(0);

        assertThat(item.path("attributes")).hasSize(1);
        assertThat(item.path("attributes").get(0).path("attributeTypeName").asText()).isEqualTo("수량");
    }

    // B. 🔴 D10-1 regression: a cell whose code EQUALS the master's (= every pre-existing imported cell) keeps
    //    the master values in the merge base. Judging by code-presence would strip them.
    @Test
    void register_cellCodeMatchingMaster_keepsMasterAttributes() throws Exception {
        MasterProduct master = masterWithOwnCategoryValues();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master)
                .platformCategoryCode("73170").build();
        ProductListingOption option = ProductListingOption.builder().id(1L).optionName("A")
                .sellingPrice(new BigDecimal("6000")).active(true).build();

        JsonNode item = registerAndCapture(cell, option, List.of(),
                new CategoryMetaSchema(List.of(), List.of()), false).path("items").get(0);

        assertThat(item.path("attributes")).hasSize(1);
        assertThat(item.path("attributes").get(0).path("attributeTypeName").asText()).isEqualTo("즉석밥 크기");
    }

    // C. Notices follow the same rule — and the group comes from the CELL (D12).
    @Test
    void register_channelOwnCategory_dropsMasterNoticesAndUsesTheCellGroup() throws Exception {
        MasterProduct master = masterWithOwnCategoryValues();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master)
                .platformCategoryCode("73170").categoryNoticeGroup("농수축산물").build();
        ProductListingOption option = ProductListingOption.builder().id(1L).optionName("A")
                .sellingPrice(new BigDecimal("6000")).active(true)
                .categoryNotices(Map.of("품목 또는 명칭", "쌀")).build();
        CategoryMetaSchema schema = new CategoryMetaSchema(List.of(), List.of(
                new CategoryNotice("품목 또는 명칭", "품목 또는 명칭", false, "농수축산물"),
                new CategoryNotice("제품소재", "제품소재", false, "가공식품")));

        JsonNode item = registerAndCapture(cell, option, List.of(), schema, true).path("items").get(0);

        assertThat(item.path("notices")).hasSize(1);
        assertThat(item.path("notices").get(0).path("noticeCategoryDetailName").asText())
                .isEqualTo("품목 또는 명칭");
        assertThat(item.path("notices").get(0).path("noticeCategoryName").asText()).isEqualTo("농수축산물");
    }

    // D. 🔴 Step 3 regression: a cell with its own group and NO master group must still be gated on the
    //    required notices of that group (the old master-only condition skipped the check entirely).
    @Test
    void validateRegistrable_cellGroupWithoutMasterGroup_stillEnforcesRequiredNotices() {
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터").build();   // 마스터 그룹 없음
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).platformCategoryCode("73170").categoryNoticeGroup("가공식품").build();
        given(masterChannelConfigService.resolveChannelCategory(cell))
                .willReturn(channelCategory("73170", true));
        given(metaAdapter.getMeta(any(), eq("73170"))).willReturn(new CategoryMetaSchema(
                List.of(), List.of(new CategoryNotice("제조연월일", "제조연월일", true, "가공식품"))));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));

        assertThatThrownBy(() -> adapter.validateRegistrable(cell, null, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("필수 고시 누락");
    }

    // ---------------------------------------------------------------- FEATURE_2611_27: market values

    @Test
    void fetchProduct_readsTheShippingFieldsUnderTheOverrideKeys() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\","
                        + "\"sellerProductName\":\"등록상품명\",\"deliveryCharge\":2500,\"returnCharge\":\"5000.00\","
                        + "\"companyContactNumber\":\"02-000-0000\",\"returnCenterCode\":\"RC1\","
                        + "\"extraInfoMessage\":\"\","
                        + "\"items\":[{\"itemName\":\"6입\",\"vendorItemId\":8123,\"salePrice\":12900}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        assertThat(product.shipping()).containsOnly(
                Map.entry("deliveryCharge", "2500"),
                Map.entry("returnCharge", "5000"),
                Map.entry("returnContactNumber", "02-000-0000"),
                Map.entry("returnCenterCode", "RC1"));
        assertThat(product.shipping()).doesNotContainKeys("companyContactNumber", "extraInfoMessage");
    }

    @Test
    void fetchProduct_withoutShippingFields_readsNoShipping() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\","
                        + "\"sellerProductName\":\"등록상품명\",\"displayProductName\":\"노출상품명\","
                        + "\"items\":[{\"itemName\":\"6입\",\"vendorItemId\":8123,\"salePrice\":12900}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        assertThat(product.shipping()).isEmpty();
    }

    @Test
    void marketValueGroups_coupangSendsAllThree() {
        assertThat(adapter.marketValueGroups()).containsExactlyInAnyOrder(
                ListingMarketValueGroup.ATTRIBUTES, ListingMarketValueGroup.TAGS, ListingMarketValueGroup.SHIPPING);
    }

    /** A Coupang cell on {@code master} in category 73170, with or without the market attributes flag. */
    private static ProductListing marketValueCell(MasterProduct master, String noticeGroup, boolean marketValues) {
        return ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master)
                .platformCategoryCode("73170").categoryNoticeGroup(noticeGroup)
                .usesMarketAttributes(marketValues).build();
    }

    /** The first item of a register whose cell option is linked to a master option with its own attribute. */
    private JsonNode attributesWithMasterOption(boolean marketValues) throws Exception {
        MasterProduct master = masterWithOwnCategoryValues();
        MasterProductOption mo = MasterProductOption.builder().id(7L)
                .categoryAttributes(Map.of("색상", "빨강")).build();
        ProductListingOption option = ProductListingOption.builder().id(1L).optionName("A")
                .sellingPrice(new BigDecimal("6000")).active(true).masterProductOption(mo)
                .categoryAttributes(Map.of("수량", "6")).build();
        return registerAndCapture(marketValueCell(master, null, marketValues), option, List.of(mo),
                new CategoryMetaSchema(List.of(), List.of()), false).path("items").get(0);
    }

    @Test
    void register_usesMarketAttributes_dropsMasterAndMasterOptionAttributes() throws Exception {
        JsonNode item = attributesWithMasterOption(true);

        assertThat(item.path("attributes")).hasSize(1);
        assertThat(item.path("attributes").get(0).path("attributeTypeName").asText()).isEqualTo("수량");
    }

    @Test
    void register_flagOff_keepsMasterAndMasterOptionAttributes() throws Exception {
        JsonNode item = attributesWithMasterOption(false);

        List<String> names = new java.util.ArrayList<>();
        item.path("attributes").forEach(a -> names.add(a.path("attributeTypeName").asText()));
        assertThat(names).containsExactlyInAnyOrder("즉석밥 크기", "색상", "수량");
    }

    /** The first item of a register whose master carries a notice of the cell's group. */
    private JsonNode noticesWithMasterNotice(boolean marketValues) throws Exception {
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터")
                .categoryNotices(Map.of("생산자", "마스터농장")).categoryNoticeGroup("농수축산물").build();
        ProductListingOption option = ProductListingOption.builder().id(1L).optionName("A")
                .sellingPrice(new BigDecimal("6000")).active(true)
                .categoryNotices(Map.of("품목 또는 명칭", "쌀")).build();
        CategoryMetaSchema schema = new CategoryMetaSchema(List.of(), List.of(
                new CategoryNotice("품목 또는 명칭", "품목 또는 명칭", false, "농수축산물"),
                new CategoryNotice("생산자", "생산자", false, "농수축산물")));
        return registerAndCapture(marketValueCell(master, "농수축산물", marketValues), option, List.of(), schema,
                false).path("items").get(0);
    }

    @Test
    void register_usesMarketAttributes_dropsMasterNotices() throws Exception {
        JsonNode item = noticesWithMasterNotice(true);

        assertThat(item.path("notices")).hasSize(1);
        assertThat(item.path("notices").get(0).path("noticeCategoryDetailName").asText())
                .isEqualTo("품목 또는 명칭");
        assertThat(item.path("notices").get(0).path("noticeCategoryName").asText()).isEqualTo("농수축산물");
    }

    @Test
    void register_flagOff_keepsMasterNotices() throws Exception {
        JsonNode item = noticesWithMasterNotice(false);

        assertThat(item.path("notices")).hasSize(2);
        List<String> names = new java.util.ArrayList<>();
        item.path("notices").forEach(n -> names.add(n.path("noticeCategoryDetailName").asText()));
        assertThat(names).containsExactlyInAnyOrder("품목 또는 명칭", "생산자");
    }

    // ---------------------------------------------------------------- FEATURE_2610_36: bundleInfo

    /** A registered Coupang cell on a mixed-composition master, knowing (or not) its bundle type on Coupang. */
    /** FEATURE_2610_38: 원산지 = search option (exposed NONE), 수량 = required purchase option (exposed EXPOSED). */
    private static List<CategoryAttribute> abAttributes() {
        return List.of(
                new CategoryAttribute("원산지", false, "TEXT", List.of(), null, null, List.of(), false),
                new CategoryAttribute("수량", true, "NUMBER", List.of(), "개", null, List.of("개"), true));
    }

    private void givenAbSchema() {
        given(metaAdapter.getMeta(any(), eq("cat-1"))).willReturn(new CategoryMetaSchema(abAttributes(), List.of()));
    }

    private ProductListing mixedCell(String marketBundleType) {
        MasterProduct master = MasterProduct.builder().id(1L).name("라벨")
                .categoryAttributes(Map.of("원산지", "국내산")).build();
        return ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).marketBundleType(marketBundleType).build();
    }

    private static String productWithBundle(String bundleType) {
        return "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\",\"bundleInfo\":{\"bundleType\":\""
                + bundleType + "\"},\"items\":[]}}";
    }

    // D3: an AB registration with two active options is refused before the POST.
    @Test
    void register_abWithTwoActiveOptions_throwsBeforePost() {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("A").sellingPrice(new BigDecimal("6000"))
                        .active(true).build(),
                ProductListingOption.builder().id(2L).optionName("B").sellingPrice(new BigDecimal("9000"))
                        .active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(masterProductService.isBundle(1L)).willReturn(true);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();

        assertThatThrownBy(() -> adapter.registerAndReport(mixedCell(null), gen, acct()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(CoupangListingAdapter.MIXED_BUNDLE_ONE_OPTION);
        verify(client, never()).post(anyString(), anyString(), any());
    }

    // D10 ①: a registration reports the bundle type it sent.
    @Test
    void registerAndReport_reportsSentBundleType() {
        givenOneActiveOption();
        givenAbSchema();
        given(masterProductService.isBundle(1L)).willReturn(true);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        given(client.post(anyString(), anyString(), any())).willReturn("{\"data\":1}");
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build();

        PushOutcome outcome = adapter.registerAndReport(mixedCell(null), gen, acct());

        assertThat(outcome.marketBundleType()).isEqualTo("AB");
    }

    // D10 ③: the status read carries data.bundleInfo.bundleType.
    @Test
    void fetchStatus_carriesBundleType() {
        given(client.get(anyString(), eq(""), any())).willReturn(productWithBundle("AB"));

        FetchResult result = adapter.fetchStatus(cell(), acct());

        assertThat(result.marketBundleType()).isEqualTo("AB");
    }
    /** FEATURE_2611_11 / D4 · D15: the listing's own stored 「등록상품명」 is sent instead of the automatic name. */
    @Test
    void register_storedRegistrationName_sentAsSellerProductName() {
        MasterProduct master = MasterProduct.builder().id(1L).name("내부 라벨").build();
        ProductListing cell = ProductListing.builder().id(100L).platform(Platform.COUPANG).name("셀")
                .platformProductId("123456789").masterProduct(master).registrationName("마켓에서 정한 등록상품명").build();
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1세트")
                        .sellingPrice(new BigDecimal("6000")).active(true).build()));
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        GeneratedProductData gen = GeneratedProductData.builder()
                .thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        lenient().when(registrationNameGenerator.generate(eq(master), anyList(), any())).thenReturn("자동 이름");
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell, gen, acct());

        assertThat(payload.getValue()).contains("\"sellerProductName\":\"마켓에서 정한 등록상품명\"")
                .doesNotContain("자동 이름");
    }

    /**
     * FEATURE_2611_11 / D8 · D21 · D22 · D38: with a market thumbnail every option sends its own main photo and its
     * additional photos (their own type); an option without market photos sends the listing thumbnail only.
     */
    @Test
    void register_marketThumbnail_eachOptionSendsItsOwnPhotos() throws Exception {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1개").sellingPrice(new BigDecimal("6000"))
                        .active(true).build(),
                ProductListingOption.builder().id(2L).optionName("2개").sellingPrice(new BigDecimal("9000"))
                        .active(true).build(),
                ProductListingOption.builder().id(3L).optionName("새 옵션").sellingPrice(new BigDecimal("9000"))
                        .active(true).build()));
        given(marketImageRepository.findByProductListingIdOrderBySortOrderAsc(100L)).willReturn(List.of(
                com.pms.domain.ListingMarketImage.builder().productListingOptionId(1L).representative(true)
                        .marketImageType("REPRESENTATION").imageUrl("s3/one-main.jpg").sortOrder(0).build(),
                com.pms.domain.ListingMarketImage.builder().productListingOptionId(1L).representative(false)
                        .marketImageType("DETAIL").imageUrl("s3/one-extra.jpg").sortOrder(1).build(),
                com.pms.domain.ListingMarketImage.builder().productListingOptionId(2L).representative(true)
                        .marketImageType("REPRESENTATION").imageUrl("s3/two-main.jpg").sortOrder(2).build()));
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("s3/one-main.jpg")
                .thumbnailSource(com.pms.domain.GeneratedContentSource.MARKET).detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());

        JsonNode items = objectMapper.readTree(payload.getValue()).path("items");
        assertThat(items.get(0).path("images").toString()).isEqualTo(
                "[{\"imageOrder\":0,\"imageType\":\"REPRESENTATION\",\"vendorPath\":\"s3/one-main.jpg\"},"
                        + "{\"imageOrder\":1,\"imageType\":\"DETAIL\",\"vendorPath\":\"s3/one-extra.jpg\"}]");
        assertThat(items.get(1).path("images").toString()).isEqualTo(
                "[{\"imageOrder\":0,\"imageType\":\"REPRESENTATION\",\"vendorPath\":\"s3/two-main.jpg\"}]");
        assertThat(items.get(2).path("images").toString()).isEqualTo(
                "[{\"imageOrder\":0,\"imageType\":\"REPRESENTATION\",\"vendorPath\":\"s3/one-main.jpg\"}]");
    }

    /** FEATURE_2611_11 / D22: an uploaded thumbnail replaces every main photo; the additional photos stay. */
    @Test
    void register_uploadedThumbnail_replacesMainPhotos_keepsAdditionalPhotos() throws Exception {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(
                ProductListingOption.builder().id(1L).optionName("1개").sellingPrice(new BigDecimal("6000"))
                        .active(true).build()));
        given(marketImageRepository.findByProductListingIdOrderBySortOrderAsc(100L)).willReturn(List.of(
                com.pms.domain.ListingMarketImage.builder().productListingOptionId(1L).representative(true)
                        .marketImageType("REPRESENTATION").imageUrl("s3/one-main.jpg").sortOrder(0).build(),
                com.pms.domain.ListingMarketImage.builder().productListingOptionId(1L).representative(false)
                        .marketImageType("DETAIL").imageUrl("s3/one-extra.jpg").sortOrder(1).build()));
        given(masterProductService.isBundle(null)).willReturn(false);
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        GeneratedProductData gen = GeneratedProductData.builder().thumbnailUrl("s3/uploaded.jpg")
                .thumbnailSource(com.pms.domain.GeneratedContentSource.MANUAL_OVERRIDE).detailHtml("<p>셀</p>").build();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.post(anyString(), payload.capture(), any())).willReturn("{\"data\":1}");

        adapter.register(cell(), gen, acct());

        assertThat(objectMapper.readTree(payload.getValue()).path("items").get(0).path("images").toString()).isEqualTo(
                "[{\"imageOrder\":0,\"imageType\":\"REPRESENTATION\",\"vendorPath\":\"s3/uploaded.jpg\"},"
                        + "{\"imageOrder\":1,\"imageType\":\"DETAIL\",\"vendorPath\":\"s3/one-extra.jpg\"}]");
    }

    /** FEATURE_2611_11 / D2 · D21 · D37: photos per option with their kind, and the first item's detail as one HTML. */
    @Test
    void fetchProduct_marketImagesPerOptionWithKind_andDetailHtml() {
        given(client.get(anyString(), eq(""), any())).willReturn(
                "{\"code\":\"SUCCESS\",\"data\":{\"statusName\":\"승인완료\",\"items\":["
                        + "{\"itemName\":\"6입\",\"vendorItemId\":8123,\"salePrice\":12900,"
                        + "\"images\":[{\"imageOrder\":0,\"imageType\":\"REPRESENTATION\",\"cdnPath\":\"https://cdn/rep.jpg\"},"
                        + "{\"imageOrder\":1,\"imageType\":\"DETAIL\",\"cdnPath\":\"https://cdn/sub.jpg\"}],"
                        + "\"contents\":[{\"contentsType\":\"IMAGE\",\"contentDetails\":["
                        + "{\"content\":\"https://cdn/detail-1.jpg\",\"detailType\":\"IMAGE\"}]},"
                        + "{\"contentsType\":\"TEXT\",\"contentDetails\":[{\"content\":\"<p>설명</p>\",\"detailType\":\"TEXT\"}]}]},"
                        + "{\"itemName\":\"12입\",\"vendorItemId\":8124,\"salePrice\":22900,"
                        + "\"images\":[{\"imageOrder\":0,\"imageType\":\"REPRESENTATION\",\"cdnPath\":\"https://cdn/rep12.jpg\"}]}]}}");

        ImportedProduct product = adapter.fetchProduct("222333444", acct());

        assertThat(product.marketImages()).extracting(ImportedProduct.MarketImage::itemIndex,
                        ImportedProduct.MarketImage::vendorItemId, ImportedProduct.MarketImage::representative,
                        ImportedProduct.MarketImage::marketImageType, ImportedProduct.MarketImage::url)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(0, "8123", true, "REPRESENTATION", "https://cdn/rep.jpg"),
                        org.assertj.core.groups.Tuple.tuple(0, "8123", false, "DETAIL", "https://cdn/sub.jpg"),
                        org.assertj.core.groups.Tuple.tuple(1, "8124", true, "REPRESENTATION", "https://cdn/rep12.jpg"));
        assertThat(product.detailHtml()).isEqualTo("<img src=\"https://cdn/detail-1.jpg\">\n<p>설명</p>");
        assertThat(product.imageNotice()).isNull();
    }

    // ---------------------------------------------------------------- FEATURE_2611_19 / D16: item stock change

    /** D16: one UPDATE_PRODUCT_QUANTITY_BY_ITEM per option on the seller_api path (real properties); 0 goes as 0. */
    @Test
    void updateOptionStocks_sellerApiQuantityPath_perOption_refusalIsThatOptionOnly() {
        org.springframework.test.util.ReflectionTestUtils.setField(
                adapter, "properties", new com.pms.config.CoupangProperties());
        given(client.put(eq("/v2/providers/seller_api/apis/api/v1/marketplace/vendor-items/V-1/quantities/0"),
                anyString(), any())).willReturn("{\"code\":\"SUCCESS\",\"message\":\"재고 변경을 완료했습니다.\"}");
        given(client.put(eq("/v2/providers/seller_api/apis/api/v1/marketplace/vendor-items/V-2/quantities/7"),
                anyString(), any())).willReturn("{\"code\":\"ERROR\",\"message\":\"삭제된 상품은 변경이 불가능합니다\"}");
        ProductListingOption a = ProductListingOption.builder().id(1L).optionName("a").platformOptionId("V-1").build();
        ProductListingOption b = ProductListingOption.builder().id(2L).optionName("b").platformOptionId("V-2").build();
        ProductListingOption none = ProductListingOption.builder().id(3L).optionName("c").build();

        assertThat(adapter.pushesStock()).isTrue();
        assertThat(adapter.stockPushTargets(ProductListing.builder().id(9L).build(), List.of(a, b, none)))
                .containsExactly(a, b);
        java.util.Map<Long, String> refused = adapter.updateOptionStocks(ProductListing.builder().id(9L).build(),
                List.of(new StockPush(a, 0), new StockPush(b, 7)), MarketplaceAccount.builder().build());

        assertThat(refused).containsExactly(java.util.Map.entry(2L, "쿠팡 재고변경 실패: 삭제된 상품은 변경이 불가능합니다"));
    }

    // ---------------------------------------------------------------- FEATURE_2611_25: revision on the read product

    private static final String COUPANG_ITEM = "{\"sellerProductItemId\":777,\"vendorItemId\":888,"
            + "\"itemName\":\"45g 1개\",\"originalPrice\":9000,\"salePrice\":8000,\"maximumBuyCount\":50,"
            + "\"unitCount\":3,\"maximumBuyForPerson\":2,\"maximumBuyForPersonPeriod\":7,\"outboundShippingTimeDay\":2,"
            + "\"adultOnly\":\"EVERYONE\",\"taxType\":\"FREE\",\"parallelImported\":\"NOT_PARALLEL_IMPORTED\","
            + "\"overseasPurchased\":\"NOT_OVERSEAS_PURCHASED\",\"pccNeeded\":false,"
            + "\"certifications\":[{\"certificationType\":\"ETC\",\"certificationCode\":\"C-1\"}],"
            + "\"images\":[{\"imageOrder\":0,\"imageType\":\"REPRESENTATION\",\"cdnPath\":\"vendor_inventory/a.jpg\"}],"
            + "\"searchTags\":[\"월계수\"],"
            + "\"contents\":[{\"contentsType\":\"TEXT\",\"contentDetails\":[{\"content\":\"<p>쿠팡</p>\",\"detailType\":\"TEXT\"}]}],"
            + "\"attributes\":[{\"attributeTypeName\":\"수량\",\"attributeValueName\":\"1개\"}],\"notices\":[]}";

    private static String coupangProduct(String bundleInfo, String items) {
        return "{\"code\":\"SUCCESS\",\"data\":{\"sellerProductId\":123456789,\"sellerProductName\":\"쿠팡 등록명\","
                + "\"displayProductName\":\"쿠팡 노출명\",\"displayCategoryCode\":56137,"
                + "\"saleStartedAt\":\"2022-07-25T00:00:00\",\"saleEndedAt\":\"2099-01-01T23:59:59\","
                + "\"brand\":\"쿠팡브랜드\",\"requested\":false,\"outboundShippingPlaceCode\":\"OUT-9\","
                + "\"returnCenterCode\":\"RC-9\"" + bundleInfo + ",\"items\":[" + items + "]}}";
    }

    private static final String COUPANG_PRODUCT = coupangProduct("", COUPANG_ITEM);
    private static final String COUPANG_PRODUCT_AB = coupangProduct(",\"bundleInfo\":{\"bundleType\":\"AB\"}", COUPANG_ITEM);
    private static final String COUPANG_PRODUCT_PENDING = coupangProduct("", COUPANG_ITEM.replace(
            "\"sellerProductItemId\":777,\"vendorItemId\":888,\"itemName\":\"45g 1개\"", "\"itemName\":\"1세트\""));
    private static final String COUPANG_PRODUCT_PARTIAL = coupangProduct("", COUPANG_ITEM
            + ",{\"sellerProductItemId\":999,\"itemName\":\"심사중 옵션\",\"salePrice\":5000}");

    private static ProductListingOption pairedOption() {
        return ProductListingOption.builder().id(1L).optionName("45g 1개")
                .sellingPrice(new BigDecimal("8000")).originalPrice(new BigDecimal("9000")).stockQuantity(50)
                .active(true).sellerProductItemId("777").platformOptionId("888")
                .categoryAttributes(new java.util.LinkedHashMap<>(Map.of("수량", "1개"))).build();
    }

    private static ProductListingOption newOption() {
        return ProductListingOption.builder().id(2L).optionName("2세트")
                .sellingPrice(new BigDecimal("20000")).active(true).build();
    }

    private static ProductListingOption offOption() {
        return ProductListingOption.builder().id(3L).optionName("3세트")
                .sellingPrice(new BigDecimal("30000")).active(false).build();
    }

    private static ProductListingOption extraOption() {
        return ProductListingOption.builder().id(4L).optionName("4세트")
                .sellingPrice(new BigDecimal("40000")).active(true).build();
    }

    private static ResolvedShippingConfig emptyShipping() {
        return new ResolvedShippingConfig(null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null);
    }

    private static GeneratedProductData defaultGen() {
        return GeneratedProductData.builder().thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>").build();
    }

    private void givenProduct(String product) {
        given(client.get(endsWith("/123456789"), eq(""), any())).willReturn(product);
    }

    private void givenOptions(ProductListingOption... options) {
        given(productListingOptionRepository.findByProductListingId(100L)).willReturn(List.of(options));
    }

    private void givenCategory56137() {
        lenient().when(masterChannelConfigService.resolveChannelCategory(any()))
                .thenReturn(channelCategory("56137", false));
    }

    private ArgumentCaptor<String> capturePut() {
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        given(client.put(anyString(), payload.capture(), any())).willReturn("{\"code\":\"SUCCESS\"}");
        return payload;
    }

    /** The Given of previewUpdate_listsOnlyDifferingItemsInOrder: everything equal but the display name and shipping. */
    private ProductListing givenAllButNameAndShippingSame(String product, ProductListingOption... options) {
        givenProduct(product);
        givenOptions(options);
        lenient().when(tagMergeService.resolveTags(any())).thenReturn(List.of("월계수"));
        givenCategory56137();
        return cell().toBuilder().registrationName("쿠팡 등록명").build();
    }

    private static GeneratedProductData marketGen() {
        return GeneratedProductData.builder().thumbnailUrl("https://s3/thumb.jpg").detailHtml("<p>셀</p>")
                .thumbnailSource(com.pms.domain.GeneratedContentSource.MARKET)
                .source(com.pms.domain.GeneratedContentSource.MARKET).build();
    }

    // D1 · D6 · D18 · D20: only the picked display name is ours; every other read value goes back as read.
    @Test
    void update_pickedDisplayNameOnly_keepsEveryOtherReceivedValue() throws Exception {
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption());
        ArgumentCaptor<String> payload = capturePut();

        PushOutcome outcome = adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(ListingUpdateItem.DISPLAY_NAME), List.of()));

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("displayProductName").asText()).isEqualTo("셀");
        assertThat(json.path("sellerProductName").asText()).isEqualTo("쿠팡 등록명");
        assertThat(json.path("saleStartedAt").asText()).isEqualTo("2022-07-25T00:00:00");
        assertThat(json.path("saleEndedAt").asText()).isEqualTo("2099-01-01T23:59:59");
        assertThat(json.path("brand").asText()).isEqualTo("쿠팡브랜드");
        assertThat(json.path("outboundShippingPlaceCode").asText()).isEqualTo("OUT-9");
        assertThat(json.path("requested").asBoolean()).isTrue();
        assertThat(json.path("vendorId").asText()).isEqualTo("V1");
        assertThat(json.path("vendorUserId").asText()).isEqualTo("wing-user");
        assertThat(json.has("bundleInfo")).isFalse();
        assertThat(json.path("items")).hasSize(1);
        assertThat(json.path("items").get(0).path("itemName").asText()).isEqualTo("45g 1개");
        assertThat(json.path("items").get(0).path("unitCount").asInt()).isEqualTo(3);
        assertThat(json.path("items").get(0).path("taxType").asText()).isEqualTo("FREE");
        verify(client, times(1)).get(anyString(), anyString(), any());
        verify(client, times(1)).put(anyString(), anyString(), any());
        verify(masterChannelConfigService, never()).resolveChannelCategory(any());
        verify(shippingConfigResolver, never()).resolve(any());
        assertThat(outcome.marketBundleType()).isNull();
        assertThat(outcome.grandTotalSend()).isNull();
        assertThat(outcome.skipped()).isFalse();
    }

    // D2 · D16: a product read without bundleInfo is sent without it — no 400, the master is not consulted.
    @Test
    void update_noBundleInfo_sendsWithoutBundleInfo() throws Exception {
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption());
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("56137", false));
        ArgumentCaptor<String> payload = capturePut();

        PushOutcome outcome = adapter.updateAndReport(mixedCell(null), defaultGen(), acct());

        assertThat(objectMapper.readTree(payload.getValue()).has("bundleInfo")).isFalse();
        verify(masterProductService, never()).isBundle(any());
        assertThat(outcome.marketBundleType()).isNull();
    }

    // D2 · D16: a received AB is kept and an overwritten option sends search options only (FEATURE_2610_38 / D24).
    @Test
    void update_receivedAbBundle_keptAndSearchOptionsOnly() throws Exception {
        givenProduct(COUPANG_PRODUCT_AB);
        givenAbSchema();
        given(masterChannelConfigService.resolveChannelCategory(any())).willReturn(channelCategory("cat-1", false));
        java.util.LinkedHashMap<String, String> attributes = new java.util.LinkedHashMap<>();
        attributes.put("원산지", "국내산");
        attributes.put("수량", "1");
        givenOptions(pairedOption().toBuilder().categoryAttributes(attributes).build());
        ArgumentCaptor<String> payload = capturePut();

        PushOutcome outcome = adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(ListingUpdateItem.ATTRIBUTES), List.of()));

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.path("bundleInfo").path("bundleType").asText()).isEqualTo("AB");
        JsonNode sent = json.path("items").get(0).path("attributes");
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).path("attributeTypeName").asText()).isEqualTo("원산지");
        assertThat(sent.get(0).path("exposed").asText()).isEqualTo("NONE");
        assertThat(outcome.marketBundleType()).isEqualTo("AB");
        verify(client, times(1)).get(anyString(), anyString(), any());
    }

    // D15: the shipping config is checked only when shipping·return is overwritten.
    @Test
    void update_unpickedShippingIncomplete_isNotChecked() throws Exception {
        lenient().when(shippingConfigResolver.resolve(any())).thenReturn(emptyShipping());
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption());
        ArgumentCaptor<String> payload = capturePut();

        adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(ListingUpdateItem.DISPLAY_NAME), List.of()));

        verify(client, times(1)).put(anyString(), anyString(), any());
        assertThat(objectMapper.readTree(payload.getValue()).path("outboundShippingPlaceCode").asText())
                .isEqualTo("OUT-9");
    }

    @Test
    void update_pickedShippingIncomplete_throwsBeforePut() {
        given(shippingConfigResolver.resolve(any())).willReturn(emptyShipping());
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption());

        assertThatThrownBy(() -> adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(ListingUpdateItem.SHIPPING), List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("배송설정 미완료");
        verify(client, never()).put(anyString(), anyString(), any());
    }

    // D24 · D25: a picked new option is appended with oclyx values; the fixed values follow the first read option.
    @Test
    void update_newOptionAdded_followsFirstItemFixedValues() throws Exception {
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption(), newOption());
        givenCategory56137();
        ArgumentCaptor<String> payload = capturePut();

        adapter.updateAndReport(cell(), defaultGen(), acct(), ListingUpdateSelection.request(List.of(), List.of(2L)));

        JsonNode items = objectMapper.readTree(payload.getValue()).path("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).path("itemName").asText()).isEqualTo("45g 1개");
        JsonNode added = items.get(1);
        assertThat(added.has("sellerProductItemId")).isFalse();
        assertThat(added.has("vendorItemId")).isFalse();
        assertThat(added.path("itemName").asText()).isEqualTo("2세트");
        assertThat(added.path("salePrice").asInt()).isEqualTo(20000);
        assertThat(added.path("originalPrice").asInt()).isEqualTo(20000);
        assertThat(added.path("unitCount").asInt()).isEqualTo(3);
        assertThat(added.path("maximumBuyForPerson").asInt()).isEqualTo(2);
        assertThat(added.path("maximumBuyForPersonPeriod").asInt()).isEqualTo(7);
        assertThat(added.path("outboundShippingTimeDay").asInt()).isEqualTo(2);
        assertThat(added.path("taxType").asText()).isEqualTo("FREE");
        assertThat(added.path("certifications").get(0).path("certificationType").asText()).isEqualTo("ETC");
    }

    // D24: an unchecked new option is not sent.
    @Test
    void update_newOptionNotPicked_isNotSent() throws Exception {
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption(), newOption());
        givenCategory56137();
        ArgumentCaptor<String> payload = capturePut();

        adapter.updateAndReport(cell(), defaultGen(), acct(), ListingUpdateSelection.request(List.of(), List.of()));

        assertThat(objectMapper.readTree(payload.getValue()).path("items")).hasSize(1);
    }

    // D8: an option turned off in oclyx is not paired — its Coupang option goes back as read.
    @Test
    void update_inactiveOption_keepsReceivedItem() throws Exception {
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption().toBuilder().active(false).optionName("바꾼 이름").build());
        ArgumentCaptor<String> payload = capturePut();

        adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(ListingUpdateItem.OPTION_NAME), List.of()));

        JsonNode items = objectMapper.readTree(payload.getValue()).path("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).path("itemName").asText()).isEqualTo("45g 1개");
    }

    // D24 · D30: adding an option to a received AB product that already has one → 400 before the PUT.
    @Test
    void update_abWithNewOption_throwsMixedBundleBeforePut() {
        givenProduct(COUPANG_PRODUCT_AB);
        givenAbSchema();
        lenient().when(masterChannelConfigService.resolveChannelCategory(any()))
                .thenReturn(channelCategory("cat-1", false));
        givenOptions(pairedOption(), newOption());

        assertThatThrownBy(() -> adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(), List.of(2L))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(CoupangListingAdapter.MIXED_BUNDLE_ONE_OPTION);
        verify(client, never()).put(anyString(), anyString(), any());
    }

    // D20 · R6: a 4xx refusal is a 400 carrying Coupang's message.
    @Test
    void update_rejected4xx_throws400WithCoupangMessage() {
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption());
        given(client.put(anyString(), anyString(), any())).willThrow(HttpClientErrorException.create(
                HttpStatus.BAD_REQUEST, "Bad Request", HttpHeaders.EMPTY,
                "{\"code\":\"ERROR\",\"message\":\"수정 불가 칸\"}".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8));

        assertThatThrownBy(() -> adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(ListingUpdateItem.DISPLAY_NAME), List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("쿠팡이 상품 수정을 거부했습니다: 수정 불가 칸");
    }

    // D26: a batch push whose six items all equal Coupang sends nothing.
    @Test
    void update_batchAllSame_notSent() {
        ProductListing cell = givenAllButNameAndShippingSame(COUPANG_PRODUCT, pairedOption());

        PushOutcome outcome = adapter.updateAndReport(cell, marketGen(), acct(), ListingUpdateSelection.batch());

        assertThat(outcome.skipped()).isTrue();
        verify(client, never()).put(anyString(), anyString(), any());
    }

    // D3 · D6 · D7 · D19: only the differing items, in D6 order; one GET, no PUT.
    @Test
    void previewUpdate_listsOnlyDifferingItemsInOrder() {
        ProductListing cell = givenAllButNameAndShippingSame(COUPANG_PRODUCT, pairedOption());

        ListingUpdatePreviewResponse preview = adapter.previewUpdate(cell, marketGen(), acct());

        assertThat(preview.items()).extracting(ListingUpdatePreviewResponse.Line::key)
                .containsExactly(ListingUpdateItem.DISPLAY_NAME, ListingUpdateItem.SHIPPING);
        assertThat(preview.items().get(0).coupangValue()).isEqualTo("쿠팡 노출명");
        assertThat(preview.items().get(0).oclyxValue()).isEqualTo("셀");
        assertThat(preview.items().get(0).selectable()).isTrue();
        assertThat(preview.items().get(1).oclyxValue()).contains("출고지 코드 OUT-1");
        assertThat(preview.items().get(1).coupangValue()).contains("출고지 코드 OUT-9");
        assertThat(preview.optionLines()).isEmpty();
        verify(client, times(1)).get(anyString(), anyString(), any());
        verify(client, never()).put(anyString(), anyString(), any());
    }

    // D15 · R5: an item whose oclyx value cannot be built is listed unselectable, never a 400.
    @Test
    void previewUpdate_uncheckableWhenOclyxValueMissing() {
        ProductListing cell = givenAllButNameAndShippingSame(COUPANG_PRODUCT, pairedOption());
        given(shippingConfigResolver.resolve(any())).willReturn(emptyShipping());

        ListingUpdatePreviewResponse preview = adapter.previewUpdate(cell, marketGen(), acct());

        ListingUpdatePreviewResponse.Line shipping = preview.items().stream()
                .filter(l -> l.key() == ListingUpdateItem.SHIPPING).findFirst().orElseThrow();
        assertThat(shipping.selectable()).isFalse();
        assertThat(shipping.unavailableReason()).contains("배송설정 미완료");
        assertThat(shipping.oclyxValue()).isNull();
        assertThat(shipping.options()).isEmpty();
    }

    // D24 · D28: the option lines = active options without a Coupang pair (an inactive one is not listed).
    @Test
    void previewUpdate_listsNewOption() {
        ProductListing cell = givenAllButNameAndShippingSame(COUPANG_PRODUCT, pairedOption(), newOption(), offOption());

        ListingUpdatePreviewResponse preview = adapter.previewUpdate(cell, marketGen(), acct());

        assertThat(preview.approvalPending()).isFalse();
        assertThat(preview.mixedBundle()).isFalse();
        assertThat(preview.optionLines()).containsExactly(
                new ListingUpdatePreviewResponse.OptionChoice(2L, "2세트", true));
    }

    // D27 ① · D29: awaiting approval = product-level items only, every option as a line checked by its on/off.
    @Test
    void previewUpdate_approvalPending_listsAllOptionsCheckedByActive() {
        ProductListing cell = givenAllButNameAndShippingSame(COUPANG_PRODUCT_PENDING, newOption(), offOption());

        ListingUpdatePreviewResponse preview = adapter.previewUpdate(cell, marketGen(), acct());

        assertThat(preview.approvalPending()).isTrue();
        assertThat(preview.items()).extracting(ListingUpdatePreviewResponse.Line::key)
                .containsExactly(ListingUpdateItem.DISPLAY_NAME, ListingUpdateItem.SHIPPING);
        assertThat(preview.optionLines()).containsExactly(
                new ListingUpdatePreviewResponse.OptionChoice(2L, "2세트", true),
                new ListingUpdatePreviewResponse.OptionChoice(3L, "3세트", false));
    }

    // D27 · D29 · D31: awaiting approval = the read options are replaced by the picked ones (fixed values from the
    // first read option); the product-level values stay as read.
    @Test
    void update_approvalPending_replacesItemsWithPickedOptions() throws Exception {
        givenProduct(COUPANG_PRODUCT_PENDING);
        givenOptions(newOption(), offOption());
        givenCategory56137();
        ArgumentCaptor<String> payload = capturePut();

        PushOutcome outcome = adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(ListingUpdateItem.DISPLAY_NAME), List.of(2L, 3L)));

        JsonNode json = objectMapper.readTree(payload.getValue());
        JsonNode items = json.path("items");
        assertThat(items).hasSize(2);
        assertThat(items).extracting(i -> i.path("itemName").asText()).containsExactly("2세트", "3세트");
        for (JsonNode item : items) {
            assertThat(item.path("unitCount").asInt()).isEqualTo(3);
            assertThat(item.path("taxType").asText()).isEqualTo("FREE");
            assertThat(item.has("sellerProductItemId")).isFalse();
            assertThat(item.has("vendorItemId")).isFalse();
        }
        assertThat(json.path("displayProductName").asText()).isEqualTo("셀");
        assertThat(json.path("saleStartedAt").asText()).isEqualTo("2022-07-25T00:00:00");
        assertThat(outcome.optionActive()).isEqualTo(Map.of(2L, true, 3L, true));
    }

    // D28: a Coupang option without a vendorItemId is dropped; the unpaired active option takes its place.
    @Test
    void update_partialApproval_dropsUnnumberedCoupangItems() throws Exception {
        givenProduct(COUPANG_PRODUCT_PARTIAL);
        givenOptions(pairedOption(), newOption());
        givenCategory56137();
        ArgumentCaptor<String> payload = capturePut();

        adapter.updateAndReport(cell(), defaultGen(), acct());

        JsonNode items = objectMapper.readTree(payload.getValue()).path("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).path("vendorItemId").asText()).isEqualTo("888");
        assertThat(items.get(1).path("itemName").asText()).isEqualTo("2세트");
        assertThat(payload.getValue()).doesNotContain("심사중 옵션");
    }

    // R11: nothing left on a product awaiting approval → 400 before the PUT.
    @Test
    void update_approvalPendingNothingPicked_throws400() {
        givenProduct(COUPANG_PRODUCT_PENDING);
        givenOptions(newOption());

        assertThatThrownBy(() -> adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(), List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("활성 옵션 없음");
        verify(client, never()).put(anyString(), anyString(), any());
    }

    // D31 · R12: a [수정 요청] reports the shown option lines' on/off (the paired option 1 is not a line).
    @Test
    void update_request_reportsOptionChoice() throws Exception {
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption(), newOption(), extraOption());
        givenCategory56137();
        ArgumentCaptor<String> payload = capturePut();

        PushOutcome outcome = adapter.updateAndReport(cell(), defaultGen(), acct(),
                ListingUpdateSelection.request(List.of(), List.of(2L)));

        assertThat(objectMapper.readTree(payload.getValue()).path("items"))
                .extracting(i -> i.path("itemName").asText()).containsExactly("45g 1개", "2세트");
        assertThat(outcome.optionActive()).isEqualTo(Map.of(2L, true, 4L, false));
    }

    // D24 · D31: a batch push adds every active new option and reports no option choice.
    @Test
    void update_batch_reportsNoOptionChoice() throws Exception {
        givenProduct(COUPANG_PRODUCT);
        givenOptions(pairedOption(), newOption(), extraOption());
        givenCategory56137();
        ArgumentCaptor<String> payload = capturePut();

        PushOutcome outcome = adapter.updateAndReport(cell(), defaultGen(), acct(), ListingUpdateSelection.batch());

        assertThat(objectMapper.readTree(payload.getValue()).path("items"))
                .extracting(i -> i.path("itemName").asText()).containsExactly("45g 1개", "2세트", "4세트");
        assertThat(outcome.optionActive()).isEmpty();
        assertThat(outcome.skipped()).isFalse();
    }

    // D27 ②: a product awaiting approval is never skipped by a batch push.
    @Test
    void update_approvalPendingBatch_isNotSkipped() throws Exception {
        ProductListing cell = givenAllButNameAndShippingSame(COUPANG_PRODUCT_PENDING, newOption());
        ArgumentCaptor<String> payload = capturePut();

        PushOutcome outcome = adapter.updateAndReport(cell, marketGen(), acct(), ListingUpdateSelection.batch());

        assertThat(outcome.skipped()).isFalse();
        verify(client, times(1)).put(anyString(), anyString(), any());
        JsonNode items = objectMapper.readTree(payload.getValue()).path("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).path("itemName").asText()).isEqualTo("2세트");
    }
}
