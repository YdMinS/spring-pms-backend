package com.pms.service;

import com.pms.domain.CollageLayout;
import com.pms.domain.DetailBlock;
import com.pms.domain.DetailTemplate;
import com.pms.domain.GeneratedContentSource;
import com.pms.domain.GeneratedProductData;
import com.pms.domain.ImageOp;
import com.pms.domain.MasterImageZoneAssignment;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductImage;
import com.pms.domain.MasterProductOption;
import com.pms.domain.Platform;
import com.pms.domain.ProductImage;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.TemplateField;
import com.pms.domain.ThumbnailTemplate;
import com.pms.dto.response.GeneratedProductResponse;
import com.pms.repository.GeneratedProductDataRepository;
import com.pms.repository.MasterImageZoneAssignmentRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.service.collage.CollageLayouts;
import com.pms.service.collage.CollageThumbnailRenderer;
import com.pms.service.collage.ThumbnailCollageResolver;
import com.pms.service.listing.CellBomResolver;
import com.pms.service.listing.ListingChannel;
import com.pms.repository.ProductListingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import com.pms.exception.ResourceNotFoundException;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * {@code regenerateAssets} seam (FEATURE_2608_06 / 3b-2): base photo = master override (preferred) else
 * first BOM product; text bindings prefer master fieldValues; renderer + uploadBytes called once; option
 * sellingPrice written; GeneratedProductData upserted (new / in-place); detail stub non-blank. A collage resolved
 * for the cell replaces the base photo (FEATURE_2610_21).
 */
@ExtendWith(MockitoExtension.class)
class ListingAssetServiceTest {

    @Mock private ProductListingRepository productListingRepository;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
    @Mock private CellBomResolver cellBomResolver;
    @Mock private MasterProductOptionRepository masterProductOptionRepository;
    @Mock private MasterImageZoneAssignmentRepository masterImageZoneAssignmentRepository;
    @Mock private GeneratedProductDataRepository generatedProductDataRepository;
    @Mock private com.pms.repository.DetailTemplateRepository detailTemplateRepository;
    @Mock private ChannelTemplateResolver channelTemplateResolver;
    @Mock private ProductImageUrlResolver productImageUrlResolver;
    @Mock private ThumbnailRenderer thumbnailRenderer;
    @Mock private ThumbnailPresetResolver thumbnailPresetResolver;
    @Mock private ImageProcessor imageProcessor;
    @Mock private ImageDecodeSupport imageDecodeSupport;
    @Mock private ProductImageLoader productImageLoader;
    @Mock private ImageStorageService imageStorageService;
    @Mock private ImageValidator imageValidator;
    @Mock private PriceCalculator priceCalculator;
    @Mock private DetailContentGenerator detailContentGenerator;
    @Mock private com.pms.service.listing.TagMergeService tagMergeService;
    @Mock private com.pms.service.listing.ListingChannelResolver listingChannelResolver;
    // FEATURE_2610_21: default mock → Optional.empty() = no collage, the single-photo path below.
    @Mock private ThumbnailCollageResolver thumbnailCollageResolver;
    @Mock private CollageThumbnailRenderer collageThumbnailRenderer;
    // 2609_28/D23: the recorder is wired for real (below) so the skip rules run end-to-end from the seam.
    @Mock private com.pms.repository.PriceChangeLogRepository priceChangeLogRepository;
    // FEATURE_2611_11 / D22: default mock → false = the replaced thumbnail is not a stored market photo.
    @Mock private com.pms.repository.ListingMarketImageRepository marketImageRepository;
    @InjectMocks private ListingAssetServiceImpl service;

    /**
     * 77: {@code listingChannelResolver} is @Lazy field-injected (it breaks a bean cycle), and Mockito's
     * @InjectMocks stops at constructor injection — so wire it by hand, the BatchChannelAddServiceTest way.
     */
    @BeforeEach
    void injectLazyResolver() {
        ReflectionTestUtils.setField(service, "listingChannelResolver", listingChannelResolver);
        // A mocked recorder would prove only that the hook is called; the real one proves WHAT is written.
        ReflectionTestUtils.setField(service, "priceHistoryRecorder",
                new com.pms.service.price.PriceHistoryRecorder(priceChangeLogRepository));
    }

    private static final Long CELL_ID = 100L;
    private static final Long OPTION_ID = 50L;

    private Product product() {
        return Product.builder().id(9L).productName("운동화").brand("나이키")
                .price(new BigDecimal("5000")).imageUrl("products/p.jpg").build();
    }

    private ProductListingOption option() {
        return ProductListingOption.builder().id(OPTION_ID).optionName("기본")
                .sellingPrice(BigDecimal.ZERO).build();
    }

    private ThumbnailTemplate template() {
        return ThumbnailTemplate.builder().id(3L).name("기본").canvasWidth(300).canvasHeight(300)
                .fields(List.of(TemplateField.builder().key("productName").label("상품명").defaultValue("").build()))
                .build();
    }

    private void commonRenderStubs() {
        given(channelTemplateResolver.resolveThumbnail(any())).willReturn(template());
        given(thumbnailRenderer.render(any(), any(), any())).willReturn(new byte[]{1, 2, 3});
        given(imageStorageService.uploadBytes(any(), anyString(), anyString(), anyString()))
                .willReturn("thumbnails/generated.jpg");
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));
        given(detailContentGenerator.generate(any())).willReturn("<p>운동화</p>");
        given(generatedProductDataRepository.save(any())).willAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void regenerateAssets_masterOverride_usesOverrideImage_fieldValuesWin_insertsNew() {
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터")
                .sourceImageUrl("https://cdn/override.jpg")
                .fieldValues(Map.of("productName", "직접입력상품")).build();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.loadUrl("https://cdn/override.jpg")).willReturn(new byte[]{9});
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        commonRenderStubs();

        service.regenerateAssets(cell);

        // D21: no preset → the photo is not flattened (transparency kept).
        verify(imageDecodeSupport, never()).flattenOnWhite(any());
        // Base photo: master override taken, BOM product image NOT loaded.
        verify(productImageLoader).loadUrl("https://cdn/override.jpg");
        verify(productImageLoader, never()).load(any());

        // Text bindings: fieldValues override wins for the reserved key.
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> bindings = ArgumentCaptor.forClass(Map.class);
        verify(thumbnailRenderer).render(any(), bindings.capture(), any());
        assertThat(bindings.getValue()).containsEntry("productName", "직접입력상품");

        verify(imageStorageService, times(1)).uploadBytes(any(), anyString(), anyString(), anyString());

        // Option sellingPrice written back with the calculated price.
        ArgumentCaptor<ProductListingOption> optionCaptor = ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository).save(optionCaptor.capture());
        assertThat(optionCaptor.getValue().getSellingPrice()).isEqualByComparingTo("10670");
        // 73: originalPrice (display strike-through) written back alongside sellingPrice.
        assertThat(optionCaptor.getValue().getOriginalPrice()).isEqualByComparingTo("13340");

        // Upsert: new row (no id), detail stub non-blank.
        ArgumentCaptor<GeneratedProductData> dataCaptor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository).save(dataCaptor.capture());
        assertThat(dataCaptor.getValue().getId()).isNull();
        assertThat(dataCaptor.getValue().getProductListing()).isSameAs(cell);
        assertThat(dataCaptor.getValue().getDetailHtml()).isNotBlank();
    }

    @Test
    void regenerateAssets_sourceReferenceEntry_usesLiveProductImageUrl() {
        // The master cover is a __source__ mapping onto a REFERENCE pool entry (live-links a product slot).
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터").build();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        MasterProductImage refEntry = MasterProductImage.builder()
                .id(20L).masterProduct(master)
                .productImage(ProductImage.builder().id(9L).imageUrl("products/live.jpg").build())
                .build(); // imageUrl null — reference entry
        // FEATURE_2610_33 D3: the template's image group (template id 3) is empty → the cover comes next.
        given(masterImageZoneAssignmentRepository
                .findByImage_MasterProductIdAndZoneIdOrderBySortOrderAsc(1L, ThumbnailTemplate.imageGroupKey(3L)))
                .willReturn(List.of());
        given(masterImageZoneAssignmentRepository
                .findByImage_MasterProductIdAndZoneIdOrderBySortOrderAsc(1L, MasterImageZoneAssignment.SOURCE_ZONE))
                .willReturn(List.of(MasterImageZoneAssignment.builder()
                        .image(refEntry).zoneId(MasterImageZoneAssignment.SOURCE_ZONE).sortOrder(0).build()));
        given(productImageUrlResolver.resolve(refEntry)).willReturn("products/live.jpg");

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.loadUrl("products/live.jpg")).willReturn(new byte[]{9});
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        commonRenderStubs();

        service.regenerateAssets(cell);

        // Base photo resolved through the reference → the live product image URL (not a stale copy).
        verify(productImageLoader).loadUrl("products/live.jpg");
        verify(productImageLoader, never()).load(any());
    }

    @Test
    void regenerateAssets_templateImageGroupPhoto_winsOverCoverAndLegacyOverride() {
        // FEATURE_2610_33 D3: the photo in the image group of the template this cell uses (id 3) comes first.
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터")
                .sourceImageUrl("https://cdn/override.jpg").build();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        MasterProductImage groupPhoto = MasterProductImage.builder()
                .id(21L).masterProduct(master).imageUrl("master-pool/group.jpg").build();
        given(masterImageZoneAssignmentRepository
                .findByImage_MasterProductIdAndZoneIdOrderBySortOrderAsc(1L, ThumbnailTemplate.imageGroupKey(3L)))
                .willReturn(List.of(MasterImageZoneAssignment.builder()
                        .image(groupPhoto).zoneId(ThumbnailTemplate.imageGroupKey(3L)).sortOrder(0).build()));
        given(productImageUrlResolver.resolve(groupPhoto)).willReturn("master-pool/group.jpg");

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.loadUrl("master-pool/group.jpg")).willReturn(new byte[]{9});
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        commonRenderStubs();

        service.regenerateAssets(cell);

        verify(productImageLoader).loadUrl("master-pool/group.jpg");
        verify(masterImageZoneAssignmentRepository, never())
                .findByImage_MasterProductIdAndZoneIdOrderBySortOrderAsc(1L, MasterImageZoneAssignment.SOURCE_ZONE);
        verify(productImageLoader, never()).loadUrl("https://cdn/override.jpg");
        verify(productImageLoader, never()).load(any());
    }

    @Test
    void regenerateAssets_noOverride_usesFirstBomProductImage_andProductInfoFallback() {
        Product product = product();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product, 1))));
        given(productImageLoader.load(product)).willReturn(new byte[]{7});
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        commonRenderStubs();

        service.regenerateAssets(cell);

        // Base photo: first BOM product image loaded (no master override).
        verify(productImageLoader).load(product);
        verify(productImageLoader, never()).loadUrl(any());

        // No fieldValues → reserved key falls back to the registered product's name.
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> bindings = ArgumentCaptor.forClass(Map.class);
        verify(thumbnailRenderer).render(any(), bindings.capture(), any());
        assertThat(bindings.getValue()).containsEntry("productName", "운동화");
    }

    @Test
    void regenerateAssets_existingData_updatesInPlace() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.load(any())).willReturn(new byte[]{7});
        GeneratedProductData existing = GeneratedProductData.builder()
                .id(77L).productListing(cell).thumbnailUrl("old.jpg").build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(existing));
        commonRenderStubs();

        service.regenerateAssets(cell);

        ArgumentCaptor<GeneratedProductData> dataCaptor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository).save(dataCaptor.capture());
        assertThat(dataCaptor.getValue().getId()).isEqualTo(77L);            // same row updated, not inserted
        assertThat(dataCaptor.getValue().getThumbnailUrl()).isEqualTo("thumbnails/generated.jpg");
    }

    // ---- override guard (Step 2-2) ----

    @Test
    void regenerateAssets_manualOverride_preservesDetailHtml_stillRegeneratesThumbnailAndPrice() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.load(any())).willReturn(new byte[]{7});
        given(channelTemplateResolver.resolveThumbnail(any())).willReturn(template());
        given(thumbnailRenderer.render(any(), any(), any())).willReturn(new byte[]{1, 2, 3});
        given(imageStorageService.uploadBytes(any(), anyString(), anyString(), anyString()))
                .willReturn("thumbnails/generated.jpg");
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));
        GeneratedProductData existing = GeneratedProductData.builder()
                .id(88L).productListing(cell).detailHtml("X")
                .source(GeneratedContentSource.MANUAL_OVERRIDE).build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(existing));
        given(generatedProductDataRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        service.regenerateAssets(cell);

        // Override cell → generator NOT called, edited detailHtml preserved, source stays MANUAL_OVERRIDE.
        verify(detailContentGenerator, never()).generate(any());
        ArgumentCaptor<GeneratedProductData> dataCaptor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository).save(dataCaptor.capture());
        assertThat(dataCaptor.getValue().getDetailHtml()).isEqualTo("X");
        assertThat(dataCaptor.getValue().getSource()).isEqualTo(GeneratedContentSource.MANUAL_OVERRIDE);
        // Thumbnail + option price are still regenerated.
        assertThat(dataCaptor.getValue().getThumbnailUrl()).isEqualTo("thumbnails/generated.jpg");
        ArgumentCaptor<ProductListingOption> optionCaptor = ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository).save(optionCaptor.capture());
        assertThat(optionCaptor.getValue().getSellingPrice()).isEqualByComparingTo("10670");
    }

    // ---- channel field-value override (12) ----

    @Test
    void updateFieldValues_savesOverride_andOverrideWinsInThumbnailBindings() {
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터")
                .fieldValues(Map.of("productName", "마스터상품")).build();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();

        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(productListingRepository.save(any())).willAnswer(inv -> inv.getArgument(0));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.load(any())).willReturn(new byte[]{7});
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        commonRenderStubs();

        service.updateFieldValues(CELL_ID, Map.of("productName", "OVERRIDE"));

        // The override is persisted on the cell.
        ArgumentCaptor<ProductListing> cellCaptor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(cellCaptor.capture());
        assertThat(cellCaptor.getValue().getFieldValues()).containsEntry("productName", "OVERRIDE");

        // Thumbnail bindings use the channel override (not the master value, not the product name).
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> bindings = ArgumentCaptor.forClass(Map.class);
        verify(thumbnailRenderer).render(any(), bindings.capture(), any());
        assertThat(bindings.getValue()).containsEntry("productName", "OVERRIDE");
    }

    @Test
    void regenerateAssets_autoSource_regeneratesDetailHtmlFromGenerator() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.load(any())).willReturn(new byte[]{7});
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        commonRenderStubs();

        service.regenerateAssets(cell);

        ArgumentCaptor<GeneratedProductData> dataCaptor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository).save(dataCaptor.capture());
        assertThat(dataCaptor.getValue().getDetailHtml()).isEqualTo("<p>운동화</p>");   // generator output
        assertThat(dataCaptor.getValue().getSource()).isEqualTo(GeneratedContentSource.AUTO);
    }

    // ---- thumbnail override / clear (25) ----

    @Test
    void overrideThumbnail_replacesUrl_setsManualOverride_detailUntouched() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        GeneratedProductData existing = GeneratedProductData.builder()
                .id(88L).productListing(cell).thumbnailUrl("old.jpg")
                .thumbnailSource(GeneratedContentSource.AUTO)
                .detailHtml("DETAIL").source(GeneratedContentSource.MANUAL_OVERRIDE).build();

        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(existing));
        given(imageStorageService.uploadBytes(any(), anyString(), anyString(), anyString()))
                .willReturn("thumbnails/manual.jpg");
        given(generatedProductDataRepository.save(any())).willAnswer(inv -> inv.getArgument(0));
        MockMultipartFile file = new MockMultipartFile("file", "t.jpg", "image/jpeg", new byte[]{1, 2, 3});

        service.overrideThumbnail(CELL_ID, file);

        verify(imageValidator).validate(file);
        ArgumentCaptor<GeneratedProductData> captor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository).save(captor.capture());
        assertThat(captor.getValue().getThumbnailUrl()).isEqualTo("thumbnails/manual.jpg");
        assertThat(captor.getValue().getThumbnailSource()).isEqualTo(GeneratedContentSource.MANUAL_OVERRIDE);
        // detail HTML + its (detail) source are independent and untouched.
        assertThat(captor.getValue().getDetailHtml()).isEqualTo("DETAIL");
        assertThat(captor.getValue().getSource()).isEqualTo(GeneratedContentSource.MANUAL_OVERRIDE);
        // Renderer is not used on a manual upload.
        verify(thumbnailRenderer, never()).render(any(), any(), any());
    }

    @Test
    void regenerateAssets_productImagePreset_processesPhotoBeforeRender() {
        // 2609_81/D8·D21: the base photo alone is flattened + processed; the renderer receives the result.
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터")
                .sourceImageUrl("https://cdn/override.jpg").build();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        List<ImageOp> ops = List.of(ImageOp.builder().type("overlay").assetStorageKey("wm.png").build());

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.loadUrl("https://cdn/override.jpg")).willReturn(new byte[]{9});
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        commonRenderStubs();
        given(thumbnailPresetResolver.productImageOps(any())).willReturn(ops);
        given(imageDecodeSupport.flattenOnWhite(any())).willReturn(new byte[]{8});
        given(imageProcessor.process(any(), eq(ops))).willReturn(new byte[]{7});

        service.regenerateAssets(cell);

        // D21: flattened onto white first, then the preset runs on the flattened photo.
        verify(imageDecodeSupport).flattenOnWhite(org.mockito.AdditionalMatchers.aryEq(new byte[]{9}));
        verify(imageProcessor).process(org.mockito.AdditionalMatchers.aryEq(new byte[]{8}), eq(ops));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, byte[]>> images = ArgumentCaptor.forClass(Map.class);
        verify(thumbnailRenderer).render(any(), any(), images.capture());
        assertThat(images.getValue().get("productImage")).isEqualTo(new byte[]{7});
        // D12: only the finished thumbnail is uploaded — no intermediate processed photo.
        verify(imageStorageService, times(1)).uploadBytes(any(), anyString(), anyString(), anyString());
    }

    @Test
    void overrideThumbnail_notYetGenerated_throws404() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        MockMultipartFile file = new MockMultipartFile("file", "t.jpg", "image/jpeg", new byte[]{1});

        assertThatThrownBy(() -> service.overrideThumbnail(CELL_ID, file))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void regenerateAssets_thumbnailManualOverride_preservesThumbnail_noRerender() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));
        given(detailContentGenerator.generate(any())).willReturn("<p>운동화</p>");
        GeneratedProductData existing = GeneratedProductData.builder()
                .id(88L).productListing(cell).thumbnailUrl("kept.jpg")
                .thumbnailSource(GeneratedContentSource.MANUAL_OVERRIDE)
                .source(GeneratedContentSource.AUTO).build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(existing));
        given(generatedProductDataRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        service.regenerateAssets(cell);

        // Thumbnail override preserved: renderer + upload NOT called, url kept.
        verify(thumbnailRenderer, never()).render(any(), any(), any());
        verify(thumbnailPresetResolver, never()).productImageOps(any()); // 2609_81/D11
        verify(imageStorageService, never()).uploadBytes(any(), anyString(), anyString(), anyString());
        verify(productImageLoader, never()).load(any());
        ArgumentCaptor<GeneratedProductData> captor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository).save(captor.capture());
        assertThat(captor.getValue().getThumbnailUrl()).isEqualTo("kept.jpg");
        assertThat(captor.getValue().getThumbnailSource()).isEqualTo(GeneratedContentSource.MANUAL_OVERRIDE);
        // Detail (AUTO) is independent → still regenerated by the generator.
        assertThat(captor.getValue().getDetailHtml()).isEqualTo("<p>운동화</p>");
        assertThat(captor.getValue().getSource()).isEqualTo(GeneratedContentSource.AUTO);
    }

    /** FEATURE_2611_11 / D2 · D6 · D7: a market thumbnail and a market detail survive a regeneration as they are. */
    @Test
    void regenerateAssets_marketThumbnailAndDetail_preserved_noRerender() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));
        GeneratedProductData existing = GeneratedProductData.builder()
                .id(88L).productListing(cell).thumbnailUrl("thumbnails/market.jpg")
                .thumbnailSource(GeneratedContentSource.MARKET)
                .detailHtml("<p>마켓 상세</p>").source(GeneratedContentSource.MARKET).build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(existing));
        given(generatedProductDataRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        service.regenerateAssets(cell);

        verify(thumbnailRenderer, never()).render(any(), any(), any());
        verify(imageStorageService, never()).uploadBytes(any(), anyString(), anyString(), anyString());
        verify(detailContentGenerator, never()).generate(any());
        ArgumentCaptor<GeneratedProductData> captor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository).save(captor.capture());
        assertThat(captor.getValue().getThumbnailUrl()).isEqualTo("thumbnails/market.jpg");
        assertThat(captor.getValue().getThumbnailSource()).isEqualTo(GeneratedContentSource.MARKET);
        assertThat(captor.getValue().getDetailHtml()).isEqualTo("<p>마켓 상세</p>");
        assertThat(captor.getValue().getSource()).isEqualTo(GeneratedContentSource.MARKET);
    }

    /** FEATURE_2611_11 / D7 · D22: [자동 생성으로 되돌리기] from a market photo re-renders but keeps the stored photo file. */
    @Test
    void clearThumbnail_fromMarketPhoto_reRenders_keepsTheStoredMarketPhoto() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.load(any())).willReturn(new byte[]{7});
        commonRenderStubs();
        GeneratedProductData market = GeneratedProductData.builder()
                .id(88L).productListing(cell).thumbnailUrl("thumbnails/market.jpg")
                .thumbnailSource(GeneratedContentSource.MARKET).source(GeneratedContentSource.AUTO).build();
        GeneratedProductData flipped = market.toBuilder().thumbnailSource(GeneratedContentSource.AUTO).build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(market), Optional.of(flipped));
        given(marketImageRepository.existsByProductListingIdAndImageUrl(CELL_ID, "thumbnails/market.jpg"))
                .willReturn(true);

        GeneratedProductResponse res = service.clearThumbnail(CELL_ID);

        assertThat(res.getThumbnailUrl()).isEqualTo("thumbnails/generated.jpg");
        assertThat(res.getThumbnailSource()).isEqualTo(GeneratedContentSource.AUTO);
        verify(imageStorageService, never()).deleteImage("thumbnails/market.jpg");
    }

    /** FEATURE_2611_11 / D5: a typed 「등록상품명」 is stored trimmed; a blank one clears it (automatic name). */
    @Test
    void updateRegistrationName_storesTrimmed_blankClears() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .registrationName("옛 이름").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));

        service.updateRegistrationName(CELL_ID, "  새 등록상품명  ");
        service.updateRegistrationName(CELL_ID, "   ");

        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues().get(0).getRegistrationName()).isEqualTo("새 등록상품명");
        assertThat(captor.getAllValues().get(1).getRegistrationName()).isNull();
    }

    @Test
    void regenerateAssets_detailOverride_thumbnailAuto_independentlyPreserved() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.load(any())).willReturn(new byte[]{7});
        given(channelTemplateResolver.resolveThumbnail(any())).willReturn(template());
        given(thumbnailRenderer.render(any(), any(), any())).willReturn(new byte[]{1, 2, 3});
        given(imageStorageService.uploadBytes(any(), anyString(), anyString(), anyString()))
                .willReturn("thumbnails/generated.jpg");
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));
        GeneratedProductData existing = GeneratedProductData.builder()
                .id(88L).productListing(cell).thumbnailUrl("old.jpg")
                .thumbnailSource(GeneratedContentSource.AUTO)
                .detailHtml("EDITED").source(GeneratedContentSource.MANUAL_OVERRIDE).build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(existing));
        given(generatedProductDataRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        service.regenerateAssets(cell);

        // Detail override preserved (generator not called) while the AUTO thumbnail is re-rendered — independent.
        verify(detailContentGenerator, never()).generate(any());
        verify(thumbnailRenderer, times(1)).render(any(), any(), any());
        ArgumentCaptor<GeneratedProductData> captor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository).save(captor.capture());
        assertThat(captor.getValue().getDetailHtml()).isEqualTo("EDITED");
        assertThat(captor.getValue().getSource()).isEqualTo(GeneratedContentSource.MANUAL_OVERRIDE);
        assertThat(captor.getValue().getThumbnailUrl()).isEqualTo("thumbnails/generated.jpg");
        assertThat(captor.getValue().getThumbnailSource()).isEqualTo(GeneratedContentSource.AUTO);
    }

    @Test
    void clearThumbnail_flipsToAutoFirst_thenReRenders_detailUntouched() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        GeneratedProductData override = GeneratedProductData.builder()
                .id(88L).productListing(cell).thumbnailUrl("override.jpg")
                .thumbnailSource(GeneratedContentSource.MANUAL_OVERRIDE)
                .detailHtml("D").source(GeneratedContentSource.AUTO).build();
        // Simulate persistence: the save(AUTO) flip happens before regenerateAssets re-reads, so the second
        // findByProductListingId returns an AUTO row (guard bypassed → re-render).
        GeneratedProductData afterFlip = override.toBuilder()
                .thumbnailSource(GeneratedContentSource.AUTO).build();

        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(override), Optional.of(afterFlip));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.load(any())).willReturn(new byte[]{7});
        given(channelTemplateResolver.resolveThumbnail(any())).willReturn(template());
        given(thumbnailRenderer.render(any(), any(), any())).willReturn(new byte[]{1, 2, 3});
        given(imageStorageService.uploadBytes(any(), anyString(), anyString(), anyString()))
                .willReturn("thumbnails/rerendered.jpg");
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));
        given(detailContentGenerator.generate(any())).willReturn("<p>운동화</p>");
        given(generatedProductDataRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        service.clearThumbnail(CELL_ID);

        // Two saves: (1) the AUTO flip, (2) the regenerate upsert. The re-render proves the guard was bypassed.
        verify(thumbnailRenderer, times(1)).render(any(), any(), any());
        verify(imageStorageService, times(1)).uploadBytes(any(), anyString(), anyString(), anyString());
        ArgumentCaptor<GeneratedProductData> captor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository, times(2)).save(captor.capture());
        // First save = the flip to AUTO (still the old url, source untouched).
        assertThat(captor.getAllValues().get(0).getThumbnailSource()).isEqualTo(GeneratedContentSource.AUTO);
        // Final save = the AUTO re-render with a fresh url; detail (source) is untouched.
        GeneratedProductData last = captor.getAllValues().get(1);
        assertThat(last.getThumbnailUrl()).isEqualTo("thumbnails/rerendered.jpg");
        assertThat(last.getThumbnailSource()).isEqualTo(GeneratedContentSource.AUTO);
        assertThat(last.getSource()).isEqualTo(GeneratedContentSource.AUTO);
    }

    // ---- resolved detail template (29) ----

    @Test
    void resolveDetailTemplate_mapsResolverResultToResponse() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        DetailTemplate resolved = DetailTemplate.builder().id(9L).name("판매채널 상세").active(true).isDefault(false)
                .blocks(List.of(
                        DetailBlock.builder().type("text").bind("brandName").build(),
                        DetailBlock.builder().type("imageZone").bind("product_photos").build()))
                .build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(channelTemplateResolver.resolveDetail(cell)).willReturn(resolved);

        var res = service.resolveDetailTemplate(CELL_ID);

        // The template the resolver returned is mapped through verbatim (id + blocks preserved).
        assertThat(res.getId()).isEqualTo(9L);
        assertThat(res.getName()).isEqualTo("판매채널 상세");
        assertThat(res.getBlocks()).hasSize(2);
        assertThat(res.getIsDefault()).isFalse();
    }

    @Test
    void resolveDetailTemplate_cellAbsent_throws404() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolveDetailTemplate(CELL_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // 77: a cell on a platform with no adapter yet (NAVER until 3d) must not blow up the shared read path —
    // resolveOptional yields empty → shippingReady=null (no opinion), never a 400.
    @Test
    void getGenerated_unsupportedPlatform_yieldsNullShippingReadyWithoutThrowing() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.NAVER).name("셀").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of());
        given(listingChannelResolver.resolveOptional(Platform.NAVER)).willReturn(Optional.empty());

        GeneratedProductResponse response = service.getGenerated(CELL_ID);

        assertThat(response.getShippingReady()).isNull();
    }

    /**
     * 2609_47/D3: 자동생성물이 없어도 예외 없이 셀의 값(태그·옵션 판매가)이 실려 오고, 산출물 필드만 null 이다.
     */
    @Test
    void getGenerated_withoutAssets_returnsCellValues() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .tags(List.of("운동화")).build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(
                ProductListingOption.builder().id(OPTION_ID).optionName("기본")
                        .sellingPrice(new BigDecimal("12900")).build()));
        given(listingChannelResolver.resolveOptional(Platform.COUPANG)).willReturn(Optional.empty());

        GeneratedProductResponse response = service.getGenerated(CELL_ID);

        assertThat(response.getThumbnailUrl()).isNull();
        assertThat(response.getDetailHtml()).isNull();
        assertThat(response.getTags()).containsExactly("운동화");
        assertThat(response.getOptionPrices()).hasSize(1);
        assertThat(response.getOptionPrices().get(0).getSellingPrice()).isEqualByComparingTo("12900");
    }

    // 2609_19/D2: a price the user set for this channel survives a regeneration; AUTO options still recompute.
    // 🔴 2609_43/D2: this stays true after the repricing console opened manual entry and market push to those
    // same options (D1) — skipping the OFFICIAL recalculation is what "manual price" means.
    @Test
    void recalculateOptionPricesSkipsManualOption() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        ProductListingOption manual = ProductListingOption.builder().id(50L).optionName("수동")
                .sellingPrice(new BigDecimal("15000"))
                .priceSource(com.pms.domain.GeneratedContentSource.MANUAL_OVERRIDE).build();
        ProductListingOption auto = ProductListingOption.builder().id(51L).optionName("자동")
                .sellingPrice(new BigDecimal("6000"))
                .priceSource(com.pms.domain.GeneratedContentSource.AUTO).build();
        given(productListingOptionRepository.findByProductListingId(CELL_ID))
                .willReturn(List.of(manual, auto));
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));

        // 2609_71: 이 옵션들은 마스터 옵션이 없다 = 구성품을 알 수 없다(원가 0, 기존 빈 BOM 과 같다).
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.UNMAPPED);

        service.recalculateOptionPrices(cell);

        org.mockito.ArgumentCaptor<ProductListingOption> saved =
                org.mockito.ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository, times(1)).save(saved.capture());
        assertThat(saved.getValue().getId()).isEqualTo(51L);
        assertThat(saved.getValue().getSellingPrice()).isEqualByComparingTo("10670");
    }

    // 2609_22/D1: the master option behind a price is resolved through the FK, so an option the channel
    // renamed still gets its master defaults — under the old name matching it silently got none.
    @Test
    void recalculateOptionPricesResolvesMasterByFkNotName() {
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터").build();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        MasterProductOption masterOption = MasterProductOption.builder().id(7L).name("2세트").build();
        ProductListingOption renamed = ProductListingOption.builder().id(50L).optionName("채널이 붙인 이름")
                .masterProductOption(masterOption)
                .sellingPrice(new BigDecimal("6000"))
                .priceSource(com.pms.domain.GeneratedContentSource.AUTO).build();
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of(masterOption));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(renamed));
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));

        // 2609_71: 이 옵션들은 마스터 옵션이 없다 = 구성품을 알 수 없다(원가 0, 기존 빈 BOM 과 같다).
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.UNMAPPED);

        service.recalculateOptionPrices(cell);

        org.mockito.ArgumentCaptor<MasterProductOption> passed =
                org.mockito.ArgumentCaptor.forClass(MasterProductOption.class);
        verify(priceCalculator).calculatePrices(eq(cell), passed.capture(), any());
        assertThat(passed.getValue()).isSameAs(masterOption);
    }

    // ---- 가격 변경 이력 훅 ③ (PLAN 2609_28 D23) ----

    private ProductListingOption autoOption(Long id, String sellingPrice) {
        return ProductListingOption.builder().id(id).optionName("옵션" + id)
                .sellingPrice(new BigDecimal(sellingPrice))
                .priceSource(com.pms.domain.GeneratedContentSource.AUTO).build();
    }

    @SuppressWarnings("unchecked")
    private List<com.pms.domain.PriceChangeLog> capturePriceHistory() {
        org.mockito.ArgumentCaptor<List<com.pms.domain.PriceChangeLog>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(priceChangeLogRepository).saveAll(captor.capture());
        return captor.getValue();
    }

    @Test
    void testPropagationRecordsPerOption() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .status(com.pms.domain.ListingStatus.SELLING).build();
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(
                autoOption(50L, "6000"), autoOption(51L, "7000"), autoOption(52L, "10670")));
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));

        // 2609_71: 이 옵션들은 마스터 옵션이 없다 = 구성품을 알 수 없다(원가 0, 기존 빈 BOM 과 같다).
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.UNMAPPED);

        service.recalculateOptionPrices(cell);

        // 값이 그대로인 옵션(52)은 행을 만들지 않는다. saveAll 은 파급 전체에 1회다(행마다 save 금지).
        List<com.pms.domain.PriceChangeLog> rows = capturePriceHistory();
        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(r -> r.getListingOption().getId())
                .containsExactlyInAnyOrder(50L, 51L);
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.getTargetType()).isEqualTo(com.pms.domain.PriceTargetType.LISTING_SELLING);
            assertThat(r.getReason()).isEqualTo(com.pms.domain.PriceChangeReason.PROPAGATION);
            assertThat(r.getNewPrice()).isEqualByComparingTo("10670");
        });
    }

    /**
     * 🔴 훅 위치 회귀: 마스터 수정 → 전파는 {@code regenerateAssets} 를 거치지 않고 이 seam 을 직접 부른다.
     * 훅이 재생성 안쪽에 있으면 그 경로가 통째로 빠진다.
     */
    @Test
    void testMasterEditPropagationRecorded() {
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터").build();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .status(com.pms.domain.ListingStatus.SELLING).masterProduct(master).build();
        given(masterProductOptionRepository.findByMasterProductId(1L)).willReturn(List.of());
        given(productListingOptionRepository.findByProductListingId(CELL_ID))
                .willReturn(List.of(autoOption(50L, "6000")));
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));

        // 2609_71: 이 옵션들은 마스터 옵션이 없다 = 구성품을 알 수 없다(원가 0, 기존 빈 BOM 과 같다).
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.UNMAPPED);

        service.recalculateOptionPrices(cell);

        assertThat(capturePriceHistory()).hasSize(1);
        // 재생성(썸네일·상세)은 이 경로에 없다 — 훅이 그 안쪽이 아니라는 증거.
        verify(generatedProductDataRepository, never()).save(any());
    }

    @Test
    void testChannelAddRecordsNothing() {
        // 채널 추가·임포트가 만드는 셀이 DRAFT 다 — 생성은 변동이 아니므로 이력이 0행이어야 한다.
        ProductListing draft = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .status(com.pms.domain.ListingStatus.DRAFT).build();
        given(productListingOptionRepository.findByProductListingId(CELL_ID))
                .willReturn(List.of(autoOption(50L, "6000")));
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));

        // 2609_71: 이 옵션들은 마스터 옵션이 없다 = 구성품을 알 수 없다(원가 0, 기존 빈 BOM 과 같다).
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.UNMAPPED);

        service.recalculateOptionPrices(draft);

        org.mockito.Mockito.verifyNoInteractions(priceChangeLogRepository);
    }

    // FEATURE_2610_26 / D53 ① ③: an ESM option gets both prices, each skipped on its own MANUAL_OVERRIDE, and the
    // Auction movement is recorded as its own target type.
    @Test
    @SuppressWarnings("unchecked")
    void recalculateOptionPrices_esm_setsBothPrices_skipsManualAuction_recordsAuctionHistory() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.ESM).name("셀")
                .status(com.pms.domain.ListingStatus.SELLING).build();
        ProductListingOption bothAuto = ProductListingOption.builder().id(50L).optionName("자동")
                .sellingPrice(new BigDecimal("6000")).priceSource(com.pms.domain.GeneratedContentSource.AUTO)
                .auctionSellingPrice(new BigDecimal("6500"))
                .auctionPriceSource(com.pms.domain.GeneratedContentSource.AUTO).build();
        ProductListingOption manualAuction = ProductListingOption.builder().id(51L).optionName("옥션 수동")
                .sellingPrice(new BigDecimal("6000")).priceSource(com.pms.domain.GeneratedContentSource.AUTO)
                .auctionSellingPrice(new BigDecimal("9990"))
                .auctionPriceSource(com.pms.domain.GeneratedContentSource.MANUAL_OVERRIDE).build();
        given(productListingOptionRepository.findByProductListingId(CELL_ID))
                .willReturn(List.of(bothAuto, manualAuction));
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));
        given(priceCalculator.calculateAuctionPrice(any(), any(), any())).willReturn(new BigDecimal("11980"));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.UNMAPPED);

        service.recalculateOptionPrices(cell);

        org.mockito.ArgumentCaptor<ProductListingOption> saved =
                org.mockito.ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues().get(0).getSellingPrice()).isEqualByComparingTo("10670");
        assertThat(saved.getAllValues().get(0).getAuctionSellingPrice()).isEqualByComparingTo("11980");
        assertThat(saved.getAllValues().get(1).getSellingPrice()).isEqualByComparingTo("10670");
        assertThat(saved.getAllValues().get(1).getAuctionSellingPrice()).isEqualByComparingTo("9990");
        verify(priceCalculator, times(1)).calculateAuctionPrice(any(), any(), any());

        org.mockito.ArgumentCaptor<List<com.pms.domain.PriceChangeLog>> rows =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(priceChangeLogRepository, times(2)).saveAll(rows.capture());
        assertThat(rows.getAllValues().get(1)).singleElement().satisfies(row -> {
            assertThat(row.getTargetType()).isEqualTo(com.pms.domain.PriceTargetType.LISTING_SELLING_AUCTION);
            assertThat(row.getListingOption().getId()).isEqualTo(50L);
            assertThat(row.getNewPrice()).isEqualByComparingTo("11980");
        });
    }

    // ---- detail-template preview + pin (2609_20) ----

    private DetailTemplate detailTemplate(Long id) {
        return DetailTemplate.builder().id(id).name("템플릿" + id).active(true).isDefault(false).build();
    }

    @Test
    void previewDetail_noTemplateId_usesResolvedTemplate() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(detailContentGenerator.generate(cell)).willReturn("<p>해석된 템플릿</p>");

        assertThat(service.previewDetail(CELL_ID, null).getHtml()).isEqualTo("<p>해석된 템플릿</p>");

        verify(detailContentGenerator, times(1)).generate(cell);
        // Non-persistent: nothing is read from or written to the assets row.
        org.mockito.Mockito.verifyNoInteractions(generatedProductDataRepository);
    }

    @Test
    void previewDetail_withTemplateId_rendersThatTemplate() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        DetailTemplate other = detailTemplate(7L);
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(detailTemplateRepository.findById(7L)).willReturn(Optional.of(other));
        given(detailContentGenerator.generate(cell, other)).willReturn("<p>대체 템플릿</p>");

        assertThat(service.previewDetail(CELL_ID, 7L).getHtml()).isEqualTo("<p>대체 템플릿</p>");

        verify(detailContentGenerator, times(1)).generate(cell, other);
        verify(detailContentGenerator, never()).generate(any(ProductListing.class));
        org.mockito.Mockito.verifyNoInteractions(generatedProductDataRepository);
    }

    @Test
    void previewDetail_unknownTemplate_throws404() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(detailTemplateRepository.findById(999L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.previewDetail(CELL_ID, 999L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    /** Cell + assets + option/BOM stubs shared by the updateDetailTemplate tests (regeneration runs for real). */
    private ProductListing pinnableCell() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(productListingRepository.save(any())).willAnswer(inv -> inv.getArgument(0));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(productImageLoader.load(any())).willReturn(new byte[]{7});
        return cell;
    }

    @Test
    void updateDetailTemplate_templateId_persistsAndRegenerates() {
        pinnableCell();
        GeneratedProductData existing = GeneratedProductData.builder()
                .id(88L).detailHtml("OLD").source(GeneratedContentSource.AUTO)
                .thumbnailSource(GeneratedContentSource.AUTO).build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(existing));
        given(detailTemplateRepository.findById(7L)).willReturn(Optional.of(detailTemplate(7L)));
        commonRenderStubs();

        GeneratedProductResponse response = service.updateDetailTemplate(CELL_ID, 7L);

        ArgumentCaptor<ProductListing> cellCaptor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(cellCaptor.capture());
        assertThat(cellCaptor.getValue().getDetailTemplate()).isNotNull();
        assertThat(cellCaptor.getValue().getDetailTemplate().getId()).isEqualTo(7L);
        // Regeneration ran once (thumbnail re-rendered) and the pin is echoed back.
        verify(thumbnailRenderer, times(1)).render(any(), any(), any());
        assertThat(response.getDetailTemplateId()).isEqualTo(7L);
    }

    @Test
    void updateDetailTemplate_nullTemplateId_clearsCellOverride() {
        ProductListing pinned = pinnableCell().toBuilder().detailTemplate(detailTemplate(7L)).build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(pinned));
        GeneratedProductData existing = GeneratedProductData.builder()
                .id(88L).detailHtml("OLD").source(GeneratedContentSource.AUTO)
                .thumbnailSource(GeneratedContentSource.AUTO).build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(existing));
        commonRenderStubs();

        GeneratedProductResponse response = service.updateDetailTemplate(CELL_ID, null);

        ArgumentCaptor<ProductListing> cellCaptor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(cellCaptor.capture());
        assertThat(cellCaptor.getValue().getDetailTemplate()).isNull();
        assertThat(response.getDetailTemplateId()).isNull();
        // null never looks a template up.
        org.mockito.Mockito.verifyNoInteractions(detailTemplateRepository);
    }

    @Test
    void updateDetailTemplate_notYetGenerated_throws404() {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateDetailTemplate(CELL_ID, 7L))
                .isInstanceOf(ResourceNotFoundException.class);

        // The cell is guarded before it is written.
        verify(productListingRepository, never()).save(any());
    }

    @Test
    void updateDetailTemplate_manualOverride_dropsOverrideToAuto() {
        pinnableCell();
        GeneratedProductData overridden = GeneratedProductData.builder()
                .id(88L).detailHtml("HAND EDITED").source(GeneratedContentSource.MANUAL_OVERRIDE)
                .thumbnailSource(GeneratedContentSource.AUTO).build();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.of(overridden));
        given(detailTemplateRepository.findById(7L)).willReturn(Optional.of(detailTemplate(7L)));
        commonRenderStubs();

        service.updateDetailTemplate(CELL_ID, 7L);

        // Two saves: the regenerate upsert (override guard preserved it) then the D7 drop back to AUTO.
        ArgumentCaptor<GeneratedProductData> dataCaptor = ArgumentCaptor.forClass(GeneratedProductData.class);
        verify(generatedProductDataRepository, times(2)).save(dataCaptor.capture());
        GeneratedProductData last = dataCaptor.getAllValues().get(1);
        assertThat(last.getSource()).isEqualTo(GeneratedContentSource.AUTO);
        assertThat(last.getDetailHtml()).isEqualTo("<p>운동화</p>");   // generator output, not the edit
    }

    /**
     * FEATURE_2610_21 D8 · D37: a collage resolved for the cell replaces the single photo — the collage renderer
     * draws the thumbnail with the cell's template and text bindings, and neither the master cover photo nor the
     * BOM photo is loaded.
     */
    @Test
    void regenerateAssets_collageResolved_rendersCollageInsteadOfPhoto() {
        MasterProduct master = MasterProduct.builder().id(1L).name("마스터")
                .sourceImageUrl("https://cdn/override.jpg").build();
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .masterProduct(master).build();
        Product second = Product.builder().id(10L).productName("양말").imageUrl("products/s.jpg").build();
        List<Product> products = List.of(product(), second);
        CollageLayout layout = CollageLayouts.initial(List.of(9L, 10L));

        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(cellBomResolver.forOption(any())).willReturn(CellBomResolver.Bom.of(
                List.of(new CellBomResolver.Line(1L, product(), 1))));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        given(thumbnailCollageResolver.resolve(cell))
                .willReturn(Optional.of(new ThumbnailCollageResolver.ResolvedCollage(layout, products)));
        given(channelTemplateResolver.resolveThumbnail(any())).willReturn(template());
        given(collageThumbnailRenderer.render(any(), any(), eq(layout), eq(products))).willReturn(new byte[]{5});
        given(imageStorageService.uploadBytes(any(), anyString(), anyString(), anyString()))
                .willReturn("thumbnails/collage.jpg");
        given(priceCalculator.calculatePrices(any(), any(), any()))
                .willReturn(new PriceCalculator.PriceResult(new BigDecimal("10670"), new BigDecimal("13340")));
        given(detailContentGenerator.generate(any())).willReturn("<p>운동화</p>");
        given(generatedProductDataRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        GeneratedProductData data = service.regenerateAssets(cell);

        verify(productImageLoader, never()).loadUrl(any());
        verify(productImageLoader, never()).load(any());
        verify(thumbnailRenderer, never()).render(any(), any(), any());
        ArgumentCaptor<ThumbnailTemplate> templateCaptor = ArgumentCaptor.forClass(ThumbnailTemplate.class);
        verify(collageThumbnailRenderer).render(templateCaptor.capture(), any(), eq(layout), eq(products));
        assertThat(templateCaptor.getValue().getId()).isEqualTo(3L);
        verify(imageStorageService).uploadBytes(eq(new byte[]{5}), anyString(), anyString(), eq("image/jpeg"));
        assertThat(data.getThumbnailUrl()).isEqualTo("thumbnails/collage.jpg");
        assertThat(data.getTemplateId()).isEqualTo(3L);
    }

    // ---- tags the market gets (FEATURE_2612_18 / D4 · D14) ----

    private ProductListing tagCell(Platform platform, String platformProductId) {
        ProductListing cell = ProductListing.builder().id(CELL_ID).platform(platform)
                .platformProductId(platformProductId).name("셀").build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of());
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());
        return cell;
    }

    @Test
    void getGenerated_splitsSentAndCutTags() {
        ProductListing cell = tagCell(Platform.COUPANG, null);
        given(listingChannelResolver.resolveOptional(Platform.COUPANG)).willReturn(Optional.empty());
        given(tagMergeService.masterTags(cell)).willReturn(List.of("b", "c"));
        given(tagMergeService.mergeTags(cell)).willReturn(List.of("a", "b", "c"));
        given(tagMergeService.resolveTags(cell)).willReturn(List.of("a", "b"));
        given(tagMergeService.tagLimit(Platform.COUPANG)).willReturn(2);

        GeneratedProductResponse response = service.getGenerated(CELL_ID);

        assertThat(response.getMasterTags()).containsExactly("b", "c");
        assertThat(response.getSentTags()).containsExactly("a", "b");
        assertThat(response.getCutTags()).containsExactly("c");
        assertThat(response.getTagLimit()).isEqualTo(2);
        assertThat(response.isTagsLockedOnMarket()).isFalse();
    }

    @Test
    void getGenerated_onMarketWithoutTagsOnUpdate_isLocked() {
        tagCell(Platform.LOTTEON, "LO555");
        ListingChannel channel = mock(ListingChannel.class);
        given(channel.sendsTagsOnUpdate()).willReturn(false);
        given(listingChannelResolver.resolveOptional(Platform.LOTTEON)).willReturn(Optional.of(channel));

        assertThat(service.getGenerated(CELL_ID).isTagsLockedOnMarket()).isTrue();
    }

    @Test
    void getGenerated_notOnMarket_isNotLocked() {
        tagCell(Platform.LOTTEON, null);
        ListingChannel channel = mock(ListingChannel.class);
        lenient().when(channel.sendsTagsOnUpdate()).thenReturn(false);
        given(listingChannelResolver.resolveOptional(Platform.LOTTEON)).willReturn(Optional.of(channel));

        assertThat(service.getGenerated(CELL_ID).isTagsLockedOnMarket()).isFalse();
    }

    @Test
    void getGenerated_onMarketWithoutAdapter_isNotLocked() {
        tagCell(Platform.NAVER, "N1");
        given(listingChannelResolver.resolveOptional(Platform.NAVER)).willReturn(Optional.empty());

        assertThat(service.getGenerated(CELL_ID).isTagsLockedOnMarket()).isFalse();
    }
}
