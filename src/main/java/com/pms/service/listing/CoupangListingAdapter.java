package com.pms.service.listing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pms.domain.CoupangAccountCredential;
import com.pms.domain.GeneratedContentSource;
import com.pms.domain.GeneratedProductData;
import com.pms.domain.GrandTotalSend;
import com.pms.domain.ListingMarketImage;
import com.pms.domain.ListingMarketValueGroup;
import com.pms.domain.ListingStatus;
import com.pms.domain.ListingUpdateItem;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.Platform;
import com.pms.domain.PlatformCategory;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.repository.ListingMarketImageRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.config.CoupangProperties;
import com.pms.dto.response.ListingUpdatePreviewResponse;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.service.MasterChannelConfigService;
import com.pms.service.MasterProductService;
import com.pms.service.OptionCheckSuffixResolver;
import com.pms.service.RegistrationNameGenerator;
import com.pms.service.coupang.CoupangApiClient;
import com.pms.service.coupang.CoupangCredentials;
import com.pms.service.listing.category.CategoryAttribute;
import com.pms.service.listing.category.CategoryMetaSchema;
import com.pms.service.listing.category.CategoryNotice;
import com.pms.service.listing.category.CoupangCategoryMeta;
import com.pms.service.listing.category.OptionCategoryMeta;
import com.pms.service.listing.shipping.ResolvedShippingConfig;
import com.pms.service.listing.shipping.CoupangShippingConfigResolver;
import com.pms.service.listing.shipping.ShippingOverrideKeys;
import com.pms.service.listing.shipping.ShippingReadiness;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Coupang {@link ListingChannel} adapter (FEATURE_2608_06 / 3c) — HTTP only, no cell state changes.
 *
 * <p>⚠️ Payload details (§4-4) are this adapter's internal concern and are validated against the local
 * {@link com.pms.service.coupang.MockCoupangApiClient} fixture — real-account required fields
 * (displayCategoryCode/returnCenterCode etc.) are follow-up (verified once a live account exists). A register
 * failure propagates as an exception (no cell last_error column this step — CUT).</p>
 */
@Component
@RequiredArgsConstructor
public class CoupangListingAdapter implements ListingChannel {

    private static final Logger log = LoggerFactory.getLogger(CoupangListingAdapter.class);

    private static final String SELLER_PRODUCTS =
            "/v2/providers/seller_api/apis/api/v1/marketplace/seller-products";
    private static final String STATUS_REJECTED = "승인반려";
    private static final String STATUS_PARTIALLY_APPROVED = "부분승인완료";

    /**
     * 온보딩(2026-09-19): 이미지 경로가 상대일 때 붙이는 접두어.
     *
     * <p>운영 실측(표본 22개 상품 / URL 95개): {@code thumbnailImages} 는 <b>22건 전부(100%)</b> 상대 경로였고
     * {@code detailImages} 는 75개 중 15개(20%)가 상대였다(상대형 2건은 각각 8장·7장이 전부 상대). 상대 경로 앞에
     * 이 접두어를 붙여 내려받으면 <b>30/30 이 HTTP 200</b> 에 {@code image/jpeg}·{@code image/png}(매직바이트 확인),
     * 절대 URL 은 그대로 15/15 가 200 이었다. 호스트는 {@code image1.coupangcdn.com} 단일이고 쿼리스트링은 없었다.</p>
     */
    private static final String IMAGE_HOST_PREFIX = "https://image1.coupangcdn.com/image/";

    /** {@code http://}·{@code https://} 등 스킴이 이미 붙어 있는지 판별한다(RFC 3986 scheme 문법). */
    private static final Pattern URL_SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.\\-]*://");

    // Register defaults (73). saleStartedAt = now; saleEndedAt = far future (sale period not user-input).
    private static final DateTimeFormatter SALE_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final String SALE_ENDED_AT = "2099-12-31T23:59:59";
    // 108/D1: approval request is the operational default (user decision 2026-09-01) — [마켓 등록] and
    // [수정 요청] both submit for review. ⚠️ Trade-off: once approved, the product/options can no longer be
    // physically deleted on Coupang (stop-selling only).
    private static final boolean DEFAULT_REQUESTED = true;
    // 93: contents[] structure. The docs' only sample is TEXT + an HTML string in `content` (no HTML-type
    // sample exists) → both fixed to TEXT; a live-account 400 here is fixed by changing these two constants.
    private static final String CONTENTS_TYPE = "TEXT";
    /** FEATURE_2611_11 / D37: Coupang's main-photo type in {@code images[].imageType}. */
    private static final String IMAGE_TYPE_REPRESENTATION = "REPRESENTATION";
    private static final String CONTENT_DETAIL_TYPE = "TEXT";
    // 93: certifications is required even when no certification applies → a single NOT_REQUIRED sentinel on
    // every item. Parsing the category's real certification types is follow-up (after a live-account error).
    private static final List<Map<String, Object>> NOT_REQUIRED_CERTIFICATIONS =
            List.of(Map.of("certificationType", "NOT_REQUIRED", "certificationCode", ""));
    // 93: Coupang caps sellerProductName at 100 chars.
    private static final int MAX_SELLER_PRODUCT_NAME_LENGTH = 100;
    // 2609_67: Coupang caps the sellerProductName SEARCH term at 20 chars (list API). 🔴 조용히 자르지 않는다 —
    // 잘린 줄 모르면 엉뚱한 결과를 보게 된다(PLAN/D3) → 400 으로 돌려준다.
    private static final int SEARCH_NAME_MAX_LENGTH = 20;
    // 2609_67: documented max is 100; 50 keeps one page useful without inflating the response.
    private static final int SEARCH_PAGE_SIZE = 50;
    // 96 ④: a value made of digits only (optionally signed / decimal) is the one that still needs its unit.
    private static final Pattern NUMERIC_VALUE = Pattern.compile("^-?\\d+(\\.\\d+)?$");
    // 2609_45/D4: "number + trailing text" — group(1) the number, group(2) the suffix (see stripUnit).
    private static final Pattern NUMBER_WITH_SUFFIX = Pattern.compile("^(-?\\d+(?:\\.\\d+)?)(\\D.*)$");
    // 온보딩(2026-09-19): <img src> of a detail-HTML block — group 2/3/4 = double-quoted / single-quoted /
    // bare value. DOTALL so a tag broken across lines still matches (detail HTML is machine-written).
    private static final Pattern IMG_SRC = Pattern.compile(
            "<img\\b[^>]*?\\bsrc\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    // 96 ④: Coupang's documented cap for attributeValueName (warn only — see withUnit).
    private static final int MAX_ATTRIBUTE_VALUE_LENGTH = 30;
    // FEATURE_2610_34 / D4 · D21: a new registration rejected with this text is sent once more without 총 수량.
    // "… 구매 옵션 값 혹은 단위가 존재합니다" does not contain it, so a unit rejection never retries.
    static final String INVALID_PURCHASE_OPTION = "유효하지 않은 구매 옵션이 존재합니다";
    // FEATURE_2610_34 / D8 · D23: a push without 총 수량 rejected with this text is sent once more with it.
    static final String GRAND_TOTAL_REQUIRED = "필수 옵션이(총 수량)";
    // FEATURE_2610_34 / D24: the 400 texts of a failed retry; Coupang's second message follows.
    static final String RETRY_WITHOUT_FAILED = "총 수량을 빼고도 다시 시도했지만 쿠팡이 거부했습니다: ";
    static final String RETRY_WITH_FAILED = "총 수량을 다시 넣고도 다시 시도했지만 쿠팡이 거부했습니다: ";
    // FEATURE_2610_36 / D2 · D9: the two values of the product-level bundleInfo.bundleType.
    static final String BUNDLE_SINGLE = "SINGLE";
    static final String BUNDLE_AB = "AB";
    // FEATURE_2610_36 / D3: the 400 text of a mixed-composition (AB) payload with two or more active options.
    static final String MIXED_BUNDLE_ONE_OPTION =
            "쿠팡은 혼합 구성 상품에 옵션 1개만 올릴 수 있습니다. 이 쿠팡 판매채널에서 옵션을 하나만 켜 두고 다시 등록하세요";
    // FEATURE_2610_38 / D24: the 400 text when a mixed-composition (AB) option has no search-option attribute value.
    static final String AB_SEARCH_ATTRIBUTE_REQUIRED =
            "쿠팡 혼합 구성 상품은 구매 옵션 속성(수량·중량 등)을 보낼 수 없어 검색 옵션 속성이 1개 이상 필요합니다: ";
    // FEATURE_2610_37 / D21: the 400 text of a registration Coupang refuses with no retry; Coupang's message follows.
    static final String REGISTER_REJECTED = "쿠팡이 상품 등록을 거부했습니다: ";
    // FEATURE_2611_25 / D20 · R6: the 400 text of a revision Coupang refuses; Coupang's message follows.
    static final String UPDATE_REJECTED = "쿠팡이 상품 수정을 거부했습니다: ";

    private final CoupangApiClient client;
    // 2609_19: only the per-item price path lives in config (unverified against a live account); the other
    // paths stay class constants.
    private final CoupangProperties properties;
    private final ObjectMapper objectMapper;
    private final ProductListingOptionRepository productListingOptionRepository;
    private final MasterProductOptionRepository masterProductOptionRepository;
    // Concrete (not the CategoryMetaAdapter interface) so a future NAVER impl doesn't make the bean ambiguous;
    // used only to derive the notice detail→group map for the payload (61). No cyclic dependency: the meta
    // adapter depends on the client + ObjectMapper only.
    private final CoupangCategoryMeta metaAdapter;
    private final MasterChannelConfigService masterChannelConfigService;
    private final TagMergeService tagMergeService;
    private final RegistrationNameGenerator registrationNameGenerator;
    private final OptionCheckSuffixResolver optionCheckSuffixResolver;
    private final MasterProductService masterProductService;
    // 75: resolves the shipping config field-wise (channel ?? master ?? account default) instead of reading
    // the raw account config directly. The adapter consumes the resolved record only.
    private final CoupangShippingConfigResolver shippingConfigResolver;
    /** FEATURE_2611_11 / D21: each option's market photos, sent per item. */
    private final ListingMarketImageRepository marketImageRepository;

    @Override
    public Platform platform() {
        return Platform.COUPANG;
    }

    @Override
    public String register(ProductListing cell, GeneratedProductData gen, MarketplaceAccount acct) {
        return registerAndReport(cell, gen, acct).platformProductId();
    }

    /**
     * FEATURE_2610_34: a new registration that learns, per Coupang category, whether 총 수량 must be left out.
     *
     * <p>The payload is built once; the other payload is the same one without the 총 수량 attribute. A payload that
     * carries no 총 수량 is sent once, exactly as before.</p>
     * <ol>
     *   <li>First try = without 총 수량 when the category remembers it (D3 · D10), else with it.</li>
     *   <li>Sent with it and rejected with {@link #INVALID_PURCHASE_OPTION} → one more try without it; a pass is
     *       remembered on the category (D1 · D2 · D4 · D21).</li>
     *   <li>Sent without it and rejected with {@link #GRAND_TOTAL_REQUIRED} → one more try with it; a pass clears the
     *       memory (D8 · D22).</li>
     *   <li>A failed second try → 400 with Coupang's second message (D5 · D24). Every other rejection — a data-less
     *       2xx or a 4xx — is a 400 with Coupang's message (FEATURE_2610_37 / D21); a 5xx stays the client's
     *       exception, and a 429 never gets here (the client throws its rate-limit error first).</li>
     * </ol>
     * Nothing is stored here — {@link PushOutcome} carries it to the orchestration.
     */
    @Override
    public PushOutcome registerAndReport(ProductListing cell, GeneratedProductData gen, MarketplaceAccount acct) {
        Map<String, Object> withGrandTotal = buildPayload(cell, gen, acct);
        Map<String, Object> withoutGrandTotal = withoutGrandTotal(withGrandTotal);
        String bundleType = sentBundleType(withGrandTotal);
        // FEATURE_2610_38: 총 수량 can be left out only when no item is left without attributes — an AB item whose only
        // search option is 총 수량 went out empty and was refused ("아이템의 속성값을 입력하지 않았습니다", 2026-10-29).
        boolean carriesGrandTotal = carriesGrandTotal(withGrandTotal) && omittable(withGrandTotal);
        PlatformCategory category = masterChannelConfigService.resolveChannelCategory(cell).category();
        boolean omitFirst = carriesGrandTotal && category.isGrandTotalOmitted();

        Attempt first = tryRegister(cell, omitFirst ? withoutGrandTotal : withGrandTotal, acct);
        if (first.productId() != null) {
            return new PushOutcome(first.productId(),
                    omitFirst ? GrandTotalSend.OMITTED : GrandTotalSend.SENT, null, false, bundleType);
        }
        if (!omitFirst && carriesGrandTotal && first.rejection().contains(INVALID_PURCHASE_OPTION)) {
            log.warn("[COUPANG-ADAPTER] register listing={} rejected with 총 수량, retrying without it: {}",
                    cell.getId(), first.rejection());
            Attempt second = tryRegister(cell, withoutGrandTotal, acct);
            if (second.productId() == null) {
                throw new IllegalArgumentException(RETRY_WITHOUT_FAILED + coupangMessage(second.rejection()));
            }
            return new PushOutcome(second.productId(), GrandTotalSend.OMITTED, category, true, bundleType);
        }
        if (omitFirst && first.rejection().contains(GRAND_TOTAL_REQUIRED)) {
            log.warn("[COUPANG-ADAPTER] register listing={} rejected without 총 수량, retrying with it: {}",
                    cell.getId(), first.rejection());
            Attempt second = tryRegister(cell, withGrandTotal, acct);
            if (second.productId() == null) {
                throw new IllegalArgumentException(RETRY_WITH_FAILED + coupangMessage(second.rejection()));
            }
            return new PushOutcome(second.productId(), GrandTotalSend.SENT, category, false, bundleType);
        }
        throw first.failure();
    }

    /**
     * One register POST (FEATURE_2610_34). A data-less 2xx and a non-2xx are both returned as a rejection — its body
     * is what D4 · D8 · D21 test — together with the exception thrown when that rejection is not retried.
     */
    private Attempt tryRegister(ProductListing cell, Map<String, Object> body, MarketplaceAccount acct) {
        String raw;
        try {
            raw = client.post(SELLER_PRODUCTS, writeJson(body), acct);
        } catch (RestClientResponseException e) {
            String rejection = e.getResponseBodyAsString();
            // FEATURE_2610_37 / D21: a 4xx is Coupang refusing the product → 400 with its message; a 5xx stays as is.
            return new Attempt(null, rejection, e.getStatusCode().is4xxClientError()
                    ? new IllegalArgumentException(REGISTER_REJECTED + coupangMessage(rejection), e) : e);
        }
        // Response data = sellerProductId (number or string) → return as String.
        JsonNode data = readJson(raw).path("data");
        if (data.isMissingNode() || data.isNull()) {
            // Coupang's rejection names no field (errorItems is null), so echo the option attributes we sent —
            // without them "유효하지 않은 구매 옵션 값 혹은 단위" cannot be traced to a value.
            String sent = describeItemAttributes(body);
            log.warn("[COUPANG-ADAPTER] register rejected listing={} sent attributes: {}", cell.getId(), sent);
            // FEATURE_2610_37 / D21: a data-less 2xx is Coupang refusing the product too → 400 with its message.
            return new Attempt(null, raw, new IllegalArgumentException(REGISTER_REJECTED + coupangMessage(raw)));
        }
        return new Attempt(data.asText(), null, null);
    }

    /**
     * Result of one register POST: {@code productId} on a pass; otherwise the rejection body and the exception to
     * throw when it is not retried.
     */
    private record Attempt(String productId, String rejection, RuntimeException failure) {
    }

    /** FEATURE_2610_34 / D24: Coupang's {@code message} of a rejection body; the whole body when it has none. */
    private String coupangMessage(String body) {
        try {
            JsonNode message = objectMapper.readTree(body).path("message");
            return message.isTextual() ? message.asText() : body;
        } catch (JsonProcessingException e) {
            return body;
        }
    }

    @Override
    public FetchResult fetchStatus(ProductListing cell, MarketplaceAccount acct) {
        // 2609_22: same GET, one parser. fetchStatus keeps its old contract and projects the status, the option ids,
        // (FEATURE_2610_27) the option prices and (FEATURE_2610_36) the bundle type out of the fuller read — so the two
        // paths can never drift on what a Coupang key means.
        ImportedProduct product = fetchProduct(cell.getPlatformProductId(), acct);
        List<FetchResult.OptionId> options = new ArrayList<>();
        // FEATURE_2610_27 / D13: the same GET already carries each item's salePrice — kept for readMarketPrices.
        Map<String, BigDecimal> priceByVendorItemId = new LinkedHashMap<>();
        for (ImportedProduct.Option option : product.options()) {
            options.add(new FetchResult.OptionId(
                    option.itemName(), option.vendorItemId(), option.sellerProductItemId()));
            if (option.vendorItemId() != null) {
                priceByVendorItemId.put(option.vendorItemId(), option.salePrice());
            }
        }
        return new FetchResult(product.status(), options, product.statusName(),
                new FetchResult.Prices(null, null, priceByVendorItemId), product.marketBundleType());
    }

    /**
     * FEATURE_2610_27 / D16: no extra call — the prices come from the {@link #fetchStatus} GET. An option is paired by
     * the vendorItemId it already carries ({@code platformOptionId}); an option without one is left out.
     */
    @Override
    public MarketPrices readMarketPrices(ProductListing cell, MarketplaceAccount acct, FetchResult fetched) {
        Map<String, BigDecimal> priceByVendorItemId = fetched.prices() == null
                ? Map.of() : fetched.prices().byMarketOptionId();
        Map<Long, MarketPrices.OptionPrice> byOptionId = new LinkedHashMap<>();
        for (ProductListingOption option : productListingOptionRepository.findByProductListingId(cell.getId())) {
            String vendorItemId = option.getPlatformOptionId();
            if (vendorItemId != null && priceByVendorItemId.containsKey(vendorItemId)) {
                byOptionId.put(option.getId(), new MarketPrices.OptionPrice(priceByVendorItemId.get(vendorItemId), null));
            }
        }
        return new MarketPrices(byOptionId);
    }

    @Override
    public ReviewNote fetchReviewNote(ProductListing cell, MarketplaceAccount acct, String statusName) {
        boolean rejected = STATUS_REJECTED.equals(statusName);
        boolean partial = STATUS_PARTIALLY_APPROVED.equals(statusName);
        if (!rejected && !partial) {
            return null;        // D9: no history call for any other status
        }
        // First page only (D28) — no query string = nextToken 1, maxPerPage 10.
        String raw = client.get(SELLER_PRODUCTS + "/" + cell.getPlatformProductId() + "/histories", "", acct);
        JsonNode latest = null;
        for (JsonNode row : readJson(raw).path("data")) {
            // D9: a rejection reads the newest 승인반려 row; D29: a partial approval reads the newest row.
            if (rejected && !STATUS_REJECTED.equals(asTextOrNull(row, "status"))) {
                continue;
            }
            // createdAt is yyyy-MM-dd'T'HH:mm:ss → lexicographic order IS chronological order. The
            // documentation shows newest-first but does not promise it, so the order is not trusted.
            if (latest == null || compareCreatedAt(row, latest) > 0) {
                latest = row;
            }
        }
        String comment = latest == null ? null : asTextOrNull(latest, "comment");
        return comment == null || comment.isBlank() ? ReviewNote.notFound() : ReviewNote.found(comment.trim());
    }

    /** null createdAt sorts first (oldest) — a row without a timestamp never wins over one that has it. */
    private static int compareCreatedAt(JsonNode a, JsonNode b) {
        String left = asTextOrNull(a, "createdAt");
        String right = asTextOrNull(b, "createdAt");
        if (left == null) {
            return right == null ? 0 : -1;
        }
        return right == null ? 1 : left.compareTo(right);
    }

    /**
     * 2609_22/D8: read the product as it currently exists on Coupang (first written for the import preview + commit).
     *
     * <p>⚠️ Only {@code statusName}/{@code items[]}/{@code itemName}/{@code vendorItemId}/
     * {@code sellerProductItemId} are confirmed against a live account (fetchStatus already read them). The
     * rest ({@code sellerProductName}·{@code displayCategoryCode}·{@code searchTags}·{@code salePrice}·
     * {@code originalPrice}·{@code maximumBuyCount}) are inferred from the register payload schema — every
     * one of them parses to {@code null} when absent rather than throwing, and the import service decides
     * what is fatal.</p>
     *
     * <p>2609_45/D4: the response also carries the category attributes/notices that were already stored on the
     * market, per item. They are flattened into the same map shape we store, and numeric attribute values are
     * stripped back to "number only" (see {@link #stripUnit}).</p>
     *
     * <p>FEATURE_2610_36 / D10: {@code data.bundleInfo.bundleType} comes from the documented response
     * (querying-product) and is not yet confirmed against a live account — absent or any other value parses to
     * {@code null}.</p>
     */
    @Override
    public ImportedProduct fetchProduct(String platformProductId, MarketplaceAccount acct) {
        JsonNode data = readProductData(platformProductId, acct);

        String categoryCode = asTextOrNull(data, "displayCategoryCode");
        // 2609_45/D4: the 기본 단위 of this category, read ONCE and reused for every item below. Skipped
        // entirely when no value even looks like "number + suffix" — fetchStatus goes through this same method
        // and must not pay a second GET for products whose attributes need no stripping.
        Map<String, String> unitByAttr = unitsForImport(data, categoryCode, acct);

        List<ImportedProduct.Option> options = new ArrayList<>();
        for (JsonNode item : data.path("items")) {
            options.add(new ImportedProduct.Option(
                    asTextOrNull(item, "itemName"),
                    asTextOrNull(item, "vendorItemId"),
                    asTextOrNull(item, "sellerProductItemId"),
                    asDecimalOrNull(item, "salePrice"),
                    asDecimalOrNull(item, "originalPrice"),
                    asIntOrNull(item, "maximumBuyCount"),
                    importedAttributes(item, unitByAttr),
                    importedNotices(item)));
        }
        // 73: searchTags lives at the ITEM level on Coupang → read the first item's set (every item carries
        // the same merged list when we push). No items = no tags, not an error.
        List<String> tags = new ArrayList<>();
        for (JsonNode tag : data.path("items").path(0).path("searchTags")) {
            String value = tag.asText(null);
            if (value != null && !value.isBlank()) {
                tags.add(value);
            }
        }
        return new ImportedProduct(
                asTextOrNull(data, "sellerProductName"),
                // 2609_67: 단건 응답에는 brand 가 있다(문서 확인 2026-09-21). 없으면 null — 판정하지 않는다.
                asTextOrNull(data, "brand"),
                categoryCode,
                mapStatus(data.path("statusName").asText("")),
                tags,
                // 2609_45/D4-2: 품목군 is a PRODUCT-level fact — every item repeats the same group.
                asTextOrNull(data.path("items").path(0).path("notices").path(0), "noticeCategoryName"),
                thumbnailImages(data),
                detailImages(data),
                options,
                asTextOrNull(data, "statusName"),
                asTextOrNull(data, "displayProductName"),
                marketBundleType(data),
                detailHtml(data),
                marketImages(data),
                null,
                importedShipping(data));
    }

    /**
     * FEATURE_2611_27 / R9: the 17 shipping fields of the product response, keyed by the listing's shipping override
     * keys ({@link ShippingOverrideKeys}), in {@code SHIPPING_FIELDS} order. A field that is absent, null or blank is
     * left out. The amounts are read as numbers and written without trailing zeros; {@code companyContactNumber} is
     * the one field stored under another key ({@code returnContactNumber}).
     */
    private static Map<String, String> importedShipping(JsonNode data) {
        Map<String, String> shipping = new LinkedHashMap<>();
        for (String[] field : SHIPPING_FIELDS) {
            String name = field[0];
            String value;
            if (SHIPPING_AMOUNTS.contains(name)) {
                BigDecimal amount = asDecimalOrNull(data, name);
                value = amount == null ? null : amount.stripTrailingZeros().toPlainString();
            } else {
                value = asTextOrNull(data, name);
            }
            if (value == null || value.isBlank()) {
                continue;
            }
            String key = "companyContactNumber".equals(name) ? ShippingOverrideKeys.RETURN_CONTACT_NUMBER : name;
            shipping.put(key, value);
        }
        return shipping;
    }

    /**
     * The product GET (2609_22/D8) — its {@code data} node as Coupang returned it. Shared by {@link #fetchProduct} and
     * the revision read (FEATURE_2611_25 / D1 · D14), so both read the same response the same way.
     */
    private JsonNode readProductData(String platformProductId, MarketplaceAccount acct) {
        String raw;
        try {
            raw = client.get(SELLER_PRODUCTS + "/" + platformProductId, "", acct);
        } catch (HttpClientErrorException.BadRequest e) {
            // 2026-10-16: right after an update request Coupang answers this GET with an opaque
            // 400 {"code":"DEFAULT"} for a minute or two, then serves it again. Surface it as a retryable
            // 400 instead of a 500.
            if (e.getResponseBodyAsString().contains("\"DEFAULT\"")) {
                throw new IllegalArgumentException(FETCH_IN_PROGRESS_MESSAGE);
            }
            throw e;
        }
        return readJson(raw).path("data");
    }

    /**
     * FEATURE_2611_11 / D21 · D37: every {@code items[].images[]} photo with its option and kind, in response order.
     * {@code REPRESENTATION} = the option's main photo; any other {@code imageType} is an additional photo and keeps
     * that type text so a push sends it back as it was. The product-level {@code data.images[]} is not read — Coupang
     * keeps the photos per option.
     */
    private static List<ImportedProduct.MarketImage> marketImages(JsonNode data) {
        List<ImportedProduct.MarketImage> images = new ArrayList<>();
        int index = 0;
        for (JsonNode item : data.path("items")) {
            String vendorItemId = asTextOrNull(item, "vendorItemId");
            String itemName = asTextOrNull(item, "itemName");
            for (JsonNode image : item.path("images")) {
                String url = asTextOrNull(image, "cdnPath");
                if (url == null || url.isBlank()) {
                    url = asTextOrNull(image, "vendorPath");
                }
                if (url == null || url.isBlank()) {
                    continue;
                }
                String type = asTextOrNull(image, "imageType");
                images.add(new ImportedProduct.MarketImage(index, vendorItemId, itemName,
                        IMAGE_TYPE_REPRESENTATION.equals(type), type, absoluteImageUrl(url.trim())));
            }
            index++;
        }
        return images;
    }

    /**
     * FEATURE_2611_11 / D2 · D23: the first item's {@code contents[]} as one HTML text — every item carries the same
     * detail. An {@code IMAGE} block becomes {@code <img src="…">} (the market address, not downloaded); a text block
     * is kept as written. Blocks are joined with a line break. null when there is none.
     */
    private static String detailHtml(JsonNode data) {
        List<String> parts = new ArrayList<>();
        for (JsonNode contents : data.path("items").path(0).path("contents")) {
            for (JsonNode detail : contents.path("contentDetails")) {
                String content = asTextOrNull(detail, "content");
                if (content == null || content.isBlank()) {
                    continue;
                }
                if ("IMAGE".equalsIgnoreCase(asTextOrNull(detail, "detailType"))) {
                    parts.add("<img src=\"" + absoluteImageUrl(content.trim()) + "\">");
                } else {
                    parts.add(content);
                }
            }
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    /** FEATURE_2610_36 / D9: {@code data.bundleInfo.bundleType} when it is {@code SINGLE} or {@code AB}, else null. */
    private static String marketBundleType(JsonNode data) {
        String value = asTextOrNull(data.path("bundleInfo"), "bundleType");
        return BUNDLE_SINGLE.equals(value) || BUNDLE_AB.equals(value) ? value : null;
    }

    /**
     * 2609_67: 상품명으로 이 계정의 마켓 상품을 검색한다(목록 API). <b>읽기 전용</b> — 저장 0회, 쿠팡 GET 1회.
     *
     * <p>🔴 목록 응답에는 <b>사진이 없다</b>(쿠팡 스펙, 문서 확인 2026-09-21) — 사진·옵션·속성은
     * {@link #fetchProduct} 로 한 건씩 읽는다. 상태 매핑은 {@link #mapStatus} 를 그대로 쓴다(단건 조회와 같은
     * 뜻이어야 한다).</p>
     *
     * <p>{@code nextToken} 은 응답 최상위 값이고, 마지막 페이지에서는 <b>빈 문자열</b>로 오므로 {@code null} 로
     * 정규화해 내린다 — 소비자는 "null 이면 마지막 페이지" 하나만 보면 된다.</p>
     */
    @Override
    public ChannelProductPage searchProducts(String name, String nextToken, MarketplaceAccount acct) {
        String term = name == null ? "" : name.trim();
        if (term.length() > SEARCH_NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("상품명 검색어는 20자까지입니다");
        }
        // 🔴 vendorId 는 이 목록 API 의 필수 파라미터다(fetchProduct/fetchStatus 는 query 가 "" 라 쓰지 않는다).
        StringBuilder query = new StringBuilder()
                .append("vendorId=").append(CoupangCredentials.of(acct).getVendorId())
                .append("&sellerProductName=").append(URLEncoder.encode(term, StandardCharsets.UTF_8))
                .append("&maxPerPage=").append(SEARCH_PAGE_SIZE);
        if (nextToken != null && !nextToken.isBlank()) {
            query.append("&nextToken=").append(URLEncoder.encode(nextToken, StandardCharsets.UTF_8));
        }
        JsonNode body = readJson(client.get(SELLER_PRODUCTS, query.toString(), acct));

        List<ChannelProductSummary> items = new ArrayList<>();
        for (JsonNode node : body.path("data")) {
            items.add(new ChannelProductSummary(
                    asTextOrNull(node, "sellerProductId"),
                    asTextOrNull(node, "sellerProductName"),
                    asTextOrNull(node, "brand"),
                    mapStatus(node.path("statusName").asText("")),
                    asTextOrNull(node, "createdAt")));
        }
        String next = asTextOrNull(body, "nextToken");
        return new ChannelProductPage(items, next == null || next.isBlank() ? null : next);
    }

    /**
     * 온보딩(2026-09-19): 대표/썸네일 이미지 URL. {@code images[]} lives at the ITEM level on the way in, the
     * same place {@code buildPayload} writes it — the product-level {@code data.images[]} is read first only
     * because a response that carries it there should not come back empty.
     *
     * <p>🔴 These are the marketplace's PROCESSED images (text and borders burned in). They are returned as a
     * separate list from {@link #detailImages} on purpose — merging the two would make it impossible for the
     * consumer to tell a processed thumbnail from a near-original product photo.</p>
     *
     * <p>Order is the response's own order (it carries the representation image first). Duplicates are dropped
     * because every item repeats the same image set. The only rewriting is {@link #absoluteImageUrl} — Coupang
     * returns these paths without a host (100% of the sample), so they are not usable addresses as sent.</p>
     */
    private static List<String> thumbnailImages(JsonNode data) {
        Set<String> seen = new LinkedHashSet<>();
        collectImages(data.path("images"), seen);
        for (JsonNode item : data.path("items")) {
            collectImages(item.path("images"), seen);
        }
        return List.copyOf(seen);
    }

    /** {@code images[]} → URL list. {@code cdnPath} is the marketplace copy; {@code vendorPath} is ours. */
    private static void collectImages(JsonNode images, Set<String> into) {
        for (JsonNode image : images) {
            String url = asTextOrNull(image, "cdnPath");
            if (url == null || url.isBlank()) {
                url = asTextOrNull(image, "vendorPath");
            }
            if (url != null && !url.isBlank()) {
                into.add(absoluteImageUrl(url.trim()));
            }
        }
    }

    /**
     * 온보딩(2026-09-19): 이미지 값을 주소로 성립하는 형태로 정규화한다 — 이것 하나만 한다.
     *
     * <p>Coupang returns most image paths WITHOUT a scheme or host ({@code vendor_inventory/0e21/….jpg}), which is
     * not a usable address on its own, so a value with no scheme gets {@link #IMAGE_HOST_PREFIX} prepended (a leading
     * {@code /} is dropped first so the result never contains a double slash).</p>
     *
     * <p>🔴 {@code http://} 는 {@code https://} 로 <b>올려서</b> 돌려준다(2026-09-21 정정). 원래는 "서버가
     * 칠 주소라 고쳐 쓸 이유가 없다"고 그대로 뒀는데, 2609_67·2609_68 이후 이 주소는 <b>화면에 그려지고
     * 사용자가 끌어다 물품에 넣는 값</b>이 됐다. 브라우저는 https 화면에서 http 이미지를 알아서 https 로
     * 올려 보여주므로 사진은 멀쩡히 보이는데, 그 문자열을 그대로 가져오기로 보내면 스킴 검사에 막혀
     * <b>보이는데 못 가져오는 사진</b>이 된다. 쿠팡 CDN 은 https 로 같은 파일을 준다.</p>
     *
     * <p>스킴이 있는 나머지 값과 프로토콜 상대 값({@code //host/…} → {@code https:})은 종전과 같다.</p>
     */
    private static String absoluteImageUrl(String value) {
        if (value.regionMatches(true, 0, "http://", 0, "http://".length())) {
            return "https://" + value.substring("http://".length());
        }
        if (URL_SCHEME.matcher(value).find()) {
            return value;
        }
        if (value.startsWith("//")) {
            return "https:" + value;
        }
        return IMAGE_HOST_PREFIX + (value.startsWith("/") ? value.substring(1) : value);
    }

    /**
     * 온보딩(2026-09-19): 상세 콘텐츠 이미지 URL, 설명 흐름 순서 그대로.
     *
     * <p>{@code items[].contents[].contentDetails[]} carries either an image URL directly ({@code detailType}
     * = {@code IMAGE}) or an HTML string ({@code TEXT} — what we ourselves push, see {@link #detailContents}).
     * Both shapes are handled because the response is not ours to choose: an imported product was written by
     * whoever created it on Coupang.</p>
     *
     * <p>🔴 URLs only — nothing is downloaded, copied into our storage or attached to anything here. Values that
     * arrive without a host go through {@link #absoluteImageUrl} (20% of the sample); order is untouched.</p>
     */
    private static List<String> detailImages(JsonNode data) {
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode item : data.path("items")) {
            for (JsonNode contents : item.path("contents")) {
                for (JsonNode detail : contents.path("contentDetails")) {
                    String content = asTextOrNull(detail, "content");
                    if (content == null || content.isBlank()) {
                        continue;
                    }
                    String type = asTextOrNull(detail, "detailType");
                    if ("IMAGE".equalsIgnoreCase(type) || isBareUrl(content)) {
                        seen.add(absoluteImageUrl(content.trim()));
                    } else {
                        for (String source : imageSources(content)) {
                            seen.add(absoluteImageUrl(source));
                        }
                    }
                }
            }
        }
        return List.copyOf(seen);
    }

    /** A content value that is the URL itself rather than markup around it. */
    private static boolean isBareUrl(String content) {
        String trimmed = content.trim();
        return !trimmed.contains("<") && (trimmed.startsWith("http://") || trimmed.startsWith("https://")
                || trimmed.startsWith("//"));
    }

    /**
     * Every {@code <img src>} of an HTML detail block, in document order (that order IS the explanation flow).
     * {@code &amp;} is unescaped because an HTML attribute carries it escaped while the URL does not.
     */
    private static List<String> imageSources(String html) {
        List<String> sources = new ArrayList<>();
        var matcher = IMG_SRC.matcher(html);
        while (matcher.find()) {
            String src = matcher.group(2) != null ? matcher.group(2)
                    : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
            if (src != null && !src.isBlank()) {
                sources.add(src.trim().replace("&amp;", "&"));
            }
        }
        return sources;
    }

    /**
     * 2609_45/D4: {@code items[].attributes[]} → our stored shape ({@code attributeTypeName → attributeValueName}).
     * Blank values are dropped (most of them are blank on a live response) so they never overwrite a real value.
     */
    private static Map<String, String> importedAttributes(JsonNode item, Map<String, String> unitByAttr) {
        Map<String, String> attributes = new LinkedHashMap<>();
        for (JsonNode attribute : item.path("attributes")) {
            String name = asTextOrNull(attribute, "attributeTypeName");
            String value = asTextOrNull(attribute, "attributeValueName");
            if (name == null || name.isBlank() || value == null || value.isBlank()) {
                continue;
            }
            attributes.put(name, stripUnit(name, value, unitByAttr));
        }
        return attributes;
    }

    /** 2609_45/D4: {@code items[].notices[]} → {@code noticeCategoryDetailName → content}. Blank values dropped. */
    private static Map<String, String> importedNotices(JsonNode item) {
        Map<String, String> notices = new LinkedHashMap<>();
        for (JsonNode notice : item.path("notices")) {
            String key = asTextOrNull(notice, "noticeCategoryDetailName");
            String content = asTextOrNull(notice, "content");
            if (key == null || key.isBlank() || content == null || content.isBlank()) {
                continue;
            }
            notices.put(key, content);
        }
        return notices;
    }

    /**
     * 2609_45/D4: attribute name → 기본 단위 for the product's own category, but only when it is actually
     * needed. {@code fetchProduct} is also what {@code fetchStatus} calls, so an unconditional meta call would
     * double the Coupang GETs of every approval refresh.
     */
    private Map<String, String> unitsForImport(JsonNode data, String categoryCode, MarketplaceAccount acct) {
        if (categoryCode == null || categoryCode.isBlank() || !hasUnitSuffixCandidate(data)) {
            return Map.of();
        }
        return metaAdapter.getMeta(acct, categoryCode).attributes().stream()
                .filter(a -> a.basicUnit() != null)
                .collect(Collectors.toMap(CategoryAttribute::name, CategoryAttribute::basicUnit, (a, b) -> a));
    }

    /** True when at least one attribute value looks like "number + suffix" — the only case stripUnit can act on. */
    private static boolean hasUnitSuffixCandidate(JsonNode data) {
        for (JsonNode item : data.path("items")) {
            for (JsonNode attribute : item.path("attributes")) {
                String value = asTextOrNull(attribute, "attributeValueName");
                if (value != null && NUMBER_WITH_SUFFIX.matcher(value.trim()).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 2609_45/D4: turn Coupang's {@code attributeValueName} back into our storage convention (number only).
     *
     * <p>🔴 The trailing text is dropped <b>only when it equals that attribute's {@code basicUnit} exactly</b>,
     * and only when what precedes it is a number:
     * {@code "36.9g"}(basicUnit=g) → {@code "36.9"} · {@code "6개"}(basicUnit=개) → {@code "6"} ·
     * {@code "1.5kg"}(basicUnit=g) → <b>{@code "1.5kg"} verbatim</b> (dropping it would mean 1.5g —
     * {@code usableUnits} is not consulted). Non-numeric values (SELECT-type "비건" etc.) are always verbatim.</p>
     *
     * <p>⚠️ This is NOT about double units: {@link #withUnit} only appends to bare numbers, so {@code "6개개"}
     * cannot happen. It exists because the master screen shows a number box + unit dropdown, and {@code "6개"}
     * in that box cannot be edited by the user.</p>
     */
    private static String stripUnit(String name, String value, Map<String, String> unitByAttr) {
        String trimmed = value.trim();
        var matcher = NUMBER_WITH_SUFFIX.matcher(trimmed);
        if (!matcher.matches()) {
            return value;
        }
        String unit = unitByAttr.get(name);
        return matcher.group(2).equals(unit) ? matcher.group(1) : value;
    }

    @Override
    public void update(ProductListing cell, GeneratedProductData gen, MarketplaceAccount acct) {
        updateAndReport(cell, gen, acct);
    }

    /**
     * FEATURE_2611_25 / D1 · D9 · D24: a revision without a selection = the [수정 요청] without a body — the D9 items are
     * overwritten and every active option line is added (no skipping). {@link #update} goes through here too.
     */
    @Override
    public PushOutcome updateAndReport(ProductListing cell, GeneratedProductData gen, MarketplaceAccount acct) {
        return updateAndReport(cell, gen, acct, ListingUpdateSelection.request(null, null));
    }

    /**
     * FEATURE_2611_27 / D29: Coupang sends attributes · notices (per option), search tags and the 17 shipping fields
     * from the listing's own values.
     */
    @Override
    public Set<ListingMarketValueGroup> marketValueGroups() {
        return EnumSet.allOf(ListingMarketValueGroup.class);
    }

    /** FEATURE_2611_25 / D12 · R2: a Coupang [수정 요청] opens the compare window first. */
    @Override
    public boolean comparesBeforeUpdate() {
        return true;
    }

    /** FEATURE_2611_25 / D8 · D23: Coupang keeps the options oclyx turned off as they were — nothing to revert. */
    @Override
    public boolean keepsInactiveOptionsOnUpdate() {
        return true;
    }

    /**
     * FEATURE_2611_25 / D3 · D7 · D14 · D15 · D19 · D24 · D27 · D29: one product GET, then the items whose oclyx value
     * differs from what Coupang holds (D6 order), the items whose oclyx value cannot be built (never a 400 here) and the
     * option lines to pick. No PUT, nothing stored.
     */
    @Override
    public ListingUpdatePreviewResponse previewUpdate(ProductListing cell, GeneratedProductData gen,
                                                      MarketplaceAccount acct) {
        Revision revision = readRevision(cell, acct);
        OclyxValues values = new OclyxValues(cell, gen, acct, revision);
        List<ListingUpdatePreviewResponse.Line> lines =
                compare(revision, values, EnumSet.allOf(ListingUpdateItem.class));
        List<ListingUpdatePreviewResponse.OptionChoice> choices = revision.optionLines().stream()
                .map(o -> new ListingUpdatePreviewResponse.OptionChoice(
                        o.getId(), o.getOptionName(), Boolean.TRUE.equals(o.getActive())))
                .toList();
        return new ListingUpdatePreviewResponse(cell.getId(), lines, revision.approvalPending(), revision.mixed(),
                choices);
    }

    /**
     * FEATURE_2611_25: a revision = read the product from Coupang again (D14), drop the Coupang options without a
     * vendorItemId (D27 · D28), overwrite only the picked items with the oclyx value (D1 · D6 · D18), append the option
     * lines to send (D24 · D25 · D29), PUT. Everything else of the read product goes back as read — {@code bundleInfo}
     * included, absent stays absent (D2 · D16 · D20).
     *
     * <ul>
     *   <li>A picked item whose oclyx value cannot be built is a 400 before the PUT (D15 · R5).</li>
     *   <li>A batch push whose picked items all equal Coupang and that sends no option line sends nothing
     *       ({@link PushOutcome#notSent()}, D26) — never for a product awaiting approval (D27 ②).</li>
     *   <li>FEATURE_2610_34 · D17: the grand total retry runs only when attributes are picked, judged on the items
     *       oclyx wrote the attributes of: a revision follows the listing's own grand total state, not the category
     *       memory (D6) — except a {@code SENT} listing whose category remembers it, which tries once without it
     *       (D11). Without it and rejected with {@link #GRAND_TOTAL_REQUIRED} → one more PUT with it
     *       ({@code SENT_CONFIRMED}, D16), a rejection again → 400 (D24). The memory itself is never changed by a
     *       revision (D17).</li>
     *   <li>Any other refusal (a 4xx · a 2xx whose {@code code} is not a success) is a 400 with Coupang's message
     *       (D20 · R6); a 5xx stays the client's exception.</li>
     *   <li>D31 · R12: a passed [수정 요청] reports the shown option lines' on/off; a batch push reports none.</li>
     * </ul>
     */
    @Override
    public PushOutcome updateAndReport(ProductListing cell, GeneratedProductData gen, MarketplaceAccount acct,
                                       ListingUpdateSelection selection) {
        Revision revision = readRevision(cell, acct);
        OclyxValues values = new OclyxValues(cell, gen, acct, revision);
        Set<ListingUpdateItem> picked = selection.overwrite();
        List<ProductListingOption> sendLines = revision.optionLines().stream()
                .filter(o -> selection.sends(o.getId(), Boolean.TRUE.equals(o.getActive())))
                .toList();
        // R11: nothing would be left on the product.
        if (revision.items().isEmpty() && sendLines.isEmpty()) {
            throw new IllegalArgumentException(NO_ACTIVE_OPTION);
        }
        if (selection.skipWhenUnchanged() && !revision.approvalPending() && sendLines.isEmpty()
                && compare(revision, values, picked).isEmpty()) {
            return PushOutcome.notSent();
        }

        ObjectNode body = revision.body();
        var cred = CoupangCredentials.of(acct);
        String vendorUserId = requireVendorUserId(cred);
        // D18: always ours.
        body.put("sellerProductId", cell.getPlatformProductId());
        body.set("vendorId", objectMapper.valueToTree(cred.getVendorId()));
        body.put("vendorUserId", vendorUserId);
        body.put("requested", true);
        List<Integer> written = new ArrayList<>();
        overwrite(revision, values, picked, written);
        appendOptionLines(revision, values, sendLines, written);

        GrandTotalSend grandTotalSend = picked.contains(ListingUpdateItem.ATTRIBUTES)
                ? sendWithGrandTotalRetry(cell, revision, values, written, acct)
                : sendOnce(body, acct);

        Map<Long, Boolean> optionActive = new LinkedHashMap<>();
        if (selection.savesOptionChoice()) {
            Set<Long> sentIds = sendLines.stream().map(ProductListingOption::getId).collect(Collectors.toSet());
            for (ProductListingOption line : revision.optionLines()) {
                optionActive.put(line.getId(), sentIds.contains(line.getId()));
            }
        }
        return new PushOutcome(null, grandTotalSend, null, false, revision.bundleType(), false,
                Collections.unmodifiableMap(optionActive));
    }

    // --- revision (FEATURE_2611_25) ---

    private static final String NO_ACTIVE_OPTION = "활성 옵션 없음";
    private static final String DISPLAY_NAME_MISSING = "노출상품명 미입력";
    private static final String COUPANG_DETAIL_TEXT = "쿠팡에 올라간 상세";
    private static final String NONE_TEXT = "(없음)";

    /** D27 ①: the items a product awaiting approval is compared on — every per-option item is oclyx's anyway. */
    private static final Set<ListingUpdateItem> PENDING_ITEMS = Collections.unmodifiableSet(EnumSet.of(
            ListingUpdateItem.REGISTRATION_NAME, ListingUpdateItem.DISPLAY_NAME,
            ListingUpdateItem.CATEGORY, ListingUpdateItem.SHIPPING));

    /**
     * D6 · R4: the 17 shipping·return fields (putShippingBlock 16 + extraInfoMessage) and their screen names, in order.
     */
    private static final String[][] SHIPPING_FIELDS = {
            {"outboundShippingPlaceCode", "출고지 코드"},
            {"returnCenterCode", "반품지 코드"},
            {"returnChargeName", "반품지 담당자"},
            {"companyContactNumber", "반품지 연락처"},
            {"returnZipCode", "반품지 우편번호"},
            {"returnAddress", "반품지 주소"},
            {"returnAddressDetail", "반품지 상세주소"},
            {"returnCharge", "반품 배송비"},
            {"deliveryChargeOnReturn", "초도반품 배송비"},
            {"deliveryMethod", "배송방법"},
            {"deliveryCompanyCode", "택배사"},
            {"deliveryChargeType", "배송비 종류"},
            {"deliveryCharge", "기본 배송비"},
            {"freeShipOverAmount", "무료배송 조건 금액"},
            {"remoteAreaDeliverable", "도서산간 배송"},
            {"unionDeliveryType", "묶음배송"},
            {"extraInfoMessage", "주문 안내 문구"}};
    private static final Set<String> SHIPPING_AMOUNTS =
            Set.of("returnCharge", "deliveryChargeOnReturn", "deliveryCharge", "freeShipOverAmount");

    /**
     * The product read for a revision (D14).
     *
     * @param data              the {@code data} node as Coupang returned it
     * @param body              its deep copy without the Coupang options lacking a vendorItemId (D27 · D28) — what
     *                          the PUT sends once overwritten
     * @param firstReceivedItem the first {@code items[]} entry as received, before any drop — D25's fixed values
     * @param bundleType        the {@code bundleInfo.bundleType} read ({@code SINGLE} · {@code AB} · null)
     * @param approvalPending   D27: no Coupang option carries a vendorItemId
     * @param activeOptions     the listing's active options (only they are paired · overwritten)
     * @param pairs             active option ↔ index of its Coupang option in {@code body.items} (D13)
     * @param optionLines       D24 · D28 active options without a pair · D29 every option when awaiting approval
     */
    private record Revision(JsonNode data, ObjectNode body, JsonNode firstReceivedItem, String bundleType,
                            boolean approvalPending, List<ProductListingOption> activeOptions, List<Paired> pairs,
                            List<ProductListingOption> optionLines) {

        /** D16 · D30: the mixed-composition rules apply only when Coupang reports AB. */
        boolean mixed() {
            return BUNDLE_AB.equals(bundleType);
        }

        ArrayNode items() {
            return (ArrayNode) body.get("items");
        }

        ObjectNode item(Paired pair) {
            return (ObjectNode) items().get(pair.index());
        }
    }

    /** An active listing option and the index of the Coupang option it is paired with (D13). */
    private record Paired(ProductListingOption option, int index) {
    }

    /**
     * D1 · D14: the product GET of a revision (comparison and send read it separately) + the pairing (D13 · D27 · D28 ·
     * D29). A failed read is a 400 with its own message.
     */
    private Revision readRevision(ProductListing cell, MarketplaceAccount acct) {
        JsonNode data;
        try {
            data = readProductData(cell.getPlatformProductId(), acct);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        ObjectNode body = data.isObject() ? ((ObjectNode) data).deepCopy() : objectMapper.createObjectNode();
        // D28: a Coupang option without a vendorItemId is not sent back.
        ArrayNode kept = objectMapper.createArrayNode();
        for (JsonNode item : data.path("items")) {
            if (StringUtils.hasText(asTextOrNull(item, "vendorItemId"))) {
                kept.add(item.deepCopy());
            }
        }
        body.set("items", kept);

        List<ProductListingOption> options = productListingOptionRepository.findByProductListingId(cell.getId());
        List<ProductListingOption> activeOptions = options.stream()
                .filter(o -> Boolean.TRUE.equals(o.getActive()))
                .toList();
        // D13: vendorItemId first, then sellerProductItemId; a Coupang option pairs with the first option only.
        List<Paired> pairs = new ArrayList<>();
        List<ProductListingOption> unpaired = new ArrayList<>();
        Set<Integer> taken = new HashSet<>();
        for (ProductListingOption option : activeOptions) {
            int index = matchItem(kept, taken, "vendorItemId", option.getPlatformOptionId());
            if (index < 0) {
                index = matchItem(kept, taken, "sellerProductItemId", option.getSellerProductItemId());
            }
            if (index < 0) {
                unpaired.add(option);
            } else {
                taken.add(index);
                pairs.add(new Paired(option, index));
            }
        }
        boolean approvalPending = kept.isEmpty();
        return new Revision(data, body, data.path("items").path(0), marketBundleType(data), approvalPending,
                activeOptions, pairs, approvalPending ? options : unpaired);
    }

    /** The first not-yet-paired Coupang option whose {@code key} text equals {@code value}; -1 when none. */
    private static int matchItem(ArrayNode items, Set<Integer> taken, String key, String value) {
        if (!StringUtils.hasText(value)) {
            return -1;
        }
        for (int i = 0; i < items.size(); i++) {
            if (!taken.contains(i) && value.equals(asTextOrNull(items.get(i), key))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The oclyx values of one revision, each built on first use and kept (one category lookup · one meta · one shipping
     * lookup per comparison or send, §3-2). A value that cannot be built throws the same
     * {@code IllegalArgumentException} every time it is asked for (D15).
     */
    private final class OclyxValues {
        private final ProductListing cell;
        private final GeneratedProductData gen;
        private final Revision revision;
        private final Memo<MasterChannelConfigService.ChannelCategory> category;
        private final Memo<CategoryContext> context;
        private final Memo<ResolvedShippingConfig> shipping;
        private final Memo<List<String>> tags;
        private final Memo<List<Map<String, Object>>> contents;
        private final Memo<Map<Long, MasterProductOption>> masterOptions;
        private final Memo<Map<Long, List<ListingMarketImage>>> marketImages;
        private final Memo<String> registrationName;

        OclyxValues(ProductListing cell, GeneratedProductData gen, MarketplaceAccount acct, Revision revision) {
            this.cell = cell;
            this.gen = gen;
            this.revision = revision;
            MasterProduct master = cell.getMasterProduct();
            this.category = new Memo<>(() -> masterChannelConfigService.resolveChannelCategory(cell));
            this.context = new Memo<>(() -> categoryContext(category.get(), cell, master, acct));
            this.shipping = new Memo<>(() -> requireShippingConfig(cell));
            this.tags = new Memo<>(() -> tagMergeService.resolveTags(cell));
            this.contents = new Memo<>(() -> requireDetailContents(gen));
            this.masterOptions = new Memo<>(() -> masterOptionsById(master));
            this.marketImages = new Memo<>(() -> marketImagesByOption(cell));
            this.registrationName = new Memo<>(() -> sellerProductName(cell, master, revision.activeOptions()));
        }

        String registrationName() {
            return registrationName.get();
        }

        String displayName() {
            if (!StringUtils.hasText(cell.getName())) {
                throw new IllegalArgumentException(DISPLAY_NAME_MISSING);
            }
            return limitName(cell.getName());
        }

        MasterChannelConfigService.ChannelCategory category() {
            return category.get();
        }

        CategoryContext context() {
            return context.get();
        }

        List<String> tags() {
            return tags.get();
        }

        List<Map<String, Object>> contents() {
            return contents.get();
        }

        int stock(ProductListingOption option) {
            return ListingStockPolicy.resolve(option, linked(option), ListingStockPolicy.saleStatusOf(cell));
        }

        List<Map<String, Object>> images(ProductListingOption option) {
            return itemImages(gen, marketImages.get().getOrDefault(option.getId(), List.of()));
        }

        List<Map<String, Object>> attributes(ProductListingOption option) {
            return itemAttributes(context.get(), linked(option), option, revision.mixed());
        }

        List<Map<String, Object>> notices(ProductListingOption option) {
            return itemNotices(context.get(), linked(option), option);
        }

        /** putShippingBlock's 16 fields + extraInfoMessage (null when blank). */
        Map<String, Object> shippingBlock() {
            ResolvedShippingConfig cfg = shipping.get();
            Map<String, Object> block = new LinkedHashMap<>();
            putShippingBlock(block, cfg);
            block.put("extraInfoMessage", StringUtils.hasText(cfg.extraInfoMessage()) ? cfg.extraInfoMessage() : null);
            return block;
        }

        boolean marketThumbnail() {
            return gen != null && gen.getThumbnailSource() == GeneratedContentSource.MARKET;
        }

        boolean marketDetail() {
            return gen != null && gen.getSource() == GeneratedContentSource.MARKET;
        }

        String detailText() {
            return gen != null && gen.getSource() == GeneratedContentSource.MANUAL_OVERRIDE ? "직접 고친 상세" : "자동 생성 상세";
        }

        private MasterProductOption linked(ProductListingOption option) {
            return linkedMaster(option, masterOptions.get());
        }
    }

    /** A value computed once; a failure is kept and thrown again on every later call. */
    private static final class Memo<T> {
        private final Supplier<T> supplier;
        private boolean done;
        private T value;
        private RuntimeException failure;

        Memo(Supplier<T> supplier) {
            this.supplier = supplier;
        }

        T get() {
            if (!done) {
                done = true;
                try {
                    value = supplier.get();
                } catch (RuntimeException e) {
                    failure = e;
                }
            }
            if (failure != null) {
                throw failure;
            }
            return value;
        }
    }

    /** One per-option comparison: same or not, and the two texts (R4). */
    private record Compared(boolean same, String coupang, String oclyx) {
    }

    /**
     * D3 · D7 · D15 · D19 · D27 ①: the lines of {@code keys} (D6 order) — an item whose oclyx value cannot be built is
     * listed unselectable without comparing; an equal item is not listed.
     */
    private List<ListingUpdatePreviewResponse.Line> compare(Revision revision, OclyxValues values,
                                                           Set<ListingUpdateItem> keys) {
        List<ListingUpdatePreviewResponse.Line> lines = new ArrayList<>();
        for (ListingUpdateItem key : ListingUpdateItem.values()) {
            if (!keys.contains(key) || (revision.approvalPending() && !PENDING_ITEMS.contains(key))) {
                continue;
            }
            try {
                ListingUpdatePreviewResponse.Line line = compareItem(key, revision, values);
                if (line != null) {
                    lines.add(line);
                }
            } catch (IllegalArgumentException e) {
                lines.add(new ListingUpdatePreviewResponse.Line(key, key.label(), false, e.getMessage(),
                        key.perOption() ? null : coupangText(key, revision), null, List.of()));
            }
        }
        return lines;
    }

    /** One item compared (§3-4); null when equal. Throws when the oclyx value cannot be built (§3-5). */
    private ListingUpdatePreviewResponse.Line compareItem(ListingUpdateItem key, Revision revision,
                                                         OclyxValues values) {
        JsonNode data = revision.data();
        return switch (key) {
            case REGISTRATION_NAME -> productLine(key, asTextOrNull(data, "sellerProductName"),
                    values.registrationName());
            case DISPLAY_NAME -> productLine(key, asTextOrNull(data, "displayProductName"), values.displayName());
            case CATEGORY -> productLine(key, asTextOrNull(data, "displayCategoryCode"),
                    values.category().category().getCode());
            case OPTION_NAME -> optionItemLine(key, revision, (option, item) -> {
                String coupang = asTextOrNull(item, "itemName");
                return new Compared(sameText(coupang, option.getOptionName()), show(coupang),
                        show(option.getOptionName()));
            });
            case PRICE -> optionItemLine(key, revision, (option, item) -> {
                BigDecimal coupangSale = asDecimalOrNull(item, "salePrice");
                BigDecimal coupangOriginal = asDecimalOrNull(item, "originalPrice");
                return new Compared(sameNumber(coupangSale, option.getSellingPrice())
                        && sameNumber(coupangOriginal, originalPrice(option)),
                        priceText(coupangSale, coupangOriginal),
                        priceText(option.getSellingPrice(), originalPrice(option)));
            });
            case STOCK -> optionItemLine(key, revision, (option, item) -> {
                BigDecimal coupang = asDecimalOrNull(item, "maximumBuyCount");
                BigDecimal oclyx = BigDecimal.valueOf(values.stock(option));
                return new Compared(sameNumber(coupang, oclyx), unitText(coupang, "개"), unitText(oclyx, "개"));
            });
            case IMAGES -> optionItemLine(key, revision, (option, item) -> new Compared(values.marketThumbnail(),
                    "사진 " + item.path("images").size() + "장", "사진 " + values.images(option).size() + "장"));
            case DETAIL -> {
                values.contents();
                yield productLine(key, values.marketDetail() || revision.pairs().isEmpty(),
                        COUPANG_DETAIL_TEXT, values.detailText());
            }
            case SEARCH_TAGS -> {
                List<String> oclyx = values.tags();
                boolean same = true;
                for (Paired pair : revision.pairs()) {
                    same &= new HashSet<>(itemTags(revision.item(pair))).equals(new HashSet<>(oclyx));
                }
                yield productLine(key, same, coupangText(key, revision), joined(oclyx));
            }
            case ATTRIBUTES -> {
                values.context();
                yield optionItemLine(key, revision, (option, item) -> {
                    List<String> coupang = coupangAttributes(item);
                    List<String> oclyx = attributeTexts(values.attributes(option));
                    return new Compared(new HashSet<>(coupang).equals(new HashSet<>(oclyx)),
                            joined(coupang), joined(oclyx));
                });
            }
            case NOTICES -> {
                values.context();
                yield optionItemLine(key, revision, (option, item) -> {
                    Map<String, String> coupang = coupangNotices(item);
                    Map<String, String> oclyx = noticeTexts(values.notices(option));
                    return new Compared(coupang.keySet().equals(oclyx.keySet()),
                            joined(coupang.values()), joined(oclyx.values()));
                });
            }
            case SHIPPING -> shippingLine(key, data, values.shippingBlock());
        };
    }

    private static ListingUpdatePreviewResponse.Line productLine(ListingUpdateItem key, String coupang, String oclyx) {
        return productLine(key, sameText(coupang, oclyx), show(coupang), show(oclyx));
    }

    private static ListingUpdatePreviewResponse.Line productLine(ListingUpdateItem key, boolean same,
                                                                 String coupangText, String oclyxText) {
        return same ? null
                : new ListingUpdatePreviewResponse.Line(key, key.label(), true, null, coupangText, oclyxText, List.of());
    }

    /** D19: one line for a per-option item, carrying every paired option whose values differ; null when none does. */
    private static ListingUpdatePreviewResponse.Line optionItemLine(
            ListingUpdateItem key, Revision revision, BiFunction<ProductListingOption, JsonNode, Compared> compare) {
        List<ListingUpdatePreviewResponse.OptionLine> differing = new ArrayList<>();
        for (Paired pair : revision.pairs()) {
            Compared compared = compare.apply(pair.option(), revision.item(pair));
            if (!compared.same()) {
                differing.add(new ListingUpdatePreviewResponse.OptionLine(pair.option().getId(),
                        pair.option().getOptionName(), compared.coupang(), compared.oclyx()));
            }
        }
        return differing.isEmpty() ? null
                : new ListingUpdatePreviewResponse.Line(key, key.label(), true, null, null, null, differing);
    }

    /** Shipping·return: 17 fields compared one by one; the texts carry the differing fields only (R4). */
    private static ListingUpdatePreviewResponse.Line shippingLine(ListingUpdateItem key, JsonNode data,
                                                                  Map<String, Object> oclyx) {
        List<String> coupangParts = new ArrayList<>();
        List<String> oclyxParts = new ArrayList<>();
        for (String[] field : SHIPPING_FIELDS) {
            String name = field[0];
            Object value = oclyx.get(name);
            boolean same;
            String coupangText;
            String oclyxText;
            if (SHIPPING_AMOUNTS.contains(name)) {
                BigDecimal coupang = asDecimalOrNull(data, name);
                BigDecimal ours = value == null ? null : new BigDecimal(value.toString());
                same = sameNumber(coupang, ours);
                coupangText = num(coupang);
                oclyxText = num(ours);
            } else {
                String coupang = asTextOrNull(data, name);
                String ours = value == null ? null : value.toString();
                same = sameText(coupang, ours);
                coupangText = show(coupang);
                oclyxText = show(ours);
            }
            if (!same) {
                coupangParts.add(field[1] + " " + coupangText);
                oclyxParts.add(field[1] + " " + oclyxText);
            }
        }
        return coupangParts.isEmpty() ? null : new ListingUpdatePreviewResponse.Line(key, key.label(), true, null,
                String.join(" · ", coupangParts), String.join(" · ", oclyxParts), List.of());
    }

    /** The Coupang value text of a product-level item (an unselectable line still shows it, §3-5). */
    private static String coupangText(ListingUpdateItem key, Revision revision) {
        JsonNode data = revision.data();
        return switch (key) {
            case REGISTRATION_NAME -> show(asTextOrNull(data, "sellerProductName"));
            case DISPLAY_NAME -> show(asTextOrNull(data, "displayProductName"));
            case CATEGORY -> show(asTextOrNull(data, "displayCategoryCode"));
            case DETAIL -> COUPANG_DETAIL_TEXT;
            case SEARCH_TAGS -> revision.pairs().isEmpty() ? NONE_TEXT
                    : joined(itemTags(revision.item(revision.pairs().get(0))));
            case SHIPPING -> {
                List<String> parts = new ArrayList<>();
                for (String[] field : SHIPPING_FIELDS) {
                    parts.add(field[1] + " " + (SHIPPING_AMOUNTS.contains(field[0])
                            ? num(asDecimalOrNull(data, field[0])) : show(asTextOrNull(data, field[0]))));
                }
                yield String.join(" · ", parts);
            }
            default -> null;
        };
    }

    /**
     * D1 · D6 · D18 · D20: the picked items get the oclyx value — product-level fields on the product, per-option fields
     * on every paired Coupang option. {@code written} collects the items whose attributes oclyx wrote (D17).
     */
    private void overwrite(Revision revision, OclyxValues values, Set<ListingUpdateItem> picked,
                           List<Integer> written) {
        ObjectNode body = revision.body();
        for (ListingUpdateItem key : ListingUpdateItem.values()) {
            if (!picked.contains(key)) {
                continue;
            }
            switch (key) {
                case REGISTRATION_NAME -> body.put("sellerProductName", values.registrationName());
                case DISPLAY_NAME -> body.put("displayProductName", values.displayName());
                case CATEGORY -> body.put("displayCategoryCode", values.category().category().getCode());
                case SHIPPING -> values.shippingBlock().forEach((name, value) -> {
                    if ("extraInfoMessage".equals(name) && value == null) {
                        body.remove(name);
                    } else {
                        body.set(name, objectMapper.valueToTree(value));
                    }
                });
                case DETAIL -> {
                    JsonNode contents = objectMapper.valueToTree(values.contents());
                    revision.pairs().forEach(p -> revision.item(p).set("contents", contents.deepCopy()));
                }
                case SEARCH_TAGS -> {
                    JsonNode tags = objectMapper.valueToTree(values.tags());
                    revision.pairs().forEach(p -> revision.item(p).set("searchTags", tags.deepCopy()));
                }
                case OPTION_NAME -> revision.pairs().forEach(p ->
                        revision.item(p).put("itemName", p.option().getOptionName()));
                case PRICE -> revision.pairs().forEach(p -> {
                    revision.item(p).set("originalPrice", objectMapper.valueToTree(originalPrice(p.option())));
                    revision.item(p).set("salePrice", objectMapper.valueToTree(p.option().getSellingPrice()));
                });
                case STOCK -> revision.pairs().forEach(p ->
                        revision.item(p).put("maximumBuyCount", values.stock(p.option())));
                case IMAGES -> revision.pairs().forEach(p ->
                        revision.item(p).set("images", objectMapper.valueToTree(values.images(p.option()))));
                case ATTRIBUTES -> {
                    values.context();
                    for (Paired p : revision.pairs()) {
                        putOrRemove(revision.item(p), "attributes", values.attributes(p.option()));
                        written.add(p.index());
                    }
                }
                case NOTICES -> {
                    values.context();
                    for (Paired p : revision.pairs()) {
                        putOrRemove(revision.item(p), "notices", values.notices(p.option()));
                    }
                }
            }
        }
    }

    /**
     * D24 · D25 · D27 · D29: one new Coupang option per option line to send, after the kept ones — every value oclyx
     * owns is oclyx's (whatever is picked), the values oclyx cannot edit follow the first received option (R7: the
     * register defaults when it has none). A mixed-composition product ends with one option at most (D24 · D30).
     */
    private void appendOptionLines(Revision revision, OclyxValues values, List<ProductListingOption> sendLines,
                                   List<Integer> written) {
        if (sendLines.isEmpty()) {
            return;
        }
        values.context();
        if (revision.mixed() && revision.items().size() + sendLines.size() >= 2) {
            throw new IllegalArgumentException(MIXED_BUNDLE_ONE_OPTION);
        }
        JsonNode first = revision.firstReceivedItem();
        for (ProductListingOption option : sendLines) {
            List<Map<String, Object>> attributes = values.attributes(option);
            List<Map<String, Object>> notices = values.notices(option);
            ObjectNode item = objectMapper.createObjectNode();
            item.put("itemName", option.getOptionName());
            item.set("originalPrice", objectMapper.valueToTree(originalPrice(option)));
            item.set("salePrice", objectMapper.valueToTree(option.getSellingPrice()));
            receivedOr(item, first, "unitCount", 1);
            item.put("maximumBuyCount", values.stock(option));
            receivedOr(item, first, "maximumBuyForPerson", 0);
            receivedOr(item, first, "maximumBuyForPersonPeriod", 1);
            receivedOr(item, first, "outboundShippingTimeDay", 1);
            receivedOr(item, first, "adultOnly", "EVERYONE");
            receivedOr(item, first, "taxType", "TAX");
            receivedOr(item, first, "parallelImported", "NOT_PARALLEL_IMPORTED");
            receivedOr(item, first, "overseasPurchased", "NOT_OVERSEAS_PURCHASED");
            receivedOr(item, first, "pccNeeded", false);
            receivedOr(item, first, "certifications", NOT_REQUIRED_CERTIFICATIONS);
            item.set("images", objectMapper.valueToTree(values.images(option)));
            item.set("searchTags", objectMapper.valueToTree(values.tags()));
            item.set("contents", objectMapper.valueToTree(values.contents()));
            putOrRemove(item, "attributes", attributes);
            putOrRemove(item, "notices", notices);
            revision.items().add(item);
            written.add(revision.items().size() - 1);
        }
    }

    /** D25 · R7: the first received option's value of {@code key}, or the register default when it has none. */
    private void receivedOr(ObjectNode item, JsonNode first, String key, Object fallback) {
        JsonNode received = first.path(key);
        item.set(key, received.isMissingNode() || received.isNull()
                ? objectMapper.valueToTree(fallback) : received.deepCopy());
    }

    /** An empty list removes the key (as the register payload leaves it out). */
    private void putOrRemove(ObjectNode item, String key, List<Map<String, Object>> value) {
        if (value.isEmpty()) {
            item.remove(key);
        } else {
            item.set(key, objectMapper.valueToTree(value));
        }
    }

    /** D17: attributes not picked → one PUT, the grand total state is kept. */
    private GrandTotalSend sendOnce(ObjectNode body, MarketplaceAccount acct) {
        putRevision(body, acct);
        return null;
    }

    /** FEATURE_2610_34 · D17: the grand total flow, on the items oclyx wrote the attributes of only. */
    private GrandTotalSend sendWithGrandTotalRetry(ProductListing cell, Revision revision, OclyxValues values,
                                                   List<Integer> written, MarketplaceAccount acct) {
        ObjectNode withGrandTotal = revision.body();
        GrandTotalSend state = cell.getGrandTotalSend();
        // FEATURE_2610_38: never leave an item without attributes (see registerAndReport).
        boolean omit = writtenCarriesGrandTotal(revision.items(), written)
                && writtenOmittable(revision.items(), written)
                && (state == GrandTotalSend.OMITTED
                        || (state == GrandTotalSend.SENT && values.category().category().isGrandTotalOmitted()));
        if (!omit) {
            putRevision(withGrandTotal, acct);
            return null;
        }

        String rejection;
        try {
            String raw = client.put(SELLER_PRODUCTS, writeJson(withoutWrittenGrandTotal(withGrandTotal, written)), acct);
            if (raw == null || !raw.contains(GRAND_TOTAL_REQUIRED)) {
                requireAccepted(raw);
                return GrandTotalSend.OMITTED;
            }
            rejection = raw;
        } catch (RestClientResponseException e) {
            if (!e.getResponseBodyAsString().contains(GRAND_TOTAL_REQUIRED)) {
                throw rejected(e);
            }
            rejection = e.getResponseBodyAsString();
        }
        log.warn("[COUPANG-ADAPTER] update listing={} rejected without 총 수량, retrying with it: {}",
                cell.getId(), rejection);
        String raw;
        try {
            raw = client.put(SELLER_PRODUCTS, writeJson(withGrandTotal), acct);
        } catch (RestClientResponseException e) {
            throw new IllegalArgumentException(RETRY_WITH_FAILED + coupangMessage(e.getResponseBodyAsString()));
        }
        if (raw != null && raw.contains(GRAND_TOTAL_REQUIRED)) {
            throw new IllegalArgumentException(RETRY_WITH_FAILED + coupangMessage(raw));
        }
        requireAccepted(raw);
        return GrandTotalSend.SENT_CONFIRMED;
    }

    /** One revision PUT; a refusal is a 400 with Coupang's message (D20 · R6), a 5xx is rethrown. */
    private void putRevision(ObjectNode body, MarketplaceAccount acct) {
        String raw;
        try {
            raw = client.put(SELLER_PRODUCTS, writeJson(body), acct);
        } catch (RestClientResponseException e) {
            throw rejected(e);
        }
        requireAccepted(raw);
    }

    /** D20 · R6: a 4xx is Coupang refusing the revision → 400 with its message; anything else stays as it is. */
    private RuntimeException rejected(RestClientResponseException e) {
        return e.getStatusCode().is4xxClientError()
                ? new IllegalArgumentException(UPDATE_REJECTED + coupangMessage(e.getResponseBodyAsString()), e)
                : e;
    }

    /** D20 · R6: a 2xx whose {@code code} is neither SUCCESS nor 200 is a refusal; no body / not JSON passes. */
    private void requireAccepted(String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        JsonNode body;
        try {
            body = objectMapper.readTree(raw);
        } catch (JsonProcessingException e) {
            return;
        }
        String code = body == null ? "" : body.path("code").asText("");
        if (!code.isBlank() && !"SUCCESS".equalsIgnoreCase(code) && !"200".equals(code)) {
            throw new IllegalArgumentException(UPDATE_REJECTED + coupangMessage(raw));
        }
    }

    /** D17: whether an item oclyx wrote the attributes of sends a grand total attribute. */
    private static boolean writtenCarriesGrandTotal(ArrayNode items, List<Integer> written) {
        for (int index : written) {
            for (JsonNode attribute : items.get(index).path("attributes")) {
                if (GRAND_TOTAL_QUANTITY.equals(asTextOrNull(attribute, "attributeTypeName"))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** FEATURE_2610_38 · D17: false when an item oclyx wrote carries the grand total as its only attribute. */
    private static boolean writtenOmittable(ArrayNode items, List<Integer> written) {
        for (int index : written) {
            JsonNode attributes = items.get(index).path("attributes");
            if (!attributes.isArray() || attributes.isEmpty()) {
                continue;
            }
            boolean onlyGrandTotal = true;
            for (JsonNode attribute : attributes) {
                onlyGrandTotal &= GRAND_TOTAL_QUANTITY.equals(asTextOrNull(attribute, "attributeTypeName"));
            }
            if (onlyGrandTotal) {
                return false;
            }
        }
        return true;
    }

    /**
     * D17: a copy of the body without the grand total on the items oclyx wrote the attributes of — an item left with no
     * attribute loses the key; every other item is as received. The given body is not changed.
     */
    private static ObjectNode withoutWrittenGrandTotal(ObjectNode body, List<Integer> written) {
        ObjectNode copy = body.deepCopy();
        ArrayNode items = (ArrayNode) copy.get("items");
        for (int index : written) {
            ObjectNode item = (ObjectNode) items.get(index);
            JsonNode attributes = item.path("attributes");
            if (!attributes.isArray()) {
                continue;
            }
            ArrayNode kept = item.arrayNode();
            for (JsonNode attribute : attributes) {
                if (!GRAND_TOTAL_QUANTITY.equals(asTextOrNull(attribute, "attributeTypeName"))) {
                    kept.add(attribute);
                }
            }
            if (kept.isEmpty()) {
                item.remove("attributes");
            } else {
                item.set("attributes", kept);
            }
        }
        return copy;
    }

    /** A Coupang option's search tags, blanks dropped. */
    private static List<String> itemTags(JsonNode item) {
        List<String> tags = new ArrayList<>();
        for (JsonNode tag : item.path("searchTags")) {
            String value = tag.asText(null);
            if (StringUtils.hasText(value)) {
                tags.add(value);
            }
        }
        return tags;
    }

    /** A Coupang option's attributes as {@code name=value}, blank values dropped. */
    private static List<String> coupangAttributes(JsonNode item) {
        List<String> attributes = new ArrayList<>();
        for (JsonNode attribute : item.path("attributes")) {
            String value = asTextOrNull(attribute, "attributeValueName");
            if (StringUtils.hasText(value)) {
                attributes.add(asTextOrNull(attribute, "attributeTypeName") + "=" + value);
            }
        }
        return attributes;
    }

    /** The attributes oclyx sends as {@code name=value}. */
    private static List<String> attributeTexts(List<Map<String, Object>> attributes) {
        return attributes.stream()
                .map(a -> a.get("attributeTypeName") + "=" + a.get("attributeValueName"))
                .toList();
    }

    /** A Coupang option's notices: (group, item, content) key → {@code item=content}, blank contents dropped. */
    private static Map<String, String> coupangNotices(JsonNode item) {
        Map<String, String> notices = new LinkedHashMap<>();
        for (JsonNode notice : item.path("notices")) {
            String content = asTextOrNull(notice, "content");
            if (StringUtils.hasText(content)) {
                notices.put(noticeKey(asTextOrNull(notice, "noticeCategoryName"),
                        asTextOrNull(notice, "noticeCategoryDetailName"), content),
                        asTextOrNull(notice, "noticeCategoryDetailName") + "=" + content);
            }
        }
        return notices;
    }

    /** The notices oclyx sends, keyed the same way as {@link #coupangNotices}. */
    private static Map<String, String> noticeTexts(List<Map<String, Object>> notices) {
        Map<String, String> texts = new LinkedHashMap<>();
        for (Map<String, Object> notice : notices) {
            String detail = String.valueOf(notice.get("noticeCategoryDetailName"));
            String content = String.valueOf(notice.get("content"));
            texts.put(noticeKey(String.valueOf(notice.get("noticeCategoryName")), detail, content),
                    detail + "=" + content);
        }
        return texts;
    }

    private static String noticeKey(String group, String detail, String content) {
        return group + "\u0000" + detail + "\u0000" + content;
    }

    /** D19 · R4: a blank text, an absent field and an empty value are the same. */
    private static boolean sameText(String a, String b) {
        return (StringUtils.hasText(a) ? a : "").equals(StringUtils.hasText(b) ? b : "");
    }

    private static boolean sameNumber(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? a == b : a.compareTo(b) == 0;
    }

    private static String show(String value) {
        return StringUtils.hasText(value) ? value : NONE_TEXT;
    }

    private static String num(BigDecimal value) {
        return value == null ? NONE_TEXT : value.stripTrailingZeros().toPlainString();
    }

    private static String unitText(BigDecimal value, String unit) {
        return value == null ? NONE_TEXT : num(value) + unit;
    }

    private static String priceText(BigDecimal sale, BigDecimal original) {
        return unitText(sale, "원") + " · 정가 " + unitText(original, "원");
    }

    private static String joined(java.util.Collection<String> values) {
        return values.isEmpty() ? NONE_TEXT : String.join(", ", values);
    }

    @Override
    public void delete(ProductListing cell, MarketplaceAccount acct) {
        // Approved options cannot be physically deleted → stop selling.
        // TODO: confirm the exact stop-selling endpoint against a live account (docs unclear); using the
        //  documented sales/stop PUT for now.
        client.put(SELLER_PRODUCTS + "/" + cell.getPlatformProductId() + "/sales/stop", "{}", acct);
    }

    @Override
    public void updateOptionPrice(ProductListingOption option, BigDecimal price, MarketplaceAccount acct) {
        // The price sits in the path, so a decimal point there is a 400 from Coupang. The service already
        // normalised the value to whole won (2609_19/D13) — this only drops the scale, and UNNECESSARY makes
        // a would-be rounding here fail loudly instead of silently sending a different price than we store.
        String path = properties.getVendorItemPricePath()
                .replace("{vendorItemId}", option.getPlatformOptionId())
                .replace("{price}", price.setScale(0, RoundingMode.UNNECESSARY).toPlainString());
        String raw = client.put(path, "{}", acct);
        // A 2xx can still carry a failure code in the body (same defence as the register response). Surface
        // Coupang's own message — the service reports it per option without failing the whole request.
        JsonNode body = readJson(raw);
        String code = body.path("code").asText("");
        if (!code.isBlank() && !"SUCCESS".equalsIgnoreCase(code) && !"200".equals(code)) {
            throw new IllegalStateException("쿠팡 가격변경 실패: " + body.path("message").asText(raw));
        }
    }

    /** FEATURE_2611_19 / D16: Coupang takes a stock push per option. */
    @Override
    public boolean pushesStock() {
        return true;
    }

    /** FEATURE_2611_19 / D16: an option with a Coupang option id (vendorItemId). */
    @Override
    public List<ProductListingOption> stockPushTargets(ProductListing cell, List<ProductListingOption> changed) {
        return changed.stream().filter(o -> StringUtils.hasText(o.getPlatformOptionId())).toList();
    }

    /**
     * FEATURE_2611_19 / D16 · D21: one UPDATE_PRODUCT_QUANTITY_BY_ITEM call per option; a refusal is that option's
     * only (judged like {@link #updateOptionPrice}).
     */
    @Override
    public Map<Long, String> updateOptionStocks(ProductListing cell, List<StockPush> pushes, MarketplaceAccount acct) {
        Map<Long, String> refused = new LinkedHashMap<>();
        for (StockPush push : pushes) {
            String path = properties.getVendorItemQuantityPath()
                    .replace("{vendorItemId}", push.option().getPlatformOptionId())
                    .replace("{quantity}", String.valueOf(push.stock()));
            try {
                String raw = client.put(path, "{}", acct);
                JsonNode body = readJson(raw);
                String code = body.path("code").asText("");
                if (!code.isBlank() && !"SUCCESS".equalsIgnoreCase(code) && !"200".equals(code)) {
                    refused.put(push.option().getId(), "쿠팡 재고변경 실패: " + body.path("message").asText(raw));
                }
            } catch (RuntimeException e) {
                refused.put(push.option().getId(), e.getMessage());
            }
        }
        return refused;
    }

    @Override
    public void validateRegistrable(ProductListing cell, GeneratedProductData gen, MarketplaceAccount acct) {
        // gen is unused here (kept for the ListingChannel contract symmetry — see interface Javadoc).
        MasterProduct master = cell.getMasterProduct();
        // FEATURE_2610_37 / D16 · FEATURE_2610_38 / D24: a mixed-composition (AB) master is checked on the attributes
        // the payload carries for it — search options only (purchase options are refused on AB, 2026-10-29).
        // 47/59: register targets a single (master × channel) cell → one category → one getMeta call (reusing
        // the Coupang concrete metaAdapter, 61). Empty schema (NAVER) leaves both loops with nothing to check.
        // 2609_45/D10: ONE resolver call gives both the code and whether it is the channel's own category —
        // never recompute `own` here (the D10-1 comparison and the D11 fallback live in the resolver).
        MasterChannelConfigService.ChannelCategory category =
                masterChannelConfigService.resolveChannelCategory(cell);
        CategoryMetaSchema schema = metaAdapter.getMeta(acct, category.category().getCode());
        boolean usesOwnCategory = category.own();
        // FEATURE_2611_27 / R10: a cell sending its own market values drops the master and master option values.
        boolean marketValuesOnly = cell.isUsesMarketAttributes();

        // 2609_45/D12-1: when the channel uses its OWN category the master values belong to a DIFFERENT
        // category — they must not seed the merge (see the note on the payload builder). The import stored
        // everything this channel needs on the cell options.
        Map<String, String> masterAttributes =
                master != null && !usesOwnCategory && !marketValuesOnly ? master.getCategoryAttributes() : null;
        Map<String, String> masterNotices =
                master != null && !usesOwnCategory && !marketValuesOnly ? master.getCategoryNotices() : null;
        // 2609_22/D1: master options keyed by id — the single master↔channel matching axis (never the name).
        Map<Long, MasterProductOption> byMasterOptionId = master == null ? Map.of()
                : masterProductOptionRepository.findByMasterProductId(master.getId()).stream()
                        .collect(Collectors.toMap(MasterProductOption::getId, o -> o, (a, b) -> a));
        // 96 ⑨: the required 고시 of the picked 품목군 (same group rule as the payload, ⑩). A legacy master with
        // no stored group is left alone — we cannot tell which group's required set applies, and demanding
        // every group's would make those masters un-registrable.
        // 🔴 2609_45/D12: the group is now 셀 ?? 마스터. Testing the MASTER's group (as this used to) skipped
        //    the required-notice check entirely for a cell that carries its own group and no master group —
        //    exactly the cells this feature creates.
        String selectedNoticeGroup = selectedNoticeGroup(cell, master);
        List<CategoryNotice> requiredNotices = selectedNoticeGroup != null
                ? noticesOfSelectedGroup(schema, selectedNoticeGroup).stream()
                        .filter(CategoryNotice::required).toList()
                : List.of();

        // FEATURE_2610_38 / D24: same master-based decision as the register payload (buildPayload).
        boolean bundle = !schema.attributes().isEmpty()
                && masterProductService.isBundle(master == null ? null : master.getId());
        Set<String> searchOptionNames = searchOptionNames(schema);

        for (ProductListingOption option : productListingOptionRepository.findByProductListingId(cell.getId())) {
            if (!Boolean.TRUE.equals(option.getActive())) {
                continue;   // only active options are pushed → only they need required values
            }
            MasterProductOption mo = marketValuesOnly ? null : linkedMaster(option, byMasterOptionId);
            // 47/59: every required category attribute must have a non-blank value on each ACTIVE option
            // (master shared default ++ per-option override). Categories whose schema defines no attribute have
            // nothing to send → skipped here rather than at the top of the method, so the notice check below
            // still runs for a notices-only category (96 ⑨).
            if (!schema.attributes().isEmpty()) {
                Map<String, String> values = mergedAttributes(masterAttributes, mo, option);
                if (bundle) {
                    values = searchOptionsOnly(values, searchOptionNames);
                    if (values.isEmpty()) {
                        throw new IllegalArgumentException(abSearchAttributeRequired(option.getOptionName(), schema));
                    }
                }
                // 93: Coupang requires at least one attribute per item. This only fires when values COULD have
                // been filled (a schema with attributes).
                if (values.isEmpty()) {
                    throw new IllegalArgumentException(
                            "카테고리 속성 미입력: " + option.getOptionName() + " — 속성을 1개 이상 입력하세요");
                }
                // ⑤: 같은 groupNumber 를 가진 MANDATORY 속성은 **그룹 중 하나만** 채우면 충족이다.
                // 실측(72882) `최소 중량`·`최소 용량` 이 둘 다 MANDATORY + groupNumber "1" 인데, 고체/액체
                // 상품은 둘 중 하나만 기재한다(프론트 60 도 중량/용량을 택1 페어로 렌더한다). 개별로 검사하면
                // 어느 상품이든 반드시 하나가 비어 **등록이 영구 차단**된다(2026-08-30 실측 차단).
                Set<String> satisfiedGroups = new HashSet<>();
                Map<String, List<String>> requiredGroups = new LinkedHashMap<>();
                for (CategoryAttribute attribute : schema.attributes()) {
                    // FEATURE_2610_38 / D24: an AB item sends no purchase option → a required one is not asked for.
                    if (!attribute.required() || (bundle && attribute.purchaseOption())) {
                        continue;
                    }
                    String value = values.get(attribute.name());
                    boolean filled = value != null && !value.isBlank();
                    if (attribute.grouped()) {
                        requiredGroups.computeIfAbsent(attribute.groupNumber(), k -> new ArrayList<>())
                                .add(attribute.name());
                        if (filled) {
                            satisfiedGroups.add(attribute.groupNumber());
                        }
                    } else if (!filled) {
                        throw new IllegalArgumentException(
                                "필수 카테고리 속성 누락: " + option.getOptionName() + " / " + attribute.name());
                    }
                }
                for (Map.Entry<String, List<String>> group : requiredGroups.entrySet()) {
                    if (!satisfiedGroups.contains(group.getKey())) {
                        throw new IllegalArgumentException("필수 카테고리 속성 누락: " + option.getOptionName()
                                + " / " + String.join(" 또는 ", group.getValue()) + " 중 하나");
                    }
                }
            }
            // 96 ⑨: a required 고시 owned by the option level (용량/중량/수량 …) sat behind the option editor's
            // "상세입력" toggle and was checked by neither gate — the master gate excludes option-owned notices
            // and the option gate only looked at attributes. Coupang answered with an opaque
            // "'1 번 옵션 의 고시정보' 다시 확인해 주세요". Checked for SINGLE and AB alike.
            if (!requiredNotices.isEmpty()) {
                requireNotices(requiredNotices, mergedNotices(masterNotices, mo, option), option.getOptionName());
            }
        }
    }

    /**
     * 96 ⑨: every required notice of the picked notice group must carry a value. A register goes through
     * validateRegistrable and then buildPayload; buildPayload, the revision overwrite and the revision option lines
     * all reach it through {@code itemNotices} — the only notice gate on the [수정 요청] path (108/D4 skips
     * validateRegistrable), where a stale-key notice used to be dropped by toNotices and reach Coupang as an opaque
     * "'1 번 옵션 의 고시정보' 다시 확인해 주세요" (2026-10-19, master 1705).
     */
    private static void requireNotices(List<CategoryNotice> requiredNotices, Map<String, String> notices,
                                       String optionName) {
        for (CategoryNotice notice : requiredNotices) {
            String value = notices.get(notice.key());
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("필수 고시 누락: " + optionName + " / " + notice.key());
            }
        }
    }

    // --- payload (§4-4, summary — not over-detailed) ---

    /**
     * The register payload (FEATURE_2608_06 / 3c · 73 · 93 · 96 · 108). A revision does not build it — it overwrites the
     * product read from Coupang (FEATURE_2611_25 / D1), calling the same value rules below (C11).
     */
    private Map<String, Object> buildPayload(ProductListing cell, GeneratedProductData gen,
                                             MarketplaceAccount acct) {
        Map<String, Object> payload = new LinkedHashMap<>();
        // Category = this channel's OWN marketplace category when it has one, else the master's own platform
        // category (FEATURE_2610_12 / D41), else the master's standard category × platform from CategoryMapping
        // (44, 2609_45/D9). ONE resolver call gives both the code and whether it is the channel's own — never
        // recompute `own` from the column (D10-1/D11 live in the resolver). The resolver THROWS 400 on a missing
        // mapping (never returns null), so by this point the code is always non-null and reused below for the
        // notice groups.
        MasterChannelConfigService.ChannelCategory category =
                masterChannelConfigService.resolveChannelCategory(cell);
        String categoryCode = category.category().getCode();
        payload.put("displayCategoryCode", categoryCode);
        var cred = CoupangCredentials.of(acct);
        payload.put("vendorId", cred.getVendorId());
        payload.put("vendorUserId", requireVendorUserId(cred));

        // 73: sale period is not user-input → default now .. far future (Coupang format yyyy-MM-dd'T'HH:mm:ss).
        payload.put("saleStartedAt", LocalDateTime.now().format(SALE_DATE_FORMAT));
        payload.put("saleEndedAt", SALE_ENDED_AT);

        // 73/75: delivery / return-center / outbound-place block, field-wise resolved (channel ?? master ??
        // account default, 75). Missing config or any required value → 400 before the HTTP push.
        ResolvedShippingConfig shipping = requireShippingConfig(cell);
        putShippingBlock(payload, shipping);
        // 75: extra info message (주문제작/설치배송) — optional, attach only when non-blank.
        if (shipping.extraInfoMessage() != null && !shipping.extraInfoMessage().isBlank()) {
            payload.put("extraInfoMessage", shipping.extraInfoMessage());
        }

        // 73: non-exposed draft — save only, no approval request.
        payload.put("requested", DEFAULT_REQUESTED);

        // Category required-attributes + product-info disclosure (47/59) are per-vendorItem in Coupang's model.
        // Master carries the shared default values; each option overrides only the keys it provides (59, and
        // since 2609_22/D5 the cell option may override on top). Fetch the master options in ONE query (N+1
        // guard); matching axis = ProductListingOption.masterProductOption (2609_22/D1, never the name).
        // master==null (backfill transition) → master values only / empty.
        MasterProduct master = cell.getMasterProduct();
        Map<Long, MasterProductOption> byMasterOptionId = masterOptionsById(master);

        // Listing options, queried ONCE and reused for the active-name set (registration name) and items[] below.
        List<ProductListingOption> listingOptions =
                productListingOptionRepository.findByProductListingId(cell.getId());
        // 2609_22/D7: the generator resolves the single-option case through each option's master FK (falling
        // back to the cell's own BOM for a channel-only option) → it takes the rows, not their names. FEATURE_2610_36 /
        // D3 also counts them (one option only on a mixed composition).
        List<ProductListingOption> activeOptions = listingOptions.stream()
                .filter(o -> Boolean.TRUE.equals(o.getActive()))
                .toList();
        payload.put("sellerProductName", sellerProductName(cell, master, activeOptions));
        // 108/D2: 노출상품명 (the name shown on the Coupang sales page) — optional, ≤100 chars, same cap as
        // sellerProductName. Reverses 35's "internal only": when omitted Coupang falls back to the
        // registration name, which is exactly the observed symptom. Blank → omit the key (never send "").
        String displayName = cell.getName();
        if (displayName != null && !displayName.isBlank()) {
            payload.put("displayProductName", limitName(displayName));
        }

        // The category meta for this code, fetched ONCE and reused for both the notice groups (61/96 ⑩) and the
        // attribute units (96 ④). ⚠️ Do not call getMeta again inside this method — register already pays two
        // calls in total (validateRegistrable + here, accepted per §60); adding a third is pure waste.
        CategoryContext context = categoryContext(category, cell, master, acct);

        // 63 · FEATURE_2610_36 / D1 · D2: bundleInfo.bundleType = product-level SINGLE (single composition) / AB (mixed
        // composition), decided once by the master's component count (loop-invariant local boolean, no N+1).
        // FEATURE_2610_37 / D15: AB carries the attributes like SINGLE.
        boolean bundle = masterProductService.isBundle(master == null ? null : master.getId());
        payload.put("bundleInfo", Map.of("bundleType", bundle ? BUNDLE_AB : BUNDLE_SINGLE));
        // FEATURE_2610_36 / D3: Coupang takes one option only on a mixed-composition product — stop before the push.
        if (bundle && activeOptions.size() >= 2) {
            throw new IllegalArgumentException(MIXED_BUNDLE_ONE_OPTION);
        }

        // items[] (max 200): one per ACTIVE listing option (42 — per-channel subset; inactive options are
        // excluded from the payload but keep their row). attributes/notices are assembled per item = merge(master,
        // option) → Coupang shape (empty maps skipped, harmless).
        // 73: images / searchTags / contents live at the ITEM level (Coupang: searchTags is item-only, images/
        // contents are used per item). Every active option shares the same merged tag set (33) and detail HTML —
        // computed once and reused across items; the photos are per option (FEATURE_2611_11 / D21, itemImages).
        // FEATURE_2611_11 / D8 · D21 · D22 · D38: each option's own market photos (one query, outside the loop).
        Map<Long, List<ListingMarketImage>> marketImagesByOption = marketImagesByOption(cell);
        List<String> searchTags = tagMergeService.resolveTags(cell);
        List<Map<String, Object>> itemContents = requireDetailContents(gen);

        List<Map<String, Object>> items = new ArrayList<>();
        for (ProductListingOption option : listingOptions) {
            if (!Boolean.TRUE.equals(option.getActive())) {
                continue;   // deactivated on this channel → not pushed
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("itemName", option.getOptionName());
            item.put("originalPrice", originalPrice(option));
            item.put("salePrice", option.getSellingPrice());
            item.put("unitCount", 1);   // 63: unit quantity (SINGLE = 1; AB unitCount is a live-account follow-up)
            // 102: stock = this channel's override ?? the master option's ?? 9999 (0 while the master is stopped — FEATURE_2612_17).
            item.put("maximumBuyCount",
                    ListingStockPolicy.resolve(option, linkedMaster(option, byMasterOptionId),
                            ListingStockPolicy.saleStatusOf(cell)));
            // 73: fixed item defaults (standard tax/adult/import flags).
            item.put("maximumBuyForPerson", 0);
            item.put("maximumBuyForPersonPeriod", 1);
            item.put("outboundShippingTimeDay", 1);
            item.put("adultOnly", "EVERYONE");
            item.put("taxType", "TAX");
            item.put("parallelImported", "NOT_PARALLEL_IMPORTED");
            item.put("overseasPurchased", "NOT_OVERSEAS_PURCHASED");
            item.put("pccNeeded", false);
            item.put("certifications", NOT_REQUIRED_CERTIFICATIONS);
            item.put("images", itemImages(gen, marketImagesByOption.getOrDefault(option.getId(), List.of())));
            item.put("searchTags", searchTags);
            item.put("contents", itemContents);

            MasterProductOption mo = linkedMaster(option, byMasterOptionId);
            List<Map<String, Object>> attributes = itemAttributes(context, mo, option, bundle);
            if (!attributes.isEmpty()) {
                item.put("attributes", attributes);
            }
            List<Map<String, Object>> notices = itemNotices(context, mo, option);
            if (!notices.isEmpty()) {
                item.put("notices", notices);
            }
            items.add(item);
        }
        payload.put("items", items);

        return payload;
    }

    /** 73: the WING login id — Coupang-required, distinct from vendorId (vendor code). A push must not proceed unset. */
    private static String requireVendorUserId(CoupangAccountCredential cred) {
        if (cred.getVendorUserId() == null || cred.getVendorUserId().isBlank()) {
            throw new IllegalArgumentException("vendorUserId 미설정 — 계정 설정을 먼저 완료하세요");
        }
        return cred.getVendorUserId();
    }

    /** Master options keyed by id — the single master↔channel matching axis (2609_22/D1, never the name). */
    private Map<Long, MasterProductOption> masterOptionsById(MasterProduct master) {
        List<MasterProductOption> masterOptions = master == null ? List.of()
                : masterProductOptionRepository.findByMasterProductId(master.getId());
        return masterOptions.stream()
                .collect(Collectors.toMap(MasterProductOption::getId, Function.identity(), (a, b) -> a));
    }

    /** FEATURE_2611_11 / D8 · D21 · D22 · D38: each option's own market photos (one query). */
    private Map<Long, List<ListingMarketImage>> marketImagesByOption(ProductListing cell) {
        return marketImageRepository
                .findByProductListingIdOrderBySortOrderAsc(cell.getId()).stream()
                .filter(i -> i.getProductListingOptionId() != null)
                .collect(Collectors.groupingBy(ListingMarketImage::getProductListingOptionId,
                        LinkedHashMap::new, Collectors.toList()));
    }

    /**
     * The sellerProductName: the listing's own 「등록상품명」 when it stores one (FEATURE_2611_11 / D4 · D15), else
     * auto-generated per channel from this cell's active options (67 · 32 rule). master null fallback = cell.getName()
     * (backfill transition window). 69: the "옵션확인" suffix is resolved per cell (channel ?? master ?? seller ??
     * system) — single cell = one account query allowed. 93: capped at 100 chars.
     */
    private String sellerProductName(ProductListing cell, MasterProduct master,
                                     List<ProductListingOption> activeOptions) {
        return limitName(StringUtils.hasText(cell.getRegistrationName())
                ? cell.getRegistrationName()
                : master != null
                        ? registrationNameGenerator.generate(master, activeOptions,
                                optionCheckSuffixResolver.resolve(cell))
                        : cell.getName());
    }

    /**
     * 93: contents is required — an empty one comes back as an opaque Coupang error, so fail here where the cause
     * (auto-generation not run) is explicit. Shared by the register payload and the revision overwrite
     * (FEATURE_2611_25 / D15), which do not go through the register-only validation.
     */
    private static List<Map<String, Object>> requireDetailContents(GeneratedProductData gen) {
        String detailHtml = gen != null ? gen.getDetailHtml() : null;
        if (detailHtml == null || detailHtml.isBlank()) {
            throw new IllegalArgumentException(DETAIL_HTML_MISSING);
        }
        return detailContents(detailHtml);
    }

    /** 73: originalPrice = display strike-through (reverse-calc, 73); null → fall back to salePrice. */
    private static BigDecimal originalPrice(ProductListingOption option) {
        return option.getOriginalPrice() != null ? option.getOriginalPrice() : option.getSellingPrice();
    }

    /**
     * Everything the per-option attributes and notices need from the category, read once per push: the category,
     * its meta (one getMeta call), the master values that seed the merge, the notice groups and the units.
     */
    private record CategoryContext(MasterChannelConfigService.ChannelCategory category, CategoryMetaSchema schema,
                                   Map<String, String> masterAttributes, Map<String, String> masterNotices,
                                   Map<String, String> groupByDetail, List<CategoryNotice> requiredNotices,
                                   Map<String, String> unitByAttr, Map<String, List<String>> usableByAttr,
                                   Set<String> searchOptionNames, boolean marketValuesOnly) {
    }

    private CategoryContext categoryContext(MasterChannelConfigService.ChannelCategory category, ProductListing cell,
                                            MasterProduct master, MarketplaceAccount acct) {
        boolean usesOwnCategory = category.own();
        // FEATURE_2611_27 / R10: the cell sends its own market values — only the cell option values seed the merge.
        boolean marketValuesOnly = cell.isUsesMarketAttributes();
        /*
         * 2609_45/D12-1: when the channel uses its OWN category the master's values are ANOTHER category's
         * values — drop them from the merge base. toAttributes does not filter by schema, so a master-only
         * attribute (e.g. "즉석밥 크기" from the master's rice category) would otherwise be sent on a product
         * that sits in a different category; Coupang either rejects it or, worse, registers the wrong
         * attribute. Everything this channel needs was stored on its cell options at import time.
         * Same category → the usual three-tier merge (master ++ master option ++ cell option, 2609_22/D5).
         */
        Map<String, String> masterAttributes =
                master != null && !usesOwnCategory && !marketValuesOnly ? master.getCategoryAttributes() : null;
        Map<String, String> masterNotices =
                master != null && !usesOwnCategory && !marketValuesOnly ? master.getCategoryNotices() : null;
        CategoryMetaSchema schema = metaAdapter.getMeta(acct, category.category().getCode());
        // Notice detail(noticeCategoryDetailName) → group(noticeCategoryName) for this category (61), narrowed
        // to the group the user actually picked (96 ⑩ — 품목군 share notice keys, so a first-wins map tagged the
        // shared ones with whichever group happened to come first).
        String selectedNoticeGroup = selectedNoticeGroup(cell, master);
        List<CategoryNotice> selectedGroupNotices = noticesOfSelectedGroup(schema, selectedNoticeGroup);
        Map<String, String> groupByDetail = selectedGroupNotices.stream()
                .filter(n -> n.groupName() != null)
                .collect(Collectors.toMap(CategoryNotice::key, CategoryNotice::groupName, (a, b) -> a));
        // Same rule as validateRegistrable (96 ⑨): legacy cells with no stored group are not checked.
        List<CategoryNotice> requiredNotices = selectedNoticeGroup != null
                ? selectedGroupNotices.stream().filter(CategoryNotice::required).toList()
                : List.of();
        // 96 ④: attribute name → 기본 단위. Coupang has no unit field — the value itself must carry it
        // ("200ml"). Built once, outside the items loop.
        // 2026-10-07: the unit actually accepted (sendUnit) — basicUnit unless the category does not list it.
        Map<String, String> unitByAttr = schema.attributes().stream()
                .filter(a -> a.sendUnit() != null)
                .collect(Collectors.toMap(CategoryAttribute::name, CategoryAttribute::sendUnit, (a, b) -> a));
        // Attribute name → units Coupang accepts. A value that already carries a unit is matched against this
        // list ignoring case (2026-10-09: 개당 용량 "2.1l" rejected — the category lists only "L"/"ml").
        Map<String, List<String>> usableByAttr = schema.attributes().stream()
                .filter(a -> a.usableUnits() != null && !a.usableUnits().isEmpty())
                .collect(Collectors.toMap(CategoryAttribute::name, CategoryAttribute::usableUnits, (a, b) -> a));
        return new CategoryContext(category, schema, masterAttributes, masterNotices, groupByDetail, requiredNotices,
                unitByAttr, usableByAttr, searchOptionNames(schema), marketValuesOnly);
    }

    /**
     * One option's {@code attributes[]} — empty when there is none to send. 47/59 · FEATURE_2610_37 / D15: per-item
     * merged category attributes for SINGLE and AB alike — Coupang refused an AB payload without them ("아이템의 속성값을
     * 입력하지 않았습니다", 2026-10-28).
     */
    private static List<Map<String, Object>> itemAttributes(CategoryContext context, MasterProductOption mo,
                                                            ProductListingOption option, boolean bundle) {
        Map<String, String> attrs = withConsistentGrandTotal(
                mergedAttributes(context.masterAttributes(), context.marketValuesOnly() ? null : mo, option));
        // FEATURE_2610_38 / D24: …and refused one carrying purchase options ("혼합 구성 상품 등록할 때, 속성
        // (attributeTypeName) 입력할 수 없습니다", 2026-10-29). An approved AB product (16314893607) holds no
        // purchase-option value → an AB item sends search options only, each marked exposed=NONE. Also the
        // only gate on the update path (validateRegistrable is register-only).
        if (bundle) {
            attrs = searchOptionsOnly(attrs, context.searchOptionNames());
            if (attrs.isEmpty()) {
                throw new IllegalArgumentException(abSearchAttributeRequired(option.getOptionName(), context.schema()));
            }
        }
        // A stored 총 수량 is always put in the built payload: the meta can mark it OPTIONAL while Coupang
        // still rejects an update without it ("필수 옵션이(총 수량) 입력되지 않았습니다", 2026-10-16) — same as
        // 수량 (2026-10-09). Whether it is sent is decided by registerAndReport / updateAndReport
        // (FEATURE_2610_34), never by the meta.
        return attrs.isEmpty() ? List.of()
                : toAttributes(attrs, context.unitByAttr(), context.usableByAttr(), bundle);
    }

    /**
     * One option's {@code notices[]} — empty when there is none to send. 96 ⑨: the required notices are checked first.
     */
    private static List<Map<String, Object>> itemNotices(CategoryContext context, MasterProductOption mo,
                                                         ProductListingOption option) {
        Map<String, String> notices = mergedNotices(context.masterNotices(), context.marketValuesOnly() ? null : mo, option);
        if (!context.requiredNotices().isEmpty()) {
            requireNotices(context.requiredNotices(), notices, option.getOptionName());
        }
        return notices.isEmpty() ? List.of() : toNotices(notices, context.groupByDetail());
    }

    /**
     * The master option a cell option is linked to, or null for a channel-only option (2609_22/D2).
     * ⚠️ Reads the FK's id only — safe on a LAZY proxy, so no extra query per option.
     */
    private static MasterProductOption linkedMaster(ProductListingOption option,
                                                    Map<Long, MasterProductOption> byMasterOptionId) {
        MasterProductOption linked = option.getMasterProductOption();
        return linked == null ? null : byMasterOptionId.get(linked.getId());
    }

    /**
     * 2609_22/D5: 셀옵션 ?? 마스터옵션 ?? 마스터. A channel-only option has no master option, so the cell's own
     * values are its only source.
     *
     * <p>⚠️ Nested calls of the SAME two-argument {@code merge} — never add a three-argument overload: the
     * rule "the later argument wins" must live in exactly one place.</p>
     */
    private static Map<String, String> mergedAttributes(Map<String, String> masterAttributes,
                                                        MasterProductOption masterOption,
                                                        ProductListingOption cellOption) {
        return OptionCategoryMeta.merge(
                OptionCategoryMeta.merge(masterAttributes,
                        masterOption != null ? masterOption.getCategoryAttributes() : null),
                cellOption.getCategoryAttributes());
    }

    /** 2609_22/D5: same three-tier merge for the product-info disclosure values. */
    private static Map<String, String> mergedNotices(Map<String, String> masterNotices,
                                                     MasterProductOption masterOption,
                                                     ProductListingOption cellOption) {
        return OptionCategoryMeta.merge(
                OptionCategoryMeta.merge(masterNotices,
                        masterOption != null ? masterOption.getCategoryNotices() : null),
                cellOption.getCategoryNotices());
    }

    /**
     * One option's {@code images[]} (FEATURE_2611_11 / D8 · D21 · D22 · D38). imageOrder 0 = the representation image:
     * the option's own market main photo while the thumbnail is the market's ({@code thumbnailSource = MARKET}),
     * otherwise the listing thumbnail (auto · uploaded, or an option without market photos). Then the option's other
     * market photos in market order with their own {@code imageType} — kept whichever thumbnail is in use (D22). A
     * stored photo without a type is not sent (Coupang needs one).
     */
    private static List<Map<String, Object>> itemImages(GeneratedProductData gen, List<ListingMarketImage> photos) {
        boolean marketThumbnail = gen != null && gen.getThumbnailSource() == GeneratedContentSource.MARKET;
        String representation = gen != null ? gen.getThumbnailUrl() : null;
        if (marketThumbnail) {
            for (ListingMarketImage photo : photos) {
                if (Boolean.TRUE.equals(photo.getRepresentative())) {
                    representation = photo.getImageUrl();
                    break;
                }
            }
        }
        List<Map<String, Object>> images = new ArrayList<>();
        images.add(image(0, IMAGE_TYPE_REPRESENTATION, representation));
        for (ListingMarketImage photo : photos) {
            if (!Boolean.TRUE.equals(photo.getRepresentative()) && photo.getMarketImageType() != null) {
                images.add(image(images.size(), photo.getMarketImageType(), photo.getImageUrl()));
            }
        }
        return images;
    }

    /** One {@code images[]} entry — the url is ours (S3), Coupang ingests it into its CDN. */
    private static Map<String, Object> image(int order, String type, String url) {
        Map<String, Object> image = new LinkedHashMap<>();
        image.put("imageOrder", order);
        image.put("imageType", type);
        image.put("vendorPath", url);
        return image;
    }

    /**
     * 93: detail HTML → Coupang {@code contents[]} shape (a single TEXT block carrying the whole HTML string).
     * Loop-invariant (every option shares the same detail page) → built once per payload.
     */
    private static List<Map<String, Object>> detailContents(String html) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("content", html);
        detail.put("detailType", CONTENT_DETAIL_TYPE);

        Map<String, Object> contents = new LinkedHashMap<>();
        contents.put("contentsType", CONTENTS_TYPE);
        contents.put("contentDetails", List.of(detail));
        return List.of(contents);
    }

    /** 93: Coupang caps sellerProductName at 100 chars — hard cut (no ellipsis; it would only cost a char). */
    private static String limitName(String name) {
        if (name == null || name.length() <= MAX_SELLER_PRODUCT_NAME_LENGTH) {
            return name;
        }
        log.warn("[COUPANG-ADAPTER] sellerProductName {}자 → {}자로 절단",
                name.length(), MAX_SELLER_PRODUCT_NAME_LENGTH);
        return name.substring(0, MAX_SELLER_PRODUCT_NAME_LENGTH);
    }

    /**
     * Resolve the cell's shipping config field-wise (channel ?? master ?? account default, 75) and assert
     * every register-required field is present. Missing config / all overrides absent → the required fields
     * come back null → 400 (push must not proceed). {@code remoteAreaDeliverable} is transmitted as the
     * resolved "Y"/"N" String. {@code freeShipOverAmount} is optional (only relevant for CONDITIONAL_FREE).
     */
    /**
     * 77: read-only mirror of {@link #requireShippingConfig} — same rules, no throw. Touches LAZY
     * master/seller through the resolver, so callers must be inside a transaction (open-in-view=false).
     */
    @Override
    public boolean isShippingReady(ProductListing cell) {
        return ShippingReadiness.check(shippingConfigResolver.resolve(cell)).ready();
    }

    private ResolvedShippingConfig requireShippingConfig(ProductListing cell) {
        ResolvedShippingConfig cfg = shippingConfigResolver.resolve(cell);
        // 77: the same judgement the read path exposes as shippingReady (no drift between guard and flag).
        ShippingReadiness.Readiness readiness = ShippingReadiness.check(cfg);
        if (!readiness.missing().isEmpty()) {
            throw new IllegalArgumentException("배송설정 미완료 — 누락 필드: " + String.join(", ", readiness.missing()));
        }
        // 75: Coupang forbids 묶음배송(UNION_DELIVERY) together with 착불(CHARGE_RECEIVED).
        if (readiness.unionChargeConflict()) {
            throw new IllegalArgumentException("배송설정 오류 — 묶음배송(UNION_DELIVERY)은 착불(CHARGE_RECEIVED)과 함께 설정할 수 없습니다");
        }
        return cfg;
    }

    /** Top-level delivery / return-center / outbound-place block from the resolved shipping config (72/73/75). */
    private static void putShippingBlock(Map<String, Object> payload, ResolvedShippingConfig cfg) {
        payload.put("deliveryMethod", cfg.deliveryMethod());
        payload.put("deliveryCompanyCode", cfg.deliveryCompanyCode());
        payload.put("deliveryChargeType", cfg.deliveryChargeType());
        // 96 ⑧: 무료배송(FREE) leaves both columns null, and Coupang rejects the product for the missing
        // '무료배송을 위한 조건 금액'. The FREE→0 rule lives in ShippingReadiness so the register guard and this
        // payload can never drift (77).
        payload.put("deliveryCharge", ShippingReadiness.effectiveDeliveryCharge(cfg));
        payload.put("freeShipOverAmount", ShippingReadiness.effectiveFreeShipOverAmount(cfg));
        payload.put("deliveryChargeOnReturn", cfg.deliveryChargeOnReturn());
        payload.put("remoteAreaDeliverable", cfg.remoteAreaDeliverable());
        payload.put("unionDeliveryType", cfg.unionDeliveryType());
        payload.put("returnCenterCode", cfg.returnCenterCode());
        payload.put("returnChargeName", cfg.returnChargeName());
        payload.put("companyContactNumber", cfg.returnContactNumber());
        payload.put("returnZipCode", cfg.returnZipCode());
        payload.put("returnAddress", cfg.returnAddress());
        payload.put("returnAddressDetail", cfg.returnAddressDetail());
        payload.put("returnCharge", cfg.returnCharge());
        payload.put("outboundShippingPlaceCode", cfg.outboundShippingPlaceCode());
    }

    /**
     * Merged category-attribute map → Coupang vendorItem {@code attributes[]} shape (47/59), with the category's
     * 기본 단위 appended to bare numbers (96 ④).
     *
     * <p>The API has no unit field — the docs spell out that {@code attributeValueName} is "옵션타입명에 해당하는
     * Value를 단위와 함께 입력 (예시 "200ml")"; WING's number+dropdown UI simply concatenates before sending.
     * A live account rejected our numbers-only payload with "유효하지 않은 구매 옵션 값 혹은 단위가 존재합니다".</p>
     */
    /**
     * One-line summary of each item's attributes as sent ({@code itemName: name=value, ...}), for diagnosing a
     * rejected register. Product data only — no buyer or account fields are read.
     */
    @SuppressWarnings("unchecked")
    static String describeItemAttributes(Map<String, Object> payload) {
        Object items = payload.get("items");
        if (!(items instanceof List<?> list) || list.isEmpty()) {
            return "(items 없음)";
        }
        List<String> parts = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> item)) {
                continue;
            }
            List<String> pairs = new ArrayList<>();
            if (item.get("attributes") instanceof List<?> attrs) {
                for (Object a : attrs) {
                    if (a instanceof Map<?, ?> attr) {
                        pairs.add(attr.get("attributeTypeName") + "=" + attr.get("attributeValueName"));
                    }
                }
            }
            parts.add(item.get("itemName") + ": " + (pairs.isEmpty() ? "(속성 없음)" : String.join(", ", pairs)));
        }
        return String.join(" / ", parts);
    }

    /** FEATURE_2610_36 / D10 ①: the {@code bundleInfo.bundleType} a built payload sends. */
    static String sentBundleType(Map<String, Object> payload) {
        return payload.get("bundleInfo") instanceof Map<?, ?> info ? (String) info.get("bundleType") : null;
    }

    /** FEATURE_2610_34: whether any item of the payload sends a 총 수량 attribute. */
    static boolean carriesGrandTotal(Map<String, Object> payload) {
        if (!(payload.get("items") instanceof List<?> items)) {
            return false;
        }
        for (Object o : items) {
            if (o instanceof Map<?, ?> item && item.get("attributes") instanceof List<?> attrs) {
                for (Object a : attrs) {
                    if (a instanceof Map<?, ?> attr && GRAND_TOTAL_QUANTITY.equals(attr.get("attributeTypeName"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * FEATURE_2610_38: whether 총 수량 can be left out — false when some item carries 총 수량 as its only attribute
     * (Coupang refuses an item without attributes).
     */
    static boolean omittable(Map<String, Object> payload) {
        if (!(payload.get("items") instanceof List<?> items)) {
            return true;
        }
        for (Object o : items) {
            if (o instanceof Map<?, ?> item && item.get("attributes") instanceof List<?> attrs && !attrs.isEmpty()
                    && attrs.stream().allMatch(a -> a instanceof Map<?, ?> attr
                            && GRAND_TOTAL_QUANTITY.equals(attr.get("attributeTypeName")))) {
                return false;
            }
        }
        return true;
    }

    /**
     * FEATURE_2610_34: a copy of the payload without the 총 수량 attribute; an item left with no attribute loses the
     * {@code attributes} key (as when none is stored). The given payload is not changed.
     */
    static Map<String, Object> withoutGrandTotal(Map<String, Object> payload) {
        Map<String, Object> copy = new LinkedHashMap<>(payload);
        if (!(payload.get("items") instanceof List<?> items)) {
            return copy;
        }
        List<Object> copiedItems = new ArrayList<>();
        for (Object o : items) {
            if (!(o instanceof Map<?, ?> item) || !(item.get("attributes") instanceof List<?> attrs)) {
                copiedItems.add(o);
                continue;
            }
            List<Object> kept = new ArrayList<>();
            for (Object a : attrs) {
                if (!(a instanceof Map<?, ?> attr && GRAND_TOTAL_QUANTITY.equals(attr.get("attributeTypeName")))) {
                    kept.add(a);
                }
            }
            Map<Object, Object> copiedItem = new LinkedHashMap<>(item);
            if (kept.isEmpty()) {
                copiedItem.remove("attributes");
            } else {
                copiedItem.put("attributes", kept);
            }
            copiedItems.add(copiedItem);
        }
        copy.put("items", copiedItems);
        return copy;
    }

    static final String FETCH_IN_PROGRESS_MESSAGE = "상품 수정 진행중입니다. 잠시 후 다시 시도해주십시오.";
    private static final String DETAIL_HTML_MISSING = "상세 HTML 미생성 — 재생성 후 등록하세요";

    private static final String PER_UNIT_QUANTITY = "개당 수량";
    private static final String QUANTITY = "수량";
    private static final String GRAND_TOTAL_QUANTITY = "총 수량";
    private static final Pattern COUNT_VALUE = Pattern.compile("^(\\d+)\\s*(개)?$");

    /**
     * Coupang ties three purchase-option attributes together: 총 수량 = 개당 수량 × 수량 (12개입 × 2 → 24).
     * Earlier screens stored 총 수량 as the item-quantity sum (= 수량), which Coupang rejects with
     * "유효하지 않은 구매 옵션 값 혹은 단위가 존재합니다" (2026-10-07, master 1899). Recompute it at send time so
     * already-stored options go out right without a data fix. Only rewrites an existing 총 수량 whose two inputs are
     * plain counts; anything else is sent unchanged. The stored value is never mutated.
     */
    static Map<String, String> withConsistentGrandTotal(Map<String, String> attrs) {
        if (!attrs.containsKey(GRAND_TOTAL_QUANTITY)) {
            return attrs;
        }
        Long perUnit = countOf(attrs.get(PER_UNIT_QUANTITY));
        Long quantity = countOf(attrs.get(QUANTITY));
        if (perUnit == null || quantity == null) {
            return attrs;
        }
        Map<String, String> fixed = new LinkedHashMap<>(attrs);
        fixed.put(GRAND_TOTAL_QUANTITY, String.valueOf(perUnit * quantity));
        return fixed;
    }

    private static Long countOf(String value) {
        if (value == null) {
            return null;
        }
        java.util.regex.Matcher m = COUNT_VALUE.matcher(value.trim());
        return m.matches() ? Long.valueOf(m.group(1)) : null;
    }

    private static List<Map<String, Object>> toAttributes(Map<String, String> values,
                                                          Map<String, String> unitByAttr,
                                                          Map<String, List<String>> usableByAttr,
                                                          boolean searchOnly) {
        List<Map<String, Object>> attributes = new ArrayList<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            Map<String, Object> attribute = new LinkedHashMap<>();
            attribute.put("attributeTypeName", entry.getKey());
            attribute.put("attributeValueName", withUsableUnitCase(
                    withUnit(entry.getKey(), entry.getValue(), unitByAttr), usableByAttr.get(entry.getKey())));
            // FEATURE_2610_38 / D24: Coupang registers an attribute without "exposed" as a purchase option.
            if (searchOnly) {
                attribute.put("exposed", "NONE");
            }
            attributes.add(attribute);
        }
        return attributes;
    }

    /** FEATURE_2610_38 / D24: names of the category's search-option (exposed=NONE) attributes. */
    private static Set<String> searchOptionNames(CategoryMetaSchema schema) {
        return schema.attributes().stream()
                .filter(a -> !a.purchaseOption())
                .map(CategoryAttribute::name)
                .collect(Collectors.toSet());
    }

    /**
     * FEATURE_2610_38 / D24: the values an AB item may send — search options of the category only. A purchase option
     * and a name the category does not list are dropped (the stored value is never mutated).
     */
    static Map<String, String> searchOptionsOnly(Map<String, String> values, Set<String> searchOptionNames) {
        Map<String, String> kept = new LinkedHashMap<>();
        values.forEach((name, value) -> {
            if (searchOptionNames.contains(name)) {
                kept.put(name, value);
            }
        });
        return kept;
    }

    /** FEATURE_2610_38 / D24: the 400 text naming the option and up to five search options to fill in. */
    static String abSearchAttributeRequired(String optionName, CategoryMetaSchema schema) {
        List<String> candidates = schema.attributes().stream()
                .filter(a -> !a.purchaseOption())
                .map(CategoryAttribute::name)
                .limit(5)
                .toList();
        return AB_SEARCH_ATTRIBUTE_REQUIRED + optionName + (candidates.isEmpty()
                ? " — 이 카테고리에는 검색 옵션 속성이 없습니다"
                : " — 마스터 상세의 쿠팡 카테고리 속성에서 하나를 입력하세요: " + String.join(", ", candidates));
    }

    /**
     * Rewrites the unit suffix of {@code "number + unit"} to the spelling Coupang lists in {@code usableUnits} when
     * they differ only by case ({@code "2.1l"} → {@code "2.1L"}). Coupang rejects the whole register with
     * "유효하지 않은 구매 옵션 값 혹은 단위가 존재합니다" for a unit that is not in the list (2026-10-09, 개당 용량).
     * A suffix that matches no usable unit, a bare number, or an attribute without a unit list is returned unchanged.
     * The stored value is never mutated.
     */
    static String withUsableUnitCase(String value, List<String> usableUnits) {
        if (value == null || usableUnits == null || usableUnits.isEmpty()) {
            return value;
        }
        var matcher = NUMBER_WITH_SUFFIX.matcher(value.trim());
        if (!matcher.matches()) {
            return value;
        }
        String suffix = matcher.group(2).trim();
        if (usableUnits.contains(suffix)) {
            return value;
        }
        for (String unit : usableUnits) {
            if (unit.equalsIgnoreCase(suffix)) {
                return matcher.group(1) + unit;
            }
        }
        return value;
    }

    /**
     * 96 ④: append the attribute's 기본 단위 when the stored value is a bare number. A value that already
     * carries a unit is sent verbatim — the user may have typed a different one (kg vs g) and overwriting it
     * would change the meaning. ⚠️ The stored value is never mutated; the unit is attached at send time only.
     */
    private static String withUnit(String name, String value, Map<String, String> unitByAttr) {
        if (value == null) {
            return null;
        }
        String unit = unitByAttr.get(name);
        String trimmed = value.trim();
        if (unit == null || !NUMERIC_VALUE.matcher(trimmed).matches()) {
            return value;
        }
        String withUnit = trimmed + unit;
        if (withUnit.length() > MAX_ATTRIBUTE_VALUE_LENGTH) {
            // Sent as-is on purpose: truncating "1000그램" mid-unit would change what the value means, and the
            // 30-char cap has never been hit on a live account. Coupang's own error is the better signal.
            log.warn("[COUPANG-ADAPTER] attributeValueName '{}' {}자 — 쿠팡 상한 {}자 초과",
                    withUnit, withUnit.length(), MAX_ATTRIBUTE_VALUE_LENGTH);
        }
        return withUnit;
    }

    /**
     * 96 ⑩: the notices of the 품목군 the user picked on the master ({@code categoryNoticeGroup}, 91).
     * 품목군 share notice keys (농수축산물 ↔ 가공식품 share three), so the detail→group map must be built from
     * one group only — otherwise the shared keys go out labelled with whichever group came first in the schema.
     * A legacy master with no stored group keeps the old first-wins behaviour (no regression).
     */
    private static List<CategoryNotice> noticesOfSelectedGroup(CategoryMetaSchema schema, String selected) {
        if (selected == null || selected.isBlank()) {
            return schema.notices();
        }
        return schema.notices().stream()
                .filter(n -> selected.equals(n.groupName()))
                .toList();
    }

    /**
     * 2609_45/D12: 셀 그룹 ?? 마스터 그룹. When a channel keeps its own category, the 품목군 is that category's,
     * not the master's. null (neither set) keeps 96 ⑩'s first-wins fallback for legacy masters.
     */
    private static String selectedNoticeGroup(ProductListing cell, MasterProduct master) {
        String cellGroup = cell.getCategoryNoticeGroup();
        if (cellGroup != null && !cellGroup.isBlank()) {
            return cellGroup;
        }
        String masterGroup = master != null ? master.getCategoryNoticeGroup() : null;
        return masterGroup == null || masterGroup.isBlank() ? null : masterGroup;
    }

    /**
     * Merged product-info-disclosure map → Coupang vendorItem {@code notices[]} shape (47/59/61). Each item
     * carries the required {@code noticeCategoryName}, derived from {@code groupByDetail}. A detail with no
     * group mapping (unknown/legacy key) is skipped (warn) to avoid pushing an incomplete notice.
     */
    private static List<Map<String, Object>> toNotices(Map<String, String> values,
                                                       Map<String, String> groupByDetail) {
        List<Map<String, Object>> notices = new ArrayList<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String group = groupByDetail.get(entry.getKey());
            if (group == null) {
                log.warn("[COUPANG-ADAPTER] notice detail '{}' has no noticeCategoryName group — skipped",
                        entry.getKey());
                continue;
            }
            Map<String, Object> notice = new LinkedHashMap<>();
            notice.put("noticeCategoryName", group);
            notice.put("noticeCategoryDetailName", entry.getKey());
            notice.put("content", entry.getValue());
            notices.add(notice);
        }
        return notices;
    }

    /** Coupang statusName → cell {@link ListingStatus}. Unknown → SUBMITTED (conservative). */
    private ListingStatus mapStatus(String statusName) {
        return switch (statusName) {
            case "임시저장", "승인요청", "승인대기중", "심사중" -> ListingStatus.SUBMITTED;
            case "승인완료", "부분승인완료" -> ListingStatus.SELLING;
            case "승인반려" -> ListingStatus.REJECTED;
            default -> ListingStatus.SUBMITTED;
        };
    }

    private static String asTextOrNull(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    /** 2609_22: absent / null / non-numeric → null (the import service decides what a missing price means). */
    private static BigDecimal asDecimalOrNull(JsonNode node, String field) {
        JsonNode v = node.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        try {
            return new BigDecimal(v.asText().trim());
        } catch (NumberFormatException e) {
            log.warn("[COUPANG-ADAPTER] {} 숫자 변환 실패: {}", field, v.asText());
            return null;
        }
    }

    /** 2609_22: absent / null / non-numeric → null (stock then falls back through ListingStockPolicy). */
    private static Integer asIntOrNull(JsonNode node, String field) {
        BigDecimal value = asDecimalOrNull(node, field);
        return value == null ? null : value.intValue();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("쿠팡 페이로드 직렬화 실패", e);
        }
    }

    private JsonNode readJson(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception e) {
            log.warn("[COUPANG-ADAPTER] 응답 파싱 실패: {}", e.getMessage());
            throw new IllegalStateException("쿠팡 응답 파싱 실패", e);
        }
    }
}
