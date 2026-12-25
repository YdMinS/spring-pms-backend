package com.pms.service;

import com.pms.domain.CollageLayout;
import com.pms.domain.DetailTemplate;
import com.pms.domain.GeneratedContentSource;
import com.pms.domain.GeneratedProductData;
import com.pms.domain.ImageOp;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.Platform;
import com.pms.domain.PriceChangeReason;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.TemplateField;
import com.pms.domain.ThumbnailTemplate;
import com.pms.dto.response.DetailPreviewResponse;
import com.pms.dto.response.DetailTemplateResponse;
import com.pms.dto.response.GeneratedProductResponse;
import com.pms.exception.ResourceNotFoundException;
import com.pms.domain.MasterImageZoneAssignment;
import com.pms.repository.DetailTemplateRepository;
import com.pms.repository.GeneratedProductDataRepository;
import com.pms.repository.ListingMarketImageRepository;
import com.pms.repository.MasterImageZoneAssignmentRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.service.collage.CollageThumbnailRenderer;
import com.pms.service.collage.ThumbnailCollageResolver;
import com.pms.service.listing.CellBomResolver;
import com.pms.service.listing.ListingChannel;
import com.pms.service.listing.ListingChannelResolver;
import com.pms.service.price.PriceHistoryRecorder;
import com.pms.service.listing.ListingStockPolicy;
import com.pms.service.listing.shipping.CoupangShippingConfigResolver;
import com.pms.service.listing.shipping.ElevenstShippingKeys;
import com.pms.service.listing.shipping.ElevenstShippingResolver;
import com.pms.service.listing.shipping.EsmShippingPolicies;
import com.pms.service.listing.shipping.EsmShippingResolver;
import com.pms.service.listing.shipping.LotteonShippingPolicies;
import com.pms.service.listing.shipping.LotteonShippingResolver;
import com.pms.service.listing.shipping.ShippingOverrideKeys;
import com.pms.dto.response.ShippingConfigResponse;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Auto-generates a channel cell's assets (FEATURE_2608_06 / 3b-2). See {@link ListingAssetService}.
 *
 * <p>Thumbnail input rules (mirroring FEATURE_2608_05 generation): a collage resolved for the cell
 * ({@link ThumbnailCollageResolver}, FEATURE_2610_21) replaces the photo; otherwise the base photo is the
 * template's image group photo (FEATURE_2610_33) ?? the master cover photo ?? {@code master.sourceImageUrl}
 * override ?? the cell's first BOM product image; each text field is
 * {@code master.fieldValues[key] (non-blank) ?? registered-product info ?? template default}. The
 * template is the channel's assigned template ?? the tenant default ({@link ChannelTemplateResolver}).
 * Prices come from {@link PriceCalculator} (per option). The detail HTML is produced by the
 * {@link DetailContentGenerator} seam (stub in 3b-2).</p>
 *
 * <p>⚠️ Reuse-only: options/BOM composition and PurchaseList are untouched — only the option
 * {@code sellingPrice} is written back, and options whose {@code priceSource} is
 * {@code MANUAL_OVERRIDE} are excluded from that write (2609_19/D2). {@link ThumbnailRenderer} /
 * {@link ImageStorageService} / {@link ProductImageLoader} are reused as-is.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ListingAssetServiceImpl implements ListingAssetService {

    private static final String STORAGE_CATEGORY = "thumbnails";

    private final ProductListingRepository productListingRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    /** 셀 옵션의 구성품은 마스터를 타고 얻는다(2609_71). */
    private final CellBomResolver cellBomResolver;
    private final MasterProductOptionRepository masterProductOptionRepository;
    private final MasterImageZoneAssignmentRepository masterImageZoneAssignmentRepository;
    private final GeneratedProductDataRepository generatedProductDataRepository;
    /** FEATURE_2611_11 / D22: the market photos a replaced thumbnail may share its storage object with. */
    private final ListingMarketImageRepository marketImageRepository;
    private final DetailTemplateRepository detailTemplateRepository;
    private final ChannelTemplateResolver channelTemplateResolver;
    private final ProductImageUrlResolver productImageUrlResolver;
    private final ThumbnailRenderer thumbnailRenderer;
    /** Product-photo preset of the thumbnail template (2609_81). */
    private final ThumbnailPresetResolver thumbnailPresetResolver;
    private final ImageProcessor imageProcessor;
    private final ImageDecodeSupport imageDecodeSupport;
    private final ProductImageLoader productImageLoader;
    private final ImageStorageService imageStorageService;
    private final ImageValidator imageValidator;
    private final PriceCalculator priceCalculator;
    private final DetailContentGenerator detailContentGenerator;
    private final com.pms.service.listing.TagMergeService tagMergeService;
    private final CoupangShippingConfigResolver shippingConfigResolver;
    private final ElevenstShippingResolver elevenstShippingResolver;
    private final EsmShippingResolver esmShippingResolver;
    private final EsmShippingPolicies esmShippingPolicies;
    private final LotteonShippingResolver lotteonShippingResolver;
    private final LotteonShippingPolicies lotteonShippingPolicies;
    private final PriceHistoryRecorder priceHistoryRecorder;
    /** Collage replacing the single photo when one resolves for the cell (FEATURE_2610_21 D8 · D37). */
    private final ThumbnailCollageResolver thumbnailCollageResolver;
    private final CollageThumbnailRenderer collageThumbnailRenderer;

    /**
     * 77: resolves the channel adapter that owns the {@code shippingReady} judgement.
     *
     * <p>⚠️ {@code @Lazy} breaks a constructor cycle: the resolver collects every {@link
     * com.pms.service.listing.ListingChannel} → CoupangListingAdapter → MasterProductService →
     * MasterPropagationService → back to this bean. Field injection (the {@code ChannelAddServiceImpl.self}
     * pattern) keeps the cycle resolvable.</p>
     */
    @Autowired
    @Lazy
    private ListingChannelResolver listingChannelResolver;

    // ---------------------------------------------------------------- endpoints

    @Override
    @Transactional
    public GeneratedProductResponse regenerate(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);
        GeneratedProductData data = regenerateAssets(cell);
        return toResponse(cell, data);
    }

    @Override
    public GeneratedProductResponse getGenerated(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);      // 셀이 없으면 여기서 404 — 그대로 둔다
        // 2609_47/D3: 자동생성물이 없는 셀도 자기 값(태그·판매가·재고·배송·등록 가능 여부)은 돌려준다.
        // toResponse 는 33 부터 null 데이터를 허용한다 — 404 는 그 앞을 막고 있었을 뿐이다.
        return toResponse(cell, generatedProductDataRepository.findByProductListingId(listingId).orElse(null));
    }

    @Override
    public DetailPreviewResponse previewDetail(Long listingId, Long templateId) {
        ProductListing cell = requireScopedCell(listingId);
        // Non-persistent AUTO preview from the current master (ignores any override — for comparison).
        // 2609_20/D4: templateId picks a different template than the one resolved for this cell.
        String html = templateId == null
                ? detailContentGenerator.generate(cell)
                : detailContentGenerator.generate(cell, requireScopedTemplate(templateId));
        return DetailPreviewResponse.builder().html(html).build();
    }

    /**
     * Pin a detail template to this cell and regenerate (2609_20/D5·D6·D7).
     *
     * <p>⚠️ D7 — dropping a MANUAL_OVERRIDE (or MARKET) detail HTML is an exception <b>of this method only</b>: picking a
     * template must produce what the preview showed. {@code regenerateAssets}' own override guard is
     * unchanged (D9), so every other regeneration path still preserves a hand-edited detail HTML.</p>
     */
    @Override
    @Transactional
    public GeneratedProductResponse updateDetailTemplate(Long listingId, Long templateId) {
        ProductListing cell = requireScopedCell(listingId);
        // A not-yet-generated cell is a 404 — same policy as clearDetailHtml/overrideThumbnail. Without this
        // guard regenerateAssets would render the thumbnail from scratch (resolveBaseImage) and blow up with
        // a 500 when the cell has no source image.
        generatedProductDataRepository.findByProductListingId(listingId)
                .orElseThrow(() -> new ResourceNotFoundException("GeneratedProductData", listingId));
        // D6: null clears the cell override (back to account ?? tenant default).
        DetailTemplate template = templateId == null ? null : requireScopedTemplate(templateId);
        ProductListing updated = productListingRepository.save(
                cell.toBuilder().detailTemplate(template).build());
        // Thumbnail + option prices are refreshed too; the override guard inside is untouched (D9).
        GeneratedProductData data = regenerateAssets(updated);
        // D7: only here do we drop a hand-edited (or market, FEATURE_2611_11 / D23) detail HTML — the preview and the
        // saved result must match.
        if (preserved(data.getSource())) {
            data = generatedProductDataRepository.save(data.toBuilder()
                    .detailHtml(detailContentGenerator.generate(updated))
                    .source(GeneratedContentSource.AUTO)
                    .generatedAt(LocalDateTime.now())
                    .build());
        }
        return toResponse(updated, data);
    }

    @Override
    @Transactional(readOnly = true)
    public DetailTemplateResponse resolveDetailTemplate(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);            // ResourceNotFoundException(404) if absent/cross-tenant
        DetailTemplate t = channelTemplateResolver.resolveDetail(cell); // account-assigned ?? tenant default
        // Inline builder (6 fields) — no shared mapper (a separate util would be over-engineering here).
        return DetailTemplateResponse.builder()
                .id(t.getId()).name(t.getName()).blocks(t.getBlocks())
                .active(t.getActive()).isDefault(t.getIsDefault())
                .build();
    }

    @Override
    @Transactional
    public GeneratedProductResponse overrideDetailHtml(Long listingId, String html) {
        ProductListing cell = requireScopedCell(listingId);
        GeneratedProductData existing = generatedProductDataRepository
                .findByProductListingId(listingId).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        GeneratedProductData toSave = existing != null
                ? existing.toBuilder()
                        .detailHtml(html).source(GeneratedContentSource.MANUAL_OVERRIDE).generatedAt(now).build()
                : GeneratedProductData.builder()
                        .productListing(cell)
                        .detailHtml(html).source(GeneratedContentSource.MANUAL_OVERRIDE)
                        .thumbnailSource(GeneratedContentSource.AUTO).generatedAt(now).build();
        return toResponse(cell, generatedProductDataRepository.save(toSave));
    }

    @Override
    @Transactional
    public GeneratedProductResponse updateFieldValues(Long listingId, Map<String, String> fieldValues) {
        ProductListing cell = requireScopedCell(listingId);
        // Persist the channel override, then regenerate so the thumbnail + option prices reflect it. The
        // detail HTML keeps its Step 2-2 override guard (a MANUAL_OVERRIDE cell preserves its edited HTML).
        // An empty map is stored as-is (override cleared); blank values are naturally skipped at render time.
        ProductListing updated = productListingRepository.save(cell.toBuilder().fieldValues(fieldValues).build());
        GeneratedProductData data = regenerateAssets(updated);
        return toResponse(updated, data);
    }

    @Override
    @Transactional
    public GeneratedProductResponse updateTags(Long listingId, List<String> tags) {
        ProductListing cell = requireScopedCell(listingId);
        // Persist deduped raw channel tags (empty clears). No regenerate/push here — the merged snapshot is
        // recorded at push time. The response reuses the generated view (asset fields null if not generated).
        ProductListing updated = productListingRepository.save(
                cell.toBuilder().tags(tagMergeService.dedup(tags)).build());
        GeneratedProductData data = generatedProductDataRepository.findByProductListingId(listingId).orElse(null);
        return toResponse(updated, data);
    }

    @Override
    @Transactional
    public void updateDisplayName(Long listingId, String name) {
        ProductListing cell = requireScopedCell(listingId);
        // Internal-only rename: name is not a thumbnail/detail binding key, so no regenerateAssets here.
        productListingRepository.save(cell.toBuilder().name(name.trim()).build());
    }

    @Override
    @Transactional
    public void updateRegistrationName(Long listingId, String registrationName) {
        ProductListing cell = requireScopedCell(listingId);
        // FEATURE_2611_11 / D5: a typed name is stored for this listing; blank = back to the automatic name (null).
        // Like the display name, no regenerate — the 「등록상품명」 is not a thumbnail/detail binding.
        productListingRepository.save(cell.toBuilder()
                .registrationName(StringUtils.hasText(registrationName) ? registrationName.trim() : null)
                .build());
    }

    @Override
    @Transactional
    public GeneratedProductResponse updateShippingOverride(Long listingId, Map<String, String> override) {
        ProductListing cell = requireScopedCell(listingId);
        // Key whitelist only (register 72/73 is the final value guard); null/empty (after filter) clears it.
        // No regenerateAssets — shipping is not a thumbnail/detail binding, so nothing to re-render. An 11st, ESM or
        // LotteON cell's price does read shipping (D117 · 2610_26/D65 · 2610_24/D66): the controller re-prices it
        // after this commit (D123), not in here.
        // FEATURE_2610_13 / D104 · D106: the cell's platform decides the key set; 11st quantity tiers must chain.
        Map<String, String> filtered = ShippingOverrideKeys.filterListing(override, cell.getPlatform());
        ElevenstShippingKeys.validateTiers(filtered);
        // FEATURE_2610_26 / D66: an ESM cell sets place + bundle fee together; the policy is checked on ESM.
        if (cell.getPlatform() == Platform.ESM) {
            filtered = esmShippingPolicies.forListing(cell, filtered);
        }
        // FEATURE_2610_24 / D65: a LotteON cell that picks a shipping fee policy stores that policy's fee facts.
        if (cell.getPlatform() == Platform.LOTTEON) {
            filtered = lotteonShippingPolicies.forListing(cell, filtered);
        }
        ProductListing updated = productListingRepository.save(
                cell.toBuilder().shippingOverride(filtered).build());
        GeneratedProductData data = generatedProductDataRepository.findByProductListingId(listingId).orElse(null);
        return toResponse(updated, data);
    }

    @Override
    @Transactional(readOnly = true)
    public ShippingConfigResponse resolveInheritedShipping(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);
        // master ?? account (this cell's own override excluded) — placeholder baseline for the channel modal.
        return ShippingConfigResponse.from(shippingConfigResolver.resolveInherited(cell));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> resolveInheritedElevenstShipping(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);
        if (cell.getPlatform() != Platform.ELEVENST) {
            throw new IllegalArgumentException("11번가 판매상품이 아닙니다.");
        }
        // D104: master ?? channel default (this cell's own override excluded) — the 11st modal's placeholder.
        return elevenstShippingResolver.resolveInherited(cell);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> resolveInheritedEsmShipping(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);
        if (cell.getPlatform() != Platform.ESM) {
            throw new IllegalArgumentException("G마켓 · 옥션 판매상품이 아닙니다.");
        }
        // 2610_26/D36: the channel layer (no master layer) — the ESM modal's placeholder.
        return esmShippingResolver.resolveInherited(cell);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> resolveInheritedLotteonShipping(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);
        if (cell.getPlatform() != Platform.LOTTEON) {
            throw new IllegalArgumentException("롯데ON 판매상품이 아닙니다.");
        }
        // 2610_24/D42: the channel layer (no master layer) — the LotteON modal's placeholder.
        return lotteonShippingResolver.resolveInherited(cell);
    }

    @Override
    @Transactional
    public GeneratedProductResponse clearDetailHtml(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);
        GeneratedProductData existing = generatedProductDataRepository.findByProductListingId(listingId)
                .orElseThrow(() -> new ResourceNotFoundException("GeneratedProductData", listingId));
        // Back to AUTO: re-apply the generator output (thumbnail + prices are untouched here).
        GeneratedProductData toSave = existing.toBuilder()
                .detailHtml(detailContentGenerator.generate(cell))
                .source(GeneratedContentSource.AUTO)
                .generatedAt(LocalDateTime.now())
                .build();
        return toResponse(cell, generatedProductDataRepository.save(toSave));
    }

    @Override
    @Transactional
    public GeneratedProductResponse overrideThumbnail(Long listingId, MultipartFile file) {
        ProductListing cell = requireScopedCell(listingId);
        GeneratedProductData existing = generatedProductDataRepository.findByProductListingId(listingId)
                .orElseThrow(() -> new ResourceNotFoundException("GeneratedProductData", listingId));
        imageValidator.validate(file);

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw new IllegalArgumentException("업로드 파일을 읽을 수 없습니다", e);
        }
        String contentType = StringUtils.hasText(file.getContentType()) ? file.getContentType() : "image/jpeg";
        String url = imageStorageService.uploadBytes(
                bytes, STORAGE_CATEGORY,
                "listing_" + cell.getId() + "_" + System.currentTimeMillis() + ".jpg", contentType);

        String oldUrl = existing.getThumbnailUrl();
        GeneratedProductData saved = generatedProductDataRepository.save(existing.toBuilder()
                .thumbnailUrl(url)
                .thumbnailSource(GeneratedContentSource.MANUAL_OVERRIDE)
                .generatedAt(LocalDateTime.now())
                .build());
        // Best-effort drop the superseded storage object after a successful upsert (detail HTML untouched) — unless it
        // is a stored market photo (FEATURE_2611_11 / D22: the photo set stays and is still sent).
        if (oldUrl != null && !oldUrl.equals(url) && !isMarketPhoto(cell, oldUrl)) {
            bestEffortDeleteStorage(oldUrl);
        }
        return toResponse(cell, saved);
    }

    @Override
    @Transactional
    public GeneratedProductResponse clearThumbnail(Long listingId) {
        ProductListing cell = requireScopedCell(listingId);
        GeneratedProductData existing = generatedProductDataRepository.findByProductListingId(listingId)
                .orElseThrow(() -> new ResourceNotFoundException("GeneratedProductData", listingId));
        String oldUrl = existing.getThumbnailUrl();
        // Order matters: flip the source to AUTO and persist FIRST, so that regenerateAssets' own
        // findByProductListingId re-reads AUTO and re-renders the thumbnail (bypassing the override guard).
        // The AUTO render lives inside the regenerateAssets seam, so we cannot inline it like clearDetailHtml.
        generatedProductDataRepository.save(existing.toBuilder()
                .thumbnailSource(GeneratedContentSource.AUTO).build());
        GeneratedProductData data = regenerateAssets(cell);
        // Best-effort drop the superseded override image after the AUTO re-render produced a new url — a stored market
        // photo is kept (FEATURE_2611_11 / D7 · D22: [자동 생성으로 되돌리기] from a market thumbnail).
        if (oldUrl != null && !oldUrl.equals(data.getThumbnailUrl()) && !isMarketPhoto(cell, oldUrl)) {
            bestEffortDeleteStorage(oldUrl);
        }
        return toResponse(cell, data);
    }

    // ---------------------------------------------------------------- seam

    @Override
    @Transactional
    public GeneratedProductData regenerateAssets(ProductListing cell) {
        List<ProductListingOption> options = productListingOptionRepository.findByProductListingId(cell.getId());
        Product firstProduct = firstBomProduct(options);

        GeneratedProductData existing = generatedProductDataRepository
                .findByProductListingId(cell.getId()).orElse(null);

        // 1. Thumbnail — override guard (25): a MANUAL_OVERRIDE cell keeps its uploaded thumbnail and a MARKET cell its
        //    market photo (FEATURE_2611_11 / D6 · D7) — nothing is re-rendered or re-uploaded; otherwise (new / AUTO)
        //    the renderer produces it. This mirrors the detail-HTML guard below and is fully independent of it.
        boolean thumbOverride = existing != null && preserved(existing.getThumbnailSource());
        String thumbnailUrl;
        GeneratedContentSource thumbSource;
        Long templateId = existing != null ? existing.getTemplateId() : null;
        if (thumbOverride) {
            thumbnailUrl = existing.getThumbnailUrl();               // preserved, not re-rendered/uploaded
            thumbSource = existing.getThumbnailSource();
        } else {
            // FEATURE_2610_21 D8 · D37: a collage resolved for this cell (listing ?? seller ?? master stage)
            // replaces the single photo, the template image group and the master cover-photo mapping included
            // (FEATURE_2610_33 D4).
            Optional<ThumbnailCollageResolver.ResolvedCollage> collage = thumbnailCollageResolver.resolve(cell);
            // Channel template override (21): account's assigned thumbnail template ?? tenant default. Resolved
            // before the base photo — its image group is the first link of the chain (FEATURE_2610_33 D3).
            ThumbnailTemplate template = channelTemplateResolver.resolveThumbnail(cell);
            byte[] baseImage = collage.isPresent() ? null
                    : resolveBaseImage(cell.getMasterProduct(), firstProduct, template);
            Map<String, String> textBindings = buildTextBindings(template, cell);
            byte[] jpeg;
            if (collage.isPresent()) {
                jpeg = collageThumbnailRenderer.render(
                        template, textBindings, collage.get().layout(), collage.get().products());
            } else {
                // 2609_81: only the product photo is processed with the base layer's preset, in memory only
                // (no intermediate upload); a transparent photo is flattened onto white first (D21).
                // GRADIENT_AUTO then samples the processed photo.
                List<ImageOp> ops = thumbnailPresetResolver.productImageOps(template);
                byte[] productImage = ops.isEmpty() ? baseImage
                        : imageProcessor.process(imageDecodeSupport.flattenOnWhite(baseImage), ops);
                jpeg = thumbnailRenderer.render(template, textBindings, Map.of("productImage", productImage));
            }
            thumbnailUrl = imageStorageService.uploadBytes(
                    jpeg, STORAGE_CATEGORY,
                    "listing_" + cell.getId() + "_" + System.currentTimeMillis() + ".jpg", "image/jpeg");
            thumbSource = GeneratedContentSource.AUTO;
            templateId = template.getId();
        }

        // 2. Detail HTML — override guard: a MANUAL_OVERRIDE cell keeps its edited detailHtml and a MARKET cell the
        //    market's (FEATURE_2611_11 / D2) — thumbnail and option prices are still regenerated; otherwise (new / AUTO)
        //    the generator produces it.
        boolean override = existing != null && preserved(existing.getSource());
        String detailHtml = override ? existing.getDetailHtml() : detailContentGenerator.generate(cell);
        GeneratedContentSource source = override ? existing.getSource() : GeneratedContentSource.AUTO;

        // 3. Per-option selling price (margin reverse-calc) — the narrow seam shared with the option-edit
        //    re-sync (84). Same transaction, same result as the inline version it replaces.
        recalculateOptionPrices(cell);

        // 4. Upsert the assets row.
        return upsert(cell, existing, thumbnailUrl, thumbSource, detailHtml, templateId, source);
    }

    @Override
    @Transactional
    public void recalculateOptionPrices(ProductListing cell) {
        // 2609_22/D1: match each listing option to its master option by the FK (one query, outside the loop —
        // no N+1); a channel-only option (FK null) means "no master defaults" → the price engine falls back.
        Map<Long, MasterProductOption> masterOptionsById = masterOptionsById(cell);
        // 🔴 Price history hook ③ (PLAN 2609_28 D23). It sits INSIDE this seam and not inside
        // regenerateAssets on purpose: MasterProductServiceImpl calls this method directly, so a hook
        // placed one level up would miss every "master edited → channels repriced" change. Rows are
        // collected and written with ONE saveAll per price kind (an ESM cell's Auction rows are a second one,
        // FEATURE_2610_26 / D53 ③) — a propagation touches hundreds of options.
        List<PriceHistoryRecorder.SellingPriceChange> priceChanges = new ArrayList<>();
        // FEATURE_2610_26 / D53 ①: an ESM option also gets its Auction price, recorded as its own target type (③).
        boolean esm = cell.getPlatform() == Platform.ESM;
        List<PriceHistoryRecorder.SellingPriceChange> auctionChanges = new ArrayList<>();
        for (ProductListingOption option : productListingOptionRepository.findByProductListingId(cell.getId())) {
            // 2609_19/D2: a price the user set for this channel only is not touched by a regeneration
            // (same rule as the MANUAL_OVERRIDE detail HTML above).
            boolean autoPrice = option.getPriceSource() != GeneratedContentSource.MANUAL_OVERRIDE;
            // D53 ①: the Auction price follows the same rule on its own source.
            boolean autoAuction = esm && option.getAuctionPriceSource() != GeneratedContentSource.MANUAL_OVERRIDE;
            if (!autoPrice && !autoAuction) {
                continue;
            }
            MasterProductOption mo = linkedMaster(option, masterOptionsById);
            ProductListingOption.ProductListingOptionBuilder builder = option.toBuilder();
            if (autoPrice) {
                PriceCalculator.PriceResult price = quote(cell, option, mo);
                priceChanges.add(new PriceHistoryRecorder.SellingPriceChange(
                        option, option.getSellingPrice(), price.salePrice()));
                builder.sellingPrice(price.salePrice()).originalPrice(price.originalPrice());
            }
            if (autoAuction) {
                BigDecimal auction = priceCalculator.calculateAuctionPrice(cell, mo, optionCostSum(option));
                auctionChanges.add(new PriceHistoryRecorder.SellingPriceChange(
                        option, option.getAuctionSellingPrice(), auction));
                builder.auctionSellingPrice(auction).auctionPriceSource(GeneratedContentSource.AUTO);
            }
            productListingOptionRepository.save(builder.build());
        }
        // Unchanged options and DRAFT cells are filtered by the recorder, not here.
        priceHistoryRecorder.recordSellingPrices(cell, priceChanges, PriceChangeReason.PROPAGATION);
        if (esm) {
            priceHistoryRecorder.recordAuctionSellingPrices(cell, auctionChanges, PriceChangeReason.PROPAGATION);
        }
    }

    @Override
    public PriceCalculator.PriceResult quoteOptionPrice(ProductListing cell, ProductListingOption option) {
        // Single option → no id→master map (that exists in the batch above only to avoid an N+1).
        // 2609_22/D1: the FK is the only matching axis; a channel-only option resolves to null (D2).
        Long masterOptionId = linkedMasterOptionId(option);
        MasterProductOption mo = masterOptionId == null || cell.getMasterProduct() == null ? null
                : masterProductOptionRepository.findByMasterProductId(cell.getMasterProduct().getId()).stream()
                        .filter(m -> masterOptionId.equals(m.getId()))
                        .findFirst()
                        .orElse(null);
        return quote(cell, option, mo);
    }

    @Override
    public BigDecimal quoteAuctionOptionPrice(ProductListing cell, ProductListingOption option) {
        // Same single-option matching as quoteOptionPrice above (FK axis, no id→master map).
        Long masterOptionId = linkedMasterOptionId(option);
        MasterProductOption mo = masterOptionId == null || cell.getMasterProduct() == null ? null
                : masterProductOptionRepository.findByMasterProductId(cell.getMasterProduct().getId()).stream()
                        .filter(m -> masterOptionId.equals(m.getId()))
                        .findFirst()
                        .orElse(null);
        return priceCalculator.calculateAuctionPrice(cell, mo, optionCostSum(option));
    }

    @Override
    public byte[] previewCollage(ProductListing cell, CollageLayout layout, List<Product> products) {
        ThumbnailTemplate template = channelTemplateResolver.resolveThumbnail(cell);
        return collageThumbnailRenderer.render(template, buildTextBindings(template, cell), layout, products);
    }

    /**
     * The price calculation itself, shared by the batch write path and the read-only
     * {@link #quoteOptionPrice} seam so the formula exists in exactly one place. Persists nothing.
     */
    private PriceCalculator.PriceResult quote(ProductListing cell, ProductListingOption option,
                                              MasterProductOption masterOption) {
        return priceCalculator.calculatePrices(cell, masterOption, optionCostSum(option));
    }

    /**
     * The cell's master options keyed by id — the single matching axis since 2609_22/D1. Built once per cell,
     * always OUTSIDE an option loop. A legacy cell without a master yields an empty map (every option resolves
     * to null = master defaults / ceiling 9999).
     */
    private Map<Long, MasterProductOption> masterOptionsById(ProductListing cell) {
        return cell.getMasterProduct() == null
                ? Map.of()
                : masterProductOptionRepository.findByMasterProductId(cell.getMasterProduct().getId()).stream()
                        .collect(Collectors.toMap(MasterProductOption::getId, Function.identity(), (a, b) -> a));
    }

    /** The master option this cell option is linked to, or null for a channel-only option (2609_22/D2). */
    private static MasterProductOption linkedMaster(ProductListingOption option,
                                                    Map<Long, MasterProductOption> byId) {
        Long masterOptionId = linkedMasterOptionId(option);
        return masterOptionId == null ? null : byId.get(masterOptionId);
    }

    /** ⚠️ Reads the id only — safe on a LAZY proxy, so no extra query per option. */
    private static Long linkedMasterOptionId(ProductListingOption option) {
        MasterProductOption masterOption = option.getMasterProductOption();
        return masterOption == null ? null : masterOption.getId();
    }

    // ---------------------------------------------------------------- helpers

    private ProductListing requireScopedCell(Long id) {
        return productListingRepository.findScopedById(id)
                .orElseThrow(() -> new ResourceNotFoundException("ProductListing", id));
    }

    /**
     * The detail template a cell may be pinned to (2609_20/D11). {@code @TenantId} filters the query, so a
     * cross-tenant id comes back empty → 404.
     *
     * <p>⚠️ An {@code active=false} template passes through on purpose — filtering the choices is the
     * frontend dropdown's job (D10), and a 400 here would block re-saving an already pinned template.</p>
     */
    private DetailTemplate requireScopedTemplate(Long templateId) {
        return detailTemplateRepository.findById(templateId)
                .orElseThrow(() -> new ResourceNotFoundException("DetailTemplate", templateId));
    }

    /**
     * Best-effort storage delete — never rolls back the transaction. {@code deleteImage} is graceful and
     * branches on path vs URL, so passing the stored thumbnail value is compatible with Local and S3.
     */
    private void bestEffortDeleteStorage(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        try {
            imageStorageService.deleteImage(url);
        } catch (Exception e) {
            log.warn("Best-effort listing thumbnail storage delete failed: {}", url, e);
        }
    }

    /** A value a regeneration keeps: typed or uploaded by a person, or taken from the market (FEATURE_2611_11 / D7). */
    private static boolean preserved(GeneratedContentSource source) {
        return source == GeneratedContentSource.MANUAL_OVERRIDE || source == GeneratedContentSource.MARKET;
    }

    /** FEATURE_2611_11 / D22: this url is one of the listing's stored market photos (shared with the thumbnail). */
    private boolean isMarketPhoto(ProductListing cell, String url) {
        return marketImageRepository.existsByProductListingIdAndImageUrl(cell.getId(), url);
    }

    /**
     * Base thumbnail photo bytes — single source-resolution point (37 · FEATURE_2610_33 D3). Priority:
     * the template's image group photo ({@link ThumbnailTemplate#imageGroupKey}) ?? {@code __source__} mapped
     * pool image ?? {@code master.sourceImageUrl} (legacy override) ?? first BOM product image (400 if none).
     * The cover-photo mapping wins over the legacy override so a pool image can serve as the cover.
     */
    private byte[] resolveBaseImage(MasterProduct master, Product firstProduct, ThumbnailTemplate template) {
        if (master != null) {
            List<MasterImageZoneAssignment> group = masterImageZoneAssignmentRepository
                    .findByImage_MasterProductIdAndZoneIdOrderBySortOrderAsc(
                            master.getId(), ThumbnailTemplate.imageGroupKey(template.getId()));
            if (!group.isEmpty()) {
                // Effective URL: a reference pool entry resolves to the live product image URL (40).
                return productImageLoader.loadUrl(productImageUrlResolver.resolve(group.get(0).getImage()));
            }
            List<MasterImageZoneAssignment> cover = masterImageZoneAssignmentRepository
                    .findByImage_MasterProductIdAndZoneIdOrderBySortOrderAsc(
                            master.getId(), MasterImageZoneAssignment.SOURCE_ZONE);
            if (!cover.isEmpty()) {
                // Effective URL: a reference cover entry resolves to the live product image URL (40).
                return productImageLoader.loadUrl(productImageUrlResolver.resolve(cover.get(0).getImage()));
            }
            if (StringUtils.hasText(master.getSourceImageUrl())) {
                return productImageLoader.loadUrl(master.getSourceImageUrl());
            }
        }
        if (firstProduct == null) {
            throw new IllegalArgumentException("셀에 등록상품이 없습니다");
        }
        return productImageLoader.load(firstProduct);
    }

    /**
     * First option's first BOM product (base photo + product-info source), or null if none.
     * 2609_71: 구성품은 마스터를 타고 읽는다 — 채널 전용 옵션은 알 수 없으므로 null(기존 빈 BOM 과 같다).
     */
    private Product firstBomProduct(List<ProductListingOption> options) {
        if (options.isEmpty()) {
            return null;
        }
        CellBomResolver.Line first = cellBomResolver.forOption(options.get(0)).first();
        return first == null ? null : first.product();
    }

    /**
     * Thumbnail text bindings: over the template's fields, pure binding ?? template default; blank → key
     * omitted (element skipped). The pure binding (fieldValues ?? first-BOM-product info, no default) is
     * the {@link #resolveTextBindings(ProductListing)} helper shared with the detail generator.
     */
    private Map<String, String> buildTextBindings(ThumbnailTemplate template, ProductListing cell) {
        Map<String, String> bindings = new HashMap<>();
        if (template.getFields() == null) {
            return bindings;
        }
        Map<String, String> pure = resolveTextBindings(cell);
        for (TemplateField field : template.getFields()) {
            String value = pure.get(field.getKey());
            if (!StringUtils.hasText(value)) {
                value = field.getDefaultValue();
            }
            if (StringUtils.hasText(value)) {
                bindings.put(field.getKey(), value);
            }
        }
        return bindings;
    }

    /**
     * Pure text bindings shared with the detail generator: master.fieldValues (non-blank) plus the
     * reserved keys (brandName/productName) derived from the cell's first BOM product when absent. No
     * defaultValue fallback here (that is each renderer's own concern). Extracting this leaves the
     * thumbnail bindings unchanged — {@code ListingAssetServiceTest} proves it.
     */
    private Map<String, String> resolveTextBindings(ProductListing cell) {
        List<ProductListingOption> options = productListingOptionRepository.findByProductListingId(cell.getId());
        // Channel override (12): listing.fieldValues (non-blank) > master.fieldValues > reserved-key product value.
        return ListingTextBindings.resolve(cell, cell.getMasterProduct(), firstBomProduct(options));
    }

    /**
     * Σ(product.price × quantity) over an option's BOM (null price treated as 0).
     * 2609_71: 마스터 BOM 이 정본이다. 채널 전용 옵션은 구성품을 알 수 없어 0 이 된다(기존 빈 BOM 과 같다).
     */
    private BigDecimal optionCostSum(ProductListingOption option) {
        BigDecimal sum = BigDecimal.ZERO;
        for (CellBomResolver.Line line : cellBomResolver.forOption(option).lines()) {
            BigDecimal price = line.product().getPrice();
            if (price != null) {
                sum = sum.add(price.multiply(BigDecimal.valueOf(line.quantity())));
            }
        }
        return sum;
    }

    /** Rebuild the pre-fetched existing assets row (same id) or insert a new one. */
    private GeneratedProductData upsert(ProductListing cell, GeneratedProductData existing,
                                       String thumbnailUrl, GeneratedContentSource thumbnailSource,
                                       String detailHtml, Long templateId, GeneratedContentSource source) {
        LocalDateTime now = LocalDateTime.now();
        GeneratedProductData toSave = existing != null
                ? existing.toBuilder()
                        .thumbnailUrl(thumbnailUrl).thumbnailSource(thumbnailSource).detailHtml(detailHtml)
                        .templateId(templateId).generatedAt(now).source(source).build()
                : GeneratedProductData.builder()
                        .productListing(cell)
                        .thumbnailUrl(thumbnailUrl).thumbnailSource(thumbnailSource).detailHtml(detailHtml)
                        .templateId(templateId).generatedAt(now).source(source).build();
        return generatedProductDataRepository.save(toSave);
    }

    /** Cell view; {@code data} may be null (e.g. the tags endpoint on a not-yet-generated cell → asset fields null). */
    private GeneratedProductResponse toResponse(ProductListing cell, GeneratedProductData data) {
        // 102: master options keyed by id (2609_22/D1) resolve each option's stock ceiling. One query per cell,
        // built OUTSIDE the option loop — inside it this would be an N+1 (the matrix calls getGenerated per cell).
        Map<Long, MasterProductOption> masterOptionsById = masterOptionsById(cell);
        List<GeneratedProductResponse.OptionPrice> optionPrices = productListingOptionRepository
                .findByProductListingId(cell.getId()).stream()
                .map(o -> GeneratedProductResponse.OptionPrice.builder()
                        .optionId(o.getId())
                        .optionName(o.getOptionName())
                        .sellingPrice(o.getSellingPrice())
                        .active(o.getActive())
                        // 87: option axis only — the guard is cell AND option, but the flag drops the cell axis
                        // (platformOptionId/approvalStatus are only filled by fetchStatus after a push anyway).
                        .onMarket(o.isMarketRegistered())
                        .stockQuantity(o.getStockQuantity())
                        .maxStock(ListingStockPolicy.ceiling(linkedMaster(o, masterOptionsById)))
                        // 2609_22/D2·D3: channel-only = no master option behind it; the name's origin lets the
                        // UI mark an option the channel named itself.
                        .channelOnly(o.isChannelOnly())
                        .optionNameSource(o.getOptionNameSource() != null ? o.getOptionNameSource().name() : null)
                        // 2609_19: lets the matrix mark a manually priced option (the price itself is
                        // already the effective one in sellingPrice — this is only its origin).
                        .priceSource(o.getPriceSource() != null ? o.getPriceSource().name() : null)
                        // FEATURE_2610_26 / D50: the Auction price of an ESM option (null elsewhere).
                        .auctionSellingPrice(o.getAuctionSellingPrice())
                        .auctionPriceSource(o.getAuctionPriceSource() != null ? o.getAuctionPriceSource().name() : null)
                        .build())
                .toList();
        // Empty when the platform has no adapter yet.
        Optional<ListingChannel> channel = listingChannelResolver.resolveOptional(cell.getPlatform());
        // FEATURE_2612_18 / D4: the tags behind the market's limit are shown as dropped.
        List<String> mergedTags = tagMergeService.mergeTags(cell);
        int tagLimit = tagMergeService.tagLimit(cell.getPlatform());
        return GeneratedProductResponse.builder()
                .productListingId(cell.getId())
                .thumbnailUrl(data != null ? data.getThumbnailUrl() : null)
                .detailHtml(data != null ? data.getDetailHtml() : null)
                .source(data != null ? data.getSource() : null)
                .thumbnailSource(data != null ? data.getThumbnailSource() : null)
                .fieldValues(cell.getFieldValues() != null ? cell.getFieldValues() : Map.of())
                .tags(cell.getTags() != null ? cell.getTags() : List.of())
                .masterTags(tagMergeService.masterTags(cell))
                .sentTags(tagMergeService.resolveTags(cell))
                .cutTags(mergedTags.stream().skip(tagLimit).toList())
                .tagLimit(tagLimit)
                // FEATURE_2612_18 / D14: on the market already, and the market takes no tags on an update.
                .tagsLockedOnMarket(StringUtils.hasText(cell.getPlatformProductId())
                        && channel.map(c -> !c.sendsTagsOnUpdate()).orElse(false))
                .shippingOverride(cell.getShippingOverride() != null ? cell.getShippingOverride() : Map.of())
                // 2609_20/D12: the cell's own pin (null = inherited); the resolved template is GET /detail-template.
                .detailTemplateId(cell.getDetailTemplate() != null ? cell.getDetailTemplate().getId() : null)
                // 77: channel-owned judgement; an unsupported platform yields null (= the UI does not guard).
                .shippingReady(channel.map(c -> c.isShippingReady(cell)).orElse(null))
                .optionPrices(optionPrices)
                .build();
    }
}
