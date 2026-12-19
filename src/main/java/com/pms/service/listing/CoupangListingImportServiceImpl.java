package com.pms.service.listing;

import com.pms.domain.GeneratedContentSource;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterProductOptionItem;
import com.pms.domain.OptionApprovalStatus;
import com.pms.domain.Platform;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.Seller;
import com.pms.dto.request.ListingImportPreviewRequest;
import com.pms.dto.request.ListingImportRequest;
import com.pms.dto.response.ChannelAddResponse;
import com.pms.dto.response.ListingImportPreviewResponse;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.CategoryMappingRepository;
import com.pms.repository.MarketplaceAccountRepository;
import com.pms.repository.MasterPlatformCategoryRepository;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionItemRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.PlatformCategoryRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.SellerRepository;
import com.pms.service.ListingAssetService;
import com.pms.service.coupang.SyncWindow;
import com.pms.service.lotteon.LotteonNoticeConverter;
import com.pms.service.masterstock.MasterStockRecalculator;
import com.pms.service.masterstock.NewChannelOptionStock;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 마켓 상품 가져오기 (FEATURE_2609_22 / D8~D20). See {@link CoupangListingImportService}.
 *
 * <p>구조는 {@code ChannelAddServiceImpl} 을 따른다(검증 → 셀 → 옵션·BOM → 자동생성 → 응답).
 * ⚠️ 단 {@code ChannelAddServiceImpl} 의 {@code REQUIRES_NEW}(배치가 셀마다 독립 커밋을 해야 해서 있는 것)는
 * 복제하지 않았다 — 가져오기는 단건이라 격리할 형제 트랜잭션이 없다.</p>
 *
 * <p>🔁 2609_79 / UX D70: 판매상품을 붙이는 처리는 이 서비스 한 곳이다 — 「새 마스터」 도 3단 페이지가 마스터를
 * 만든 뒤 이 서비스로 붙인다(옛 {@code MasterFromChannelServiceImpl} 저장 경로는 없어졌다).</p>
 *
 * <p>🔴 자동생성(2609_47/D2): 셀·옵션·BOM 을
 * 먼저 커밋하고 <b>트랜잭션 밖에서</b> 자동생성을 돌린다. 사진이 하나도 없는 물품이면 자동생성이 400 을 던지는데,
 * 같은 트랜잭션 안에서 부르면 그 실패가 셀까지 되돌려 "쿠팡 ID 를 넣었는데 아무것도 안 생긴다" 가 된다.
 * 사진은 나중에 채우고 [재생성] 하면 된다.</p>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CoupangListingImportServiceImpl implements CoupangListingImportService {

    private static final Logger log = LoggerFactory.getLogger(CoupangListingImportServiceImpl.class);

    /**
     * D15 고정 문구. 사용자가 정한 문장이므로 <b>임의로 바꾸지 말 것</b>(프론트가 이 문구를 그대로 띄운다).
     */
    static final String CATEGORY_WARNING =
            "정확한 카테고리 매핑이 안되어 마스터 프로덕트의 카테고리가 적용되었습니다. "
                    + "채널에 반영될 때까지 카테고리별 수수료 차이로 인한 마진 오차가 발생할 수 있습니다.";

    private final MasterProductRepository masterProductRepository;
    private final MasterProductComponentRepository masterProductComponentRepository;
    private final MasterProductOptionRepository masterProductOptionRepository;
    private final MasterProductOptionItemRepository masterProductOptionItemRepository;
    private final ProductListingRepository productListingRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    private final ProductRepository productRepository;
    private final SellerRepository sellerRepository;
    private final MarketplaceAccountRepository marketplaceAccountRepository;
    private final CategoryMappingRepository categoryMappingRepository;
    private final MasterPlatformCategoryRepository masterPlatformCategoryRepository;
    private final PlatformCategoryRepository platformCategoryRepository;
    private final ListingChannelResolver resolver;
    private final MasterOptionChannelSync masterOptionChannelSync;
    private final ListingAssetService listingAssetService;
    /** FEATURE_2611_11: the market values of the imported product (names · photos · detail). */
    private final ListingMarketSyncService listingMarketSyncService;
    /** FEATURE_2611_27: the market-value groups of the imported product. */
    private final ListingMarketValueService listingMarketValueService;
    /** FEATURE_2612_03 / D45: the stock state after the import (FEATURE_2612_13 / D82: the ACTUAL recompute and push go through {@link NewChannelOptionStock}). */
    private final MasterStockRecalculator masterStockRecalculator;
    private final NewChannelOptionStock newChannelOptionStock;

    /**
     * Self proxy: {@code importListing} 은 트랜잭션 밖에서 {@link #importInTransaction} 을 <b>프록시 경유로</b>
     * 불러 셀·옵션·BOM 을 먼저 커밋시킨다(2609_47/D2). 직접 호출({@code this.importInTransaction})은 프록시를
     * 타지 않아 {@code @Transactional} 이 무효가 된다.
     */
    @Autowired
    @Lazy
    private CoupangListingImportServiceImpl self;

    // ------------------------------------------------------------------ preview

    @Override
    public ListingImportPreviewResponse preview(Long masterProductId, ListingImportPreviewRequest request) {
        Platform platform = Platform.from(request.getPlatform());
        ImportContext ctx = validate(masterProductId, request.getSellerId(),
                platform, request.getPlatformProductId());
        ImportedProduct fetched = fetchProduct(ctx, request.getPlatformProductId());

        boolean matched = categoryMatches(ctx.master(), platform, fetched.categoryCode());
        return ListingImportPreviewResponse.builder()
                // FEATURE_2611_12 / D19: a market with one product name (11st · LotteON) gives it as the display name
                // only.
                .productName(fetched.productName() != null ? fetched.productName() : fetched.displayName())
                .status(fetched.status())
                .categoryCode(fetched.categoryCode())
                .categoryMatched(matched)
                .categoryWarning(categoryWarning(matched, platform, fetched.categoryCode()))
                // 2609_63/D11: 이 쿠팡 상품의 연결 끊긴 판매상품이 있어 그 행을 다시 쓴다는 표시.
                // 🔴 셀 id·옵션 수 같은 내부 값은 싣지 않는다.
                .reusesExistingListing(ctx.existing() != null)
                .channelTags(channelTags(ctx.master(), fetched.tags()))
                .components(previewComponents(ctx.components()))
                // Onboarding (2026-09-19): the preview hands the market image URLs over as they are — nothing is
                // downloaded here (the commit copies them, FEATURE_2611_11 / D6 · D36). Never merge the thumbnails
                // (processed) and the detail images (near-original) into one list.
                .thumbnailImages(fetched.thumbnailImages())
                .detailImages(fetched.detailImages())
                .options(fetched.options().stream()
                        .map(o -> ListingImportPreviewResponse.Option.builder()
                                .itemName(o.itemName())
                                .vendorItemId(o.vendorItemId())
                                .sellerProductItemId(o.sellerProductItemId())
                                .salePrice(o.salePrice())
                                .stockQuantity(o.stockQuantity())
                                .build())
                        .collect(Collectors.toList()))
                .build();
    }

    // ------------------------------------------------------------------ commit

    /**
     * 셀·옵션·BOM 을 만든 뒤(원자적) <b>커밋된 다음</b> 자동생성을 돌린다(2609_47/D1·D2).
     *
     * <p>클래스에 {@code @Transactional(readOnly = true)} 가 걸려 있으므로 {@code NOT_SUPPORTED} 로 명시해
     * 읽기 전용 트랜잭션이 이 진입점을 감싸지 않게 한다 — 그래야 {@link #importInTransaction} 이 자기 트랜잭션을
     * 열고 <b>커밋</b>한 뒤에 자동생성이 그 셀을 조회할 수 있다.</p>
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ChannelAddResponse importListing(Long masterProductId, ListingImportRequest request) {
        ImportAndRead done = self.importAndRead(masterProductId, request);   // ← committed here
        ChannelAddResponse imported = done.response();
        Long listingId = imported.getProductListingId();
        // FEATURE_2611_11 / D2 · D4 · D6 · D8: the market's own 「등록상품명」 · photos · detail go on the listing BEFORE the
        // generation — the generation then keeps them (origin MARKET) and only fills what the market did not give.
        applyMarketValues(listingId, done.fetched());
        applyMarketValueGroups(listingId, done.fetched());
        return imported.toBuilder()
                .assetsGenerated(generateAssets(listingId))
                // 자동생성이 실패해도 404 가 아니다(2609_47/D3) — 썸네일·상세만 null 로 돌아온다.
                .generated(listingAssetService.getGenerated(listingId))
                .build();
    }

    /**
     * {@code importListing} 의 본문. 전부 성공하거나 전부 롤백된다(단일 트랜잭션).
     *
     * <p>⚠️ 내부 사정이라 인터페이스에 올리지 않는다 — Spring Boot 기본이 CGLIB 프록시라 구현체 타입({@code self})
     * 주입으로 프록시를 탄다. 프록시가 잡으려면 <b>public</b> 이어야 한다.</p>
     */
    @Transactional
    public ChannelAddResponse importInTransaction(Long masterProductId, ListingImportRequest request) {
        return importAndRead(masterProductId, request).response();
    }

    /**
     * {@link #importInTransaction} plus the product it read from the market (FEATURE_2611_11) — so the market values can
     * be applied after the commit without a second market call. Same transaction rule (public for the proxy).
     */
    @Transactional
    public ImportAndRead importAndRead(Long masterProductId, ListingImportRequest request) {
        // Defence in depth: a direct call may skip the preview entirely, so every preview guard runs again.
        Platform platform = Platform.from(request.getPlatform());
        ImportContext ctx = validate(masterProductId, request.getSellerId(),
                platform, request.getPlatformProductId());
        // The market is re-read here on purpose (D-commit): prices/options may have moved since the preview,
        // and the client's copy of them is never trusted.
        ImportedProduct fetched = fetchProduct(ctx, request.getPlatformProductId());

        Map<ListingImportRequest.OptionSpec, ImportedProduct.Option> pairs =
                matchOptions(request.getOptions(), fetched.options());
        // The master's components, keyed by id. ⚠️ Read the FK's id only — these are LAZY proxies, and they
        // are perfectly good FK targets for the rows written below (no extra query).
        Map<Long, Product> componentProducts = new LinkedHashMap<>();
        for (MasterProductComponent component : ctx.components()) {
            componentProducts.put(component.getProduct().getId(), component.getProduct());
        }
        Set<Long> componentIds = componentProducts.keySet();
        for (ListingImportRequest.OptionSpec spec : request.getOptions()) {
            assertCoversComponents(spec, componentIds);
        }

        NewChannelOptionStock.Baseline baseline = newChannelOptionStock.before(masterProductId);

        // --- 1) master options first: creating one propagates to the master's OTHER cells (intended), and
        //        this cell does not exist yet, so it cannot be touched by that propagation.
        List<KnownOption> known = loadMasterOptions(masterProductId);
        Map<ListingImportRequest.OptionSpec, MasterProductOption> masterOptionBySpec = new LinkedHashMap<>();
        for (ListingImportRequest.OptionSpec spec : request.getOptions()) {
            masterOptionBySpec.put(spec, resolveMasterOption(ctx.master(), spec, known, componentProducts));
        }

        // --- 2) the cell itself
        boolean matched = categoryMatches(ctx.master(), platform, fetched.categoryCode());
        // 2609_45/D9·D12: the cell keeps its own category when it differs from the master's AND that category
        // carries a commission (D11). Only then do the channel-scoped attributes/notices/group belong on the
        // cell — with the master category in force they would be values of the wrong schema.
        boolean keepsOwnCategory = !matched && hasCommission(platform, fetched.categoryCode());
        List<String> channelTags = channelTags(ctx.master(), fetched.tags());
        // 2609_63/D2·D7: 연결이 끊긴 그 상품의 셀이 있으면 <b>그 행을 그대로 쓴다</b>(= UPDATE).
        // 🔴 `.id(null)` 을 넣지 말 것 — toBuilder() 가 id 를 이어받는 것이 재사용의 핵심이다. 새 행이 생기면
        // 주문·문의·정산 기록이 통째로 끊긴다. ⚠️ 여기 나열하지 않은 컬럼(배송 override·상세 템플릿 등)은
        // toBuilder() 가 그대로 이어받는다 — 그게 의도다(D7). tenantId 도 자기 필드라 복사되고,
        // created_date 는 updatable=false 라 UPDATE 로 지워지지 않는다.
        ProductListing.ProductListingBuilder cellBuilder =
                ctx.existing() != null ? ctx.existing().toBuilder() : ProductListing.builder();
        ProductListing cell = productListingRepository.save(cellBuilder
                .masterProduct(ctx.master())
                .seller(ctx.seller())
                .platform(platform)
                .platformProductId(request.getPlatformProductId())
                // 2609_22/D16 → 2609_45/D9: the market's own leaf code. This is now the category this cell
                // actually uses (unless it equals the master's, or has no commission — see the resolver).
                .platformCategoryCode(fetched.categoryCode())
                // 2609_45/D12: the group of THAT category. null when the master's category is in force —
                // leaving a stale group would filter the notices of a schema this cell no longer uses.
                .categoryNoticeGroup(keepsOwnCategory ? fetched.noticeGroup() : null)
                // 노출상품명 = the market's displayProductName (등록상품명 when absent) — never the 등록상품명 first,
                // or the next push swaps the two names. A missing one would violate NOT NULL, so fall back.
                .name(fetched.displayName() == null || fetched.displayName().isBlank()
                        ? ctx.master().getName() : fetched.displayName())
                // D19: the product is already live on the market — take its status, and it is not pending sync.
                .status(fetched.status())
                .needsMarketSync(false)
                // FEATURE_2610_36 / D10 ②: the bundle type the market reports; none keeps a reused row's own value.
                .marketBundleType(fetched.marketBundleType() != null ? fetched.marketBundleType()
                        : ctx.existing() != null ? ctx.existing().getMarketBundleType() : null)
                // D17: null (not an empty list) means "no channel tags" — see the entity note.
                .tags(channelTags.isEmpty() ? null : channelTags)
                .build());

        // FEATURE_2610_24 / D64: a LotteON import fills the master's missing notice values — same transaction.
        if (platform == Platform.LOTTEON) {
            fillMasterNotices(ctx.master(), fetched);
        }

        // --- 3) cell options (구성품은 연결된 마스터 옵션이 갖는다 — 2609_71)
        // 2609_63/D6: 재사용 셀이면 기존 옵션 행도 다시 쓴다. 매칭 축은 matchOptions 와 같다(vendorItemId → 이름).
        List<ProductListingOption> existingOptions = ctx.existing() == null ? List.of()
                : productListingOptionRepository.findByProductListingId(cell.getId());
        Map<ListingImportRequest.OptionSpec, ProductListingOption> reuseBySpec =
                matchExistingOptions(request.getOptions(), pairs, existingOptions);

        for (ListingImportRequest.OptionSpec spec : request.getOptions()) {
            ImportedProduct.Option market = pairs.get(spec);
            ProductListingOption reusable = reuseBySpec.get(spec);
            ProductListingOption.ProductListingOptionBuilder optionBuilder =
                    reusable != null ? reusable.toBuilder() : ProductListingOption.builder();
            productListingOptionRepository.save(optionBuilder
                    .productListing(cell)
                    .masterProductOption(masterOptionBySpec.get(spec))     // FK, 01/D1
                    // D12: the market already shows this name — a master rename must not silently overwrite it.
                    .optionName(market.itemName())
                    .optionNameSource(GeneratedContentSource.MANUAL_OVERRIDE)
                    // D13: the real market price. MANUAL_OVERRIDE keeps regenerate from replacing it with the
                    // calculated one (guaranteed by 2609_19, not by 01) — see the note on regenerateAssets below.
                    .sellingPrice(market.salePrice())
                    .originalPrice(market.originalPrice())
                    .priceSource(GeneratedContentSource.MANUAL_OVERRIDE)
                    // 2609_39/D19 ④: an imported option's price was READ FROM the market, so the two columns
                    // start out equal. Without this the cell would look "아직 안 밀림" from its first day.
                    .marketPrice(market.salePrice())
                    .marketPriceAt(LocalDateTime.now(SyncWindow.KST))
                    // FEATURE_2612_13 / D81 · D82: an ACTUAL master's channel option is created without a number;
                    // NewChannelOptionStock.after (around importAndRead) then writes the master's numbers.
                    .stockQuantity(ctx.master().getStockMode() == MasterStockMode.ACTUAL
                            ? null : market.stockQuantity())
                    .platformOptionId(market.vendorItemId())
                    .sellerProductItemId(market.sellerProductItemId())
                    // D20: an id exists ⇒ the market approved it (Coupang vendorItemId · 11st prdStckNo, FEATURE_2611_12 /
                    // D25 · LotteON sitmNo, FEATURE_2610_24 / D60); without one it is still awaiting approval.
                    .approvalStatus(market.vendorItemId() != null
                            ? OptionApprovalStatus.APPROVED : OptionApprovalStatus.NOT_APPROVED)
                    .active(true)                                          // it is being sold on the market
                    // 2609_45/D12: when the cell keeps its own category, the cell option map is that channel's
                    // ONLY source (D12-1 removes the master values from the merge base) → store the option's
                    // attributes WHOLE, common ones included. Same category → leave null: the master's values
                    // are the answer and copying them would create a second, diverging copy.
                    .categoryAttributes(keepsOwnCategory ? emptyToNull(market.attributes()) : null)
                    .categoryNotices(keepsOwnCategory ? emptyToNull(market.notices()) : null)
                    .build());
        }
        masterStockRecalculator.writeStockState(ctx.master().getId());

        // 마켓에 더 이상 없는 잔여 옵션은 <b>비활성</b>으로 내린다 — 🔴 지우지 않는다(규칙 42 + order_line ·
        // settlement_line · price_change_log FK). 이 행들의 masterProductOption 은 연결 해제 때 이미 null 이라
        // 채널 전용 비활성 옵션으로 남는다(2609_22/D2).
        Set<Long> reusedOptionIds = reuseBySpec.values().stream().map(ProductListingOption::getId)
                .collect(Collectors.toSet());
        for (ProductListingOption leftover : existingOptions) {
            if (!reusedOptionIds.contains(leftover.getId()) && Boolean.TRUE.equals(leftover.getActive())) {
                productListingOptionRepository.save(leftover.toBuilder().active(false).build());
            }
        }
        // Flush so the reused seam reads the options/BOM we just wrote.
        productListingRepository.flush();
        // FEATURE_2612_13 / D82: an ACTUAL master computes and sends the imported options right away; a reused option keeps its pause.
        newChannelOptionStock.after(baseline, reusedOptionIds);

        // --- 5) 자동생성(썸네일·상세·판매가)은 이 트랜잭션이 커밋된 뒤 importListing 이 돌린다 — 사진 없는
        //        물품이 셀까지 되돌리면 안 되기 때문이다. generated/assetsGenerated 도 거기서 채운다.
        return new ImportAndRead(ChannelAddResponse.builder()
                .productListingId(cell.getId())
                .status(cell.getStatus().name())
                .categoryWarning(categoryWarning(matched, platform, fetched.categoryCode()))
                .build(), fetched);
    }

    /**
     * FEATURE_2611_11: put the market values on the committed listing. Outside the import transaction like the
     * generation — a failed photo copy or save must not undo the listing. A failure leaves the old behaviour (automatic
     * values); [「마켓 기준으로 맞추기」] can take them later.
     */
    private void applyMarketValues(Long listingId, ImportedProduct fetched) {
        try {
            listingMarketSyncService.applyImported(listingId, fetched);
        } catch (Exception e) {
            log.warn("Market values were not applied to the imported cell {}: {}", listingId, e.getMessage());
        }
    }

    /**
     * FEATURE_2611_27 / R5: store the attributes · notices, tags and shipping the market sends from the cell's own
     * values, and their 「마켓 값 사용」 flags. Outside the import transaction like {@link #applyMarketValues} — a failure
     * leaves every flag off (the master values) and keeps the listing.
     */
    private void applyMarketValueGroups(Long listingId, ImportedProduct fetched) {
        try {
            listingMarketValueService.applyImported(listingId, fetched);
        } catch (Exception e) {
            log.warn("Market value groups were not stored on the imported cell {}: {}", listingId, e.getMessage());
        }
    }

    /**
     * FEATURE_2610_24 / D64: the LotteON notice values read on this import fill only what the master is missing (the
     * Coupang group and items when the group is empty or the same, the LotteON-only keys of the master's own LotteON
     * item group). LotteON's notice is product-level, so one option's map is the product's (every option carries the
     * same map, D58). Nothing else on the master moves and no other listing is marked pending (⑥).
     */
    private void fillMasterNotices(MasterProduct master, ImportedProduct fetched) {
        Map<String, String> imported = fetched.options().stream()
                .map(ImportedProduct.Option::notices)
                .filter(n -> !n.isEmpty())
                .findFirst().orElse(Map.of());
        LotteonNoticeConverter.Filled filled = LotteonNoticeConverter.fillMissing(
                master.getCategoryNoticeGroup(), master.getCategoryNotices(),
                new LotteonNoticeConverter.Imported(fetched.noticeGroup(), imported));
        if (filled.changed()) {
            masterProductRepository.save(master.toBuilder()
                    .categoryNoticeGroup(filled.group())
                    .categoryNotices(filled.notices())
                    .build());
        }
    }

    /** What {@link #importAndRead} returns: the import response and the product read from the market. */
    public record ImportAndRead(ChannelAddResponse response, ImportedProduct fetched) {
    }

    /**
     * 셀 자동생성. 트랜잭션 밖에서 부른다 — 셀·옵션·BOM 은 이미 커밋됐고 여기서 실패해도 되돌리지 않는다.
     *
     * <p>🔴 사진이 하나도 매핑되지 않았으면 {@code ProductImageLoader} 가 400 을 던진다. 그때 셀까지 사라지면
     * "쿠팡 ID 를 넣었는데 아무것도 안 생긴다" 가 된다 — 사진은 나중에 채우고 [재생성] 하면 된다.</p>
     *
     * <p>⚠️ 엔티티가 아니라 <b>id</b> 를 넘긴다. 여기는 트랜잭션 밖이라 직접 조회한 엔티티는 곧바로 분리(detached)
     * 되고, 자동생성이 자기 트랜잭션 안에서 {@code cell.getMasterProduct()}·{@code cell.getSeller()} 를 따라갈 때
     * 터진다({@code open-in-view=false}). {@code regenerate(Long)} 은 자기 트랜잭션 안에서 셀을 다시 조회한다.</p>
     *
     * <p>⚠️ {@code regenerateAssets} 안의 {@code recalculateOptionPrices} 는 MANUAL_OVERRIDE 옵션을 모두
     * 건너뛴다 — 가져온 마켓 이름·가격(D12/D13)이 이 호출에도 그대로 살아남는 이유다.</p>
     */
    private boolean generateAssets(Long listingId) {
        try {
            listingAssetService.regenerate(listingId);
            return true;
        } catch (IllegalArgumentException e) {
            // 사진 없음 등 입력 문제 — 예상된 경로.
            // ⚠️ 이미지 네트워크·읽기 실패도 같은 예외로 감싸여 들어온다(ProductImageLoader). 원인은 메시지에 남는다.
            log.warn("Asset generation skipped for the imported cell {}: {}", listingId, e.getMessage());
            return false;
        } catch (Exception e) {
            // 그 외 = 우리 버그. 삼키되 눈에 띄게 남긴다(둘을 한 catch 로 합치면 운영에서 구분할 방법이 사라진다).
            log.error("Asset generation failed unexpectedly for the imported cell {}", listingId, e);
            return false;
        }
    }

    // ------------------------------------------------------------------ validation

    /**
     * 미리보기·커밋 공통 검증(Step 2 의 1~6). 마켓 조회 <b>전에</b> 끝나는 것들만 여기 있다 — 사용자가 수량을
     * 다 채운 뒤에 실패하면 안 되기 때문에 커밋도 같은 순서로 다시 돈다.
     */
    private ImportContext validate(Long masterProductId, Long sellerId, Platform platform, String platformProductId) {
        MarketProductAccess.requireSupported(platform);

        MasterProduct master = masterProductRepository.findScopedById(masterProductId)
                .orElseThrow(() -> new ResourceNotFoundException("MasterProduct", masterProductId));
        if (Boolean.FALSE.equals(master.getActive())) {
            throw new IllegalArgumentException("비활성 마스터");
        }
        List<MasterProductComponent> components =
                masterProductComponentRepository.findByMasterProductId(masterProductId);
        if (components.isEmpty()) {
            throw new IllegalArgumentException("구성상품 없는 마스터");
        }

        // 🔴 Same guard as ChannelAddServiceImpl — without it the category judgement below NPEs.
        if (master.getCategory() == null) {
            throw new IllegalArgumentException("표준 카테고리 미설정");
        }
        // 🔴 The FORWARD lookup (the master's own platform category, FEATURE_2610_12 / D41, else
        // master.category → CategoryMapping(platform) → PlatformCategory) is what the payload and the price
        // engine actually use, and it is a different lookup from the D14 reverse one.
        // Importing without it would still "succeed" (recalculateOptionPrices skips MANUAL_OVERRIDE options, so
        // PriceCalculator is never called) and then blow up later on margin display / [재생성] / [수정 요청].
        // Block the quietly-broken cell here instead. Reverse mismatch (D14) only warns; a missing forward
        // mapping blocks — do not merge the two.
        if (!categoryMappingRepository.existsByCategoryIdAndPlatform(master.getCategory().getId(), platform)
                && !masterPlatformCategoryRepository.existsByMasterProductIdAndPlatform(masterProductId, platform)) {
            throw new IllegalArgumentException(platform + " 카테고리 매핑 미설정");
        }

        // Keyed by (seller, platform) — this feature has no cell yet to read them from. (UX D47: shared rule)
        MarketProductAccess.SellerAccount sellerAccount = MarketProductAccess.requireActiveAccount(
                sellerId, platform, sellerRepository, marketplaceAccountRepository);

        // 🔴 2609_22/D18 부분 번복(온보딩, 2026-09-19): 편입 경로에서 "계정당 상품페이지 1개" 가드를 없앤다.
        // 같은 물건을 쿠팡 페이지 여러 개로 파는 것은 정상 판매 방식이고(실측 139건), 편입은 "쿠팡에 이미
        // 있는 것을 우리 쪽에 비추는" 일이라 현실이 여럿이면 여럿인 것이 맞다.
        // ⚠️ 신규 등록(ChannelAddServiceImpl)의 같은 가드는 그대로 둔다 — 거기서 두 번 만드는 것은
        // 쿠팡에 중복 상품을 만드는 일이라 의미가 정반대다.
        // 대신 아래 "한 쿠팡 상품 = 한 셀" 가드는 유지한다(같은 상품을 두 번 편입하면 연결이 중복된다).
        // 2609_63/D5: 그 셀이 아직 <b>마스터에 붙어 있으면</b> 예전처럼 막고, 연결이 끊긴 셀이면 그 행을 재사용한다.
        ProductListing existing = productListingRepository.findByPlatformProductId(platformProductId).orElse(null);
        DetachedCellPolicy.requireReusable(existing, platform, sellerId);
        return new ImportContext(master, sellerAccount.seller(), sellerAccount.account(), components, existing);
    }

    /** 마켓 조회 1회 + 응답 자체에 대한 검증(Step 2 의 7~8) — 규칙은 {@link MarketProductAccess#fetchPriced}. */
    private ImportedProduct fetchProduct(ImportContext ctx, String platformProductId) {
        return MarketProductAccess.fetchPriced(
                resolver.resolve(ctx.account().getPlatform()), platformProductId, ctx.account());
    }

    /**
     * 재사용 셀의 기존 옵션 행을 spec 에 붙인다(2609_63/D6). 매칭 축은 {@link #matchOptions} 와 같다:
     * {@code vendorItemId} → 옵션명.
     *
     * <p>🔁 2609_79 / UX D70: 복제본이던 {@code MasterFromChannelServiceImpl#matchExistingOptions} 는 저장 경로와
     * 함께 없어졌다 — 이 규칙은 여기 한 곳이다.</p>
     *
     * <p>⚠️ 같은 이름이 둘 이상이면 첫 행만 후보가 된다 — 나머지는 호출부의 잔여 처리로 비활성된다.</p>
     *
     * <p>⚠️ <b>이름 폴백은 빗나갈 수 있다</b> — 채널 옵션명은 사용자가 바꿀 수 있어(MANUAL_OVERRIDE) 마켓 이름과
     * 다를 수 있다. {@code vendorItemId} 가 있는 옵션은 1순위 키로 잡히므로 영향은 <b>미승인 옵션</b>뿐이고,
     * 그때는 새 행이 생긴다(옛 행은 비활성). 주문·정산은 마켓 옵션 ID 로 붙어 끊기지 않고 가격이력만 옛 행에
     * 남는다 — 허용 범위다. 🔴 이걸 고치려고 이름 정규화·유사도 매칭을 새로 만들지 말 것.</p>
     */
    private Map<ListingImportRequest.OptionSpec, ProductListingOption> matchExistingOptions(
            List<ListingImportRequest.OptionSpec> specs,
            Map<ListingImportRequest.OptionSpec, ImportedProduct.Option> pairs,
            List<ProductListingOption> existingOptions) {

        Map<String, ProductListingOption> byPlatformOptionId = new HashMap<>();   // vendorItemId → row
        Map<String, ProductListingOption> byName = new LinkedHashMap<>();         // optionName  → row
        for (ProductListingOption existingOption : existingOptions) {
            if (existingOption.getPlatformOptionId() != null) {
                byPlatformOptionId.putIfAbsent(existingOption.getPlatformOptionId(), existingOption);
            }
            byName.putIfAbsent(existingOption.getOptionName(), existingOption);   // 첫 행 우선
        }

        // ⚠️ 한 기존 행이 두 spec 에 매칭될 일은 없다 — matchOptions 가 spec↔마켓 옵션을 이미 1:1 로 확정했다.
        Map<ListingImportRequest.OptionSpec, ProductListingOption> reuseBySpec = new LinkedHashMap<>();
        for (ListingImportRequest.OptionSpec spec : specs) {
            ImportedProduct.Option market = pairs.get(spec);
            ProductListingOption reusable = market.vendorItemId() == null ? null
                    : byPlatformOptionId.get(market.vendorItemId());
            if (reusable == null) {
                reusable = byName.get(market.itemName());
            }
            if (reusable != null) {
                reuseBySpec.put(spec, reusable);
            }
        }
        return reuseBySpec;
    }

    /**
     * 요청 옵션 집합 == 마켓 옵션 집합. 매칭 키는 {@code vendorItemId}, 없으면(미승인) {@code itemName}.
     *
     * <p>⚠️ id 없는 옵션끼리 이름이 겹치면 400 이다 — 임의로 첫 번째에 붙이면 구성이 통째로 뒤바뀐다.</p>
     */
    private Map<ListingImportRequest.OptionSpec, ImportedProduct.Option> matchOptions(
            List<ListingImportRequest.OptionSpec> specs, List<ImportedProduct.Option> marketOptions) {

        Map<String, ImportedProduct.Option> byVendorItemId = new HashMap<>();
        Map<String, ImportedProduct.Option> byName = new HashMap<>();
        Set<String> ambiguousNames = new HashSet<>();
        for (ImportedProduct.Option option : marketOptions) {
            if (option.vendorItemId() != null) {
                byVendorItemId.put(option.vendorItemId(), option);
            }
            if (option.itemName() != null && byName.put(option.itemName(), option) != null) {
                ambiguousNames.add(option.itemName());
            }
        }
        // The prompt's rule, checked up front: two not-yet-approved options sharing a name are unresolvable.
        for (ImportedProduct.Option option : marketOptions) {
            if (option.vendorItemId() == null && ambiguousNames.contains(option.itemName())) {
                throw new IllegalArgumentException("옵션명이 중복되어 식별할 수 없습니다: " + option.itemName());
            }
        }

        Map<ListingImportRequest.OptionSpec, ImportedProduct.Option> pairs = new LinkedHashMap<>();
        Set<ImportedProduct.Option> used = new HashSet<>();
        for (ListingImportRequest.OptionSpec spec : specs) {
            ImportedProduct.Option market;
            if (spec.getVendorItemId() != null) {
                market = byVendorItemId.get(spec.getVendorItemId());
            } else {
                if (ambiguousNames.contains(spec.getItemName())) {
                    throw new IllegalArgumentException("옵션명이 중복되어 식별할 수 없습니다: " + spec.getItemName());
                }
                market = byName.get(spec.getItemName());
            }
            if (market == null || !used.add(market)) {
                throw new IllegalArgumentException("쿠팡 옵션이 변경되었습니다 — 다시 조회하세요");
            }
            pairs.put(spec, market);
        }
        if (used.size() != marketOptions.size()) {
            throw new IllegalArgumentException("쿠팡 옵션이 변경되었습니다 — 다시 조회하세요");
        }
        return pairs;
    }

    /** D9: 옵션은 마스터 구성품을 <b>전부</b> 포함하고 모든 수량이 1 이상이어야 한다. */
    private void assertCoversComponents(ListingImportRequest.OptionSpec spec, Set<Long> componentIds) {
        Map<Long, Integer> vector = new LinkedHashMap<>();
        for (ListingImportRequest.Component component : spec.getComponents()) {
            vector.put(component.getProductId(), component.getQuantity());
        }
        List<Long> missing = componentIds.stream().filter(id -> !vector.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(
                    "옵션 '" + spec.getItemName() + "' 에 빠진 구성상품이 있습니다: " + missing);
        }
        List<Long> unknown = vector.keySet().stream().filter(id -> !componentIds.contains(id)).toList();
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException(
                    "옵션 '" + spec.getItemName() + "' 에 마스터에 없는 구성상품이 있습니다: " + unknown);
        }
        for (Map.Entry<Long, Integer> entry : vector.entrySet()) {
            if (entry.getValue() == null || entry.getValue() < 1) {
                throw new IllegalArgumentException("옵션 '" + spec.getItemName()
                        + "' 의 수량은 1 이상이어야 합니다: 구성상품 " + entry.getKey());
            }
        }
    }

    // ------------------------------------------------------------------ master options (D10 / D11)

    /**
     * D10: 입력된 구성이 기존 마스터 옵션의 BOM 과 <b>완전히 같으면</b> 그 옵션을 쓰고, 아니면 새로 만든다.
     * "연결이냐 신규냐"를 사용자가 고르지 않고 구성이 결정한다.
     *
     * <p>🔁 2609_79 / UX D80: 구성이 같은 마스터 옵션이 둘 이상이면 <b>이름까지 같은 것</b>을 먼저 쓴다
     * ({@code spec.masterOptionName}). 그래야 「새 마스터」 의 마켓 옵션이 같은 이름의 마스터 옵션에 하나씩
     * 붙는다. 다른 채널의 같은 이름·수량 옵션은 같은 마스터 옵션 하나에 붙고, 채널 옵션명은 채널마다 남는다
     * (셀 옵션명 = 마켓 itemName, MANUAL_OVERRIDE).</p>
     */
    private MasterProductOption resolveMasterOption(MasterProduct master,
                                                    ListingImportRequest.OptionSpec spec,
                                                    List<KnownOption> known,
                                                    Map<Long, Product> componentProducts) {
        Map<Long, Integer> vector = spec.getComponents().stream().collect(Collectors.toMap(
                ListingImportRequest.Component::getProductId,
                ListingImportRequest.Component::getQuantity,
                (first, dup) -> dup, LinkedHashMap::new));
        // UX D80: same composition AND same name first — the name decides between equal-quantity options.
        for (KnownOption candidate : known) {
            if (candidate.vector().equals(vector)
                    && candidate.option().getName().equals(spec.getMasterOptionName())) {
                return candidate.option();
            }
        }
        for (KnownOption candidate : known) {
            if (candidate.vector().equals(vector)) {
                return candidate.option();      // reuse; two cell options may legitimately share one master option
            }
        }
        // Names are unique within a master (existing invariant) — a same-named option with a DIFFERENT
        // composition means the user must rename it, so refuse rather than break that invariant.
        boolean nameTaken = known.stream().anyMatch(k -> k.option().getName().equals(spec.getMasterOptionName()));
        if (nameTaken) {
            throw new IllegalArgumentException("마스터 옵션명 중복: " + spec.getMasterOptionName());
        }

        MasterProductOption created = masterProductOptionRepository.save(MasterProductOption.builder()
                .masterProduct(master)
                .name(spec.getMasterOptionName())           // D11: defaults to the market's itemName
                .build());
        for (Map.Entry<Long, Integer> entry : vector.entrySet()) {
            masterProductOptionItemRepository.save(MasterProductOptionItem.builder()
                    .option(created)
                    .product(componentProducts.get(entry.getKey()))
                    .quantity(entry.getValue())
                    .build());
        }
        // Intended: a new master option is propagated to the master's other cells (inactive there).
        masterOptionChannelSync.onOptionCreated(master.getId(), created);
        // Visible to the remaining specs of this same request (two options may share one new composition).
        known.add(new KnownOption(created, vector));
        return created;
    }

    /** 마스터 옵션 + 그 BOM 벡터를 한 번에 읽어 둔다(옵션마다 재조회하지 않는다). */
    private List<KnownOption> loadMasterOptions(Long masterProductId) {
        List<MasterProductOption> options = masterProductOptionRepository.findByMasterProductId(masterProductId);
        List<Long> optionIds = options.stream().map(MasterProductOption::getId).toList();
        Map<Long, List<MasterProductOptionItem>> itemsByOption = optionIds.isEmpty() ? Map.of()
                : masterProductOptionItemRepository.findByOptionIdIn(optionIds).stream()
                        .collect(Collectors.groupingBy(it -> it.getOption().getId()));
        List<KnownOption> known = new ArrayList<>();
        for (MasterProductOption option : options) {
            Map<Long, Integer> vector = new LinkedHashMap<>();
            for (MasterProductOptionItem item : itemsByOption.getOrDefault(option.getId(), List.of())) {
                vector.put(item.getProduct().getId(), item.getQuantity());
            }
            known.add(new KnownOption(option, vector));
        }
        return known;
    }

    // ------------------------------------------------------------------ helpers

    /**
     * D14 verdict = <b>is the market's actual category the one we will send from now on</b> (Coupang · 11st · LotteON
     * alike, FEATURE_2611_12 · FEATURE_2610_24 / D51). A failed reverse lookup and a reverse lookup that lands on another category are both
     * {@code false} (the user sees the same result).
     *
     * <p>Neither blocks — the register / update payload is built from the master category anyway, so the fallback is
     * the current behaviour.</p>
     */
    private boolean categoryMatches(MasterProduct master, Platform platform, String marketCategoryCode) {
        if (marketCategoryCode == null || marketCategoryCode.isBlank()) {
            return false;
        }
        return platformCategoryRepository.findByPlatformAndCode(platform, marketCategoryCode)
                .flatMap(pc -> categoryMappingRepository.findByPlatformCategoryId(pc.getId()))
                .map(cm -> cm.getCategory().getId().equals(master.getCategory().getId()))
                .orElse(false);
    }

    /**
     * 2609_45/D11: 그 마켓 카테고리가 수수료를 갖고 있는가. 없으면(미시드 포함) 셀은 자기 카테고리를 유지하지
     * 못하고 마스터로 폴백한다 — 수수료를 모르면 판매가 역산이 400 이기 때문이다
     * ({@code MasterChannelConfigServiceImpl.resolveChannelCategory} 와 같은 판단).
     */
    private boolean hasCommission(Platform platform, String marketCategoryCode) {
        if (marketCategoryCode == null || marketCategoryCode.isBlank()) {
            return false;
        }
        return platformCategoryRepository.findByPlatformAndCode(platform, marketCategoryCode)
                .map(pc -> pc.getCommissionRate() != null)
                .orElse(false);
    }

    /**
     * 2609_45/D15 재정의 — <b>문구는 그대로, 조건만 바뀐다</b>(문구는 사용자 지정이라 손대지 말 것).
     *
     * <p>역조회 실패·불일치 자체는 더 이상 경고가 아니다(그 셀은 자기 카테고리를 유지하므로 어긋날 것이
     * 없다). 경고는 <b>수수료가 없어 마스터 카테고리로 폴백한 경우</b>에만 — 그때만 마진 오차가 실제로
     * 생긴다.</p>
     */
    private String categoryWarning(boolean matched, Platform platform, String marketCategoryCode) {
        if (matched || hasCommission(platform, marketCategoryCode)) {
            return null;
        }
        return CATEGORY_WARNING;
    }

    /** 빈 맵은 "override 없음"(null)으로 저장한다 — 빈 맵을 남기면 컨버터가 {@code {}} 를 적어 둔다. */
    private static Map<String, String> emptyToNull(Map<String, String> values) {
        return values == null || values.isEmpty() ? null : new LinkedHashMap<>(values);
    }

    /**
     * D17: 채널 태그 = 마켓 태그 − 마스터 태그. {@code TagMergeService} 가 채널 → 마스터 순으로 합치므로,
     * 합친 결과가 다시 마켓의 원본 집합과 같아진다(순서는 보존되지 않는다 — 수용).
     */
    private List<String> channelTags(MasterProduct master, List<String> marketTags) {
        Set<String> masterTags = master.getTags() == null ? Set.of() : new HashSet<>(master.getTags());
        List<String> channelTags = new ArrayList<>();
        for (String tag : marketTags) {
            if (!masterTags.contains(tag) && !channelTags.contains(tag)) {
                channelTags.add(tag);
            }
        }
        return channelTags;
    }

    /**
     * 미리보기 구성 줄. ⚠️ {@code component.getProduct()} 는 LAZY 프록시라 브랜드·이름을 직접 읽으면 줄마다
     * 쿼리가 나간다 → id 만 뽑아 한 번에 로드한다({@code MasterProductServiceImpl} 과 같은 함정).
     */
    private List<ListingImportPreviewResponse.Component> previewComponents(List<MasterProductComponent> components) {
        List<Long> productIds = components.stream().map(c -> c.getProduct().getId()).toList();
        Map<Long, Product> productsById = productRepository.findAllById(productIds).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));
        List<ListingImportPreviewResponse.Component> rows = new ArrayList<>();
        for (Long productId : productIds) {
            Product product = productsById.get(productId);
            rows.add(ListingImportPreviewResponse.Component.builder()
                    .productId(productId)
                    .brand(product == null ? null : product.getBrand())
                    .productName(product == null ? null : product.getProductName())
                    .build());
        }
        return rows;
    }

    /** 미리보기·커밋이 공유하는 검증 결과. */
    private record ImportContext(MasterProduct master, Seller seller, MarketplaceAccount account,
                                 List<MasterProductComponent> components,
                                 /* 2609_63/D5: 연결이 끊긴 채 남아 있는 같은 마켓 상품의 셀(재사용 대상). 없으면 null. */
                                 ProductListing existing) {
    }

    /** 마스터 옵션 + 그 BOM 벡터(D10 비교 대상). 이번 요청에서 새로 만든 옵션도 여기에 쌓인다. */
    private record KnownOption(MasterProductOption option, Map<Long, Integer> vector) {
    }
}
