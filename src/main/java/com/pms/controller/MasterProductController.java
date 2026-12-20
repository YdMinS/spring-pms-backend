package com.pms.controller;

import com.pms.domain.Platform;
import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.CategoryAttributesRequest;
import com.pms.dto.request.ImportProductImagesRequest;
import com.pms.dto.request.MasterCategoryRequest;
import com.pms.dto.request.MasterCompositionRequest;
import com.pms.dto.request.MasterFromChannelPreviewRequest;
import com.pms.dto.request.MasterOptionRequest;
import com.pms.dto.request.MasterPlatformCategoryRequest;
import com.pms.dto.request.MasterProductQuery;
import com.pms.dto.request.MasterProductRequest;
import com.pms.dto.request.MasterProductUpdateRequest;
import com.pms.dto.request.MasterSourceImageRequest;
import com.pms.dto.request.OptionCheckSuffixRequest;
import com.pms.dto.request.MasterZoneImagesRequest;
import com.pms.dto.request.ShippingForceApplyRequest;
import com.pms.dto.request.ShippingOverrideRequest;
import com.pms.dto.request.TagsRequest;
import com.pms.dto.response.ApplyOptionNamesResponse;
import com.pms.dto.response.CategoryMetaResponse;
import com.pms.dto.response.ChannelSyncPreviewResponse;
import com.pms.dto.response.ListingMatrixResponse;
import com.pms.dto.response.MasterCategoryResponse;
import com.pms.dto.response.MasterChannelOptionsResponse;
import com.pms.dto.response.MasterFromChannelPreviewResponse;
import com.pms.dto.response.MasterOptionResponse;
import com.pms.dto.response.MasterPlatformCategoryResponse;
import com.pms.dto.response.MasterProductByAnyComponentResponse;
import com.pms.dto.response.MasterProductByComponentsResponse;
import com.pms.dto.response.MasterProductImageResponse;
import com.pms.dto.response.MasterProductResponse;
import com.pms.dto.response.MasterStockStateCountsResponse;
import com.pms.dto.response.ShippingForceApplyResponse;
import com.pms.service.CategoryMetaService;
import com.pms.service.MasterPlatformCategoryService;
import com.pms.service.MasterProductImageService;
import com.pms.service.MasterProductService;
import com.pms.service.listing.MasterDeleteService;
import com.pms.service.listing.MasterFromChannelService;
import com.pms.service.listing.MasterPropagationService;
import com.pms.service.listing.shipping.ElevenstShippingRepricer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Master product definition (CRUD + options) + channel coverage matrix (FEATURE_2608_06 / 3a, 3b-1).
 *
 * <p>All endpoints are ADMIN-only via the global {@code /api/admin/**} rule (SecurityConfig) — no
 * per-method {@code @PreAuthorize}. Tenant scoping is enforced in the service (tenant-filtered reads).</p>
 */
@RestController
@RequestMapping("/api/admin/master-products")
@RequiredArgsConstructor
@Tag(name = "Master Product", description = "Master product + coverage matrix API (ADMIN only)")
public class MasterProductController {

    private final MasterProductService masterProductService;
    private final MasterProductImageService masterProductImageService;
    private final CategoryMetaService categoryMetaService;
    private final MasterPlatformCategoryService masterPlatformCategoryService;
    private final MasterFromChannelService masterFromChannelService;
    private final MasterDeleteService masterDeleteService;
    /** 2609_64/D12: asset regeneration is triggered here, after the composition save has committed. */
    private final MasterPropagationService masterPropagationService;
    /** FEATURE_2610_13 / D117 · D123: 11st re-price after a shipping save has committed. */
    private final ElevenstShippingRepricer elevenstShippingRepricer;

    /**
     * Paged master list (110). {@code @ParameterObject} makes springdoc expand {@link MasterProductQuery}
     * into individual query parameters in swagger-ui (without it the object renders as a body schema).
     */
    @GetMapping
    @Operation(summary = "List master products",
            description = "활성 마스터 목록(페이징). page(0-indexed, 기본 0) / size(기본 25, 최대 100으로 clamp) / "
                    + "sort(`필드,방향` — 허용 필드: createdAt, 기본 `createdAt,desc`, 허용 외 필드는 400) / "
                    + "search(마스터 이름 부분일치·대소문자 무시 / 상품 ID·옵션 ID 완전일치) / stockState(IN_STOCK · PARTIAL · SOLD_OUT · STOPPED, 없으면 전체). 응답 data 는 Page 객체 "
                    + "(content/totalElements/totalPages/number/size).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<Page<MasterProductResponse>>> getMasterProducts(
            @ParameterObject @ModelAttribute MasterProductQuery query) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.getMasterProducts(query)));
    }

    /** Tab counts of the master list (FEATURE_2612_04 / D13 · R4). Literal path — beats {@code /{id}}. */
    @GetMapping("/stock-state-counts")
    @Operation(summary = "Count master products per stock tab",
            description = "탭 5개의 마스터 수. search 는 목록과 같은 검색어(없으면 전체).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockStateCountsResponse>> getStockStateCounts(
            @RequestParam(value = "search", required = false) String search) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.getStockStateCounts(search)));
    }

    /**
     * Duplicate check for the create screen (2609_46). Declared before {@code /{id}} for readability —
     * the literal path always beats the template in Spring's pattern comparator either way.
     */
    @GetMapping("/by-components")
    @Operation(summary = "Find master products built from the exact same component set",
            description = "구성상품(물품) 조합이 **정확히 같은** 마스터를 돌려준다. 순서 무관, 부분집합·상위집합은 "
                    + "다른 마스터로 보고 제외한다. 없으면 빈 배열.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<List<MasterProductByComponentsResponse>>> findByComponents(
            @RequestParam("productIds") List<Long> productIds) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.findByComponents(productIds)));
    }

    /**
     * 「마켓 상품으로 시작」 의 후보 마스터(2609_79 / UX D74·D79): 고른 물품이 <b>하나라도</b> 들어간 마스터 전부 +
     * 그 마스터의 구성상품 조합. {@code /by-components}(정확히 같은 조합)와 다른 질문이다.
     */
    @GetMapping("/by-any-component")
    @Operation(summary = "Find master products that contain at least one of the given products",
            description = "고른 물품 중 **하나라도** 구성상품으로 들어간 마스터를 전부 돌려준다(부분 겹침 포함). "
                    + "마스터마다 구성상품 조합(물품 id·이름)을 함께 싣는다. id 오름차순, 없으면 빈 배열.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<List<MasterProductByAnyComponentResponse>>> findByAnyComponent(
            @RequestParam("productIds") List<Long> productIds) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.findByAnyComponent(productIds)));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get master product by ID")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductResponse>> getMasterProduct(@PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.getMasterProduct(id)));
    }

    @GetMapping("/{id}/matrix")
    @Operation(summary = "Get channel coverage matrix for a master product")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<ListingMatrixResponse>> getMatrix(@PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.getMatrix(id)));
    }

    @GetMapping("/{id}/channel-options")
    @Operation(summary = "Every channel cell's options for this master (ids included)",
            description = "이 마스터에 연결된 채널 셀을 전부 내려준다 — 셀의 상품 ID/상태 + 셀마다 옵션 전체"
                    + "(비활성·채널 전용 포함, 옵션 ID 포함). 셀마다 따로 조회하지 않기 위한 집계 조회다. "
                    + "상품 ID·옵션 ID 는 승인 전에는 비어 있다(오류가 아니다). 정렬·필터는 하지 않는다. "
                    + "채널 이름(판매자·플랫폼·계정)은 매트릭스 조회에 있다.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterChannelOptionsResponse>> getChannelOptions(@PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.getChannelOptions(id)));
    }

    @GetMapping("/{id}/channel-sync-preview")
    @Operation(summary = "채널에 반영할 항목 미리보기(읽기 전용)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<ChannelSyncPreviewResponse>> previewChannelSync(@PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.previewChannelSync(id)));
    }

    @PostMapping
    @Operation(summary = "Create master product (options included = atomic create)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductResponse>> createMasterProduct(
            @Valid @RequestBody MasterProductRequest request) {
        MasterProductResponse response = masterProductService.createMasterProduct(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ResponseDTO.success(response));
    }

    // ---------------------------------------------------------------- master from a marketplace product (2609_45)

    @PostMapping("/from-channel/preview")
    @Operation(summary = "Preview a marketplace product before creating a master product from it",
            description = "마켓 상품 id 하나로 옵션·카테고리·속성을 조회한다. 읽기 전용 — 저장 0회.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterFromChannelPreviewResponse>> previewMasterFromChannel(
            @Valid @RequestBody MasterFromChannelPreviewRequest request) {
        // 200, not 201 — nothing is created here.
        return ResponseEntity.ok(ResponseDTO.success(masterFromChannelService.preview(request)));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Update master product content (name/fieldValues/active/components)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductResponse>> updateMasterProduct(
            @PathVariable Long id, @Valid @RequestBody MasterProductUpdateRequest request) {
        MasterProductResponse body = masterProductService.updateMasterProduct(id, request);
        // 🔴 FEATURE_2612_13 / D84: regeneration runs AFTER the master save has committed, as in updateComposition (2609_64/D12) —
        // propagateOne opens REQUIRES_NEW per cell and must not wait on the rows the save still holds. Failures are only counted.
        masterPropagationService.propagate(id);
        return ResponseEntity.ok(ResponseDTO.success(body));
    }

    @PutMapping("/{id}/composition")
    @Operation(summary = "Replace the master's component set and its full option list atomically (2609_64)",
            description = "구성상품 집합과 옵션 전체를 한 트랜잭션에서 교체한다. 요청에 없는 기존 옵션은 삭제되고, "
                    + "`optionId` 가 없는 항목은 새로 만들어진다. 마켓에 등록된 옵션의 이름 변경·삭제는 400 "
                    + "(수량 변경은 허용). 저장이 끝난 뒤 자동생성 자산 재생성이 돌지만, 그 실패는 200 을 바꾸지 않는다.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductResponse>> updateComposition(
            @PathVariable Long id, @Valid @RequestBody MasterCompositionRequest request) {
        MasterProductResponse body = masterProductService.updateComposition(id, request);
        // 🔴 2609_64/D12: asset regeneration runs AFTER the save has committed. propagateOne opens its own
        // REQUIRES_NEW transaction per cell — called inside the save it would block on the rows that save
        // still holds (BOM, option price, needsMarketSync) and would read the pre-change composition,
        // rebuilding the detail HTML and prices from the OLD component set.
        // Per-cell failures are swallowed and only counted, so a failed regeneration still returns 200.
        masterPropagationService.propagate(id);
        // The body is the one captured at save time — the screen navigates to the detail and re-reads there.
        return ResponseEntity.ok(ResponseDTO.success(body));
    }

    @PatchMapping("/{id}/tags")
    @Operation(summary = "Replace the master product's tag pool (33; deduped, empty clears)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductResponse>> updateTags(
            @PathVariable Long id, @Valid @RequestBody TagsRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.updateTags(id, request.getTags())));
    }

    @PutMapping("/{id}/registration-name-suffix")
    @Operation(summary = "Set the master-level 옵션확인 suffix override (69; replace, null = inherit)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<Void>> updateRegistrationNameSuffix(
            @PathVariable Long id, @Valid @RequestBody OptionCheckSuffixRequest request) {
        masterProductService.updateRegistrationNameSuffix(id, request);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }

    @PatchMapping("/{id}/shipping-override")
    @Operation(summary = "Replace the master-level shipping overrides (75; place keys dropped, empty clears)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductResponse>> updateShippingOverride(
            @PathVariable Long id, @RequestBody ShippingOverrideRequest request) {
        MasterProductResponse body = masterProductService.updateShippingOverride(id, request.getOverride());
        // D117 · D123: re-price this master's 11st cells AFTER the save has committed, one transaction per cell.
        // A failed cell keeps its old prices and is only counted (D120) — the saved shipping stays.
        int failed = elevenstShippingRepricer.repriceMaster(id);
        return ResponseEntity.ok(ResponseDTO.success(body.toBuilder().priceRecalcFailedCount(failed).build()));
    }

    @PostMapping("/{id}/shipping-override/apply-to-channels")
    @Operation(summary = "Overwrite the selected channels' shipping settings with the master's "
            + "(77/79; body optional, no listingIds = every channel except those using the market shipping values; "
            + "place keys kept)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<ShippingForceApplyResponse>> applyShippingOverrideToChannels(
            @PathVariable Long id, @RequestBody(required = false) ShippingForceApplyRequest request) {
        List<Long> changed = masterProductService.applyShippingOverrideToChannels(
                id, request == null ? null : request.getListingIds());
        // D117 · D123: only the cells whose shipping really changed are re-priced (11st ones), after the commit.
        int failed = elevenstShippingRepricer.repriceListings(changed);
        return ResponseEntity.ok(ResponseDTO.success(ShippingForceApplyResponse.builder()
                .affectedChannels(changed.size()).priceRecalcFailedCount(failed).build()));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Hard-delete a master product (children + unregistered channels; 409 while a "
            + "channel is on the market)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<Void>> deleteMasterProduct(@PathVariable Long id) {
        masterDeleteService.deleteMaster(id);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }

    @PostMapping(value = "/{id}/image", consumes = "multipart/form-data")
    @Operation(summary = "Upload a base-image override (sets sourceImageUrl)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductResponse>> uploadImage(
            @PathVariable Long id, @RequestParam("file") MultipartFile file) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.uploadMasterImage(id, file)));
    }

    @PostMapping("/{id}/options")
    @Operation(summary = "Create master option (validates component coverage)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterOptionResponse>> createOption(
            @PathVariable Long id, @Valid @RequestBody MasterOptionRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.createOption(id, request)));
    }

    @PatchMapping("/{id}/options/{optionId}")
    @Operation(summary = "Update master option (items replace whole set + re-validate)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterOptionResponse>> updateOption(
            @PathVariable Long id, @PathVariable Long optionId, @Valid @RequestBody MasterOptionRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.updateOption(id, optionId, request)));
    }

    @PostMapping("/{id}/options/apply-names")
    @Operation(summary = "Reset every channel option of this master to the master option's name "
            + "(2609_22/D4; channel-only options are skipped)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<ApplyOptionNamesResponse>> applyMasterOptionNames(@PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.applyMasterOptionNames(id)));
    }

    @DeleteMapping("/{id}/options/{optionId}")
    @Operation(summary = "Delete master option")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<Void>> deleteOption(
            @PathVariable Long id, @PathVariable Long optionId) {
        masterProductService.deleteOption(id, optionId);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }

    // ---------------------------------------------------------------- standard category (single, 44)

    @PutMapping("/{id}/category")
    @Operation(summary = "Set the master's single standard category")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterCategoryResponse>> setCategory(
            @PathVariable Long id, @Valid @RequestBody MasterCategoryRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.setCategory(id, request)));
    }

    @GetMapping("/{id}/category")
    @Operation(summary = "Get the master's standard category (null fields if unset)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterCategoryResponse>> getCategory(@PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductService.getCategory(id)));
    }

    // ---------------------------------------------------------------- own platform category (2610_12 / D40)

    @GetMapping("/{id}/platform-categories")
    @Operation(summary = "List the master's own platform categories (개별 지정, one per platform)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<List<MasterPlatformCategoryResponse>>> getPlatformCategories(
            @PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterPlatformCategoryService.getAll(id)));
    }

    @PutMapping("/{id}/platform-categories")
    @Operation(summary = "Upsert the master's own platform category for a platform")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterPlatformCategoryResponse>> upsertPlatformCategory(
            @PathVariable Long id, @Valid @RequestBody MasterPlatformCategoryRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterPlatformCategoryService.upsert(id, request)));
    }

    @DeleteMapping("/{id}/platform-categories/{platform}")
    @Operation(summary = "Delete the master's own platform category (back to the standard category)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<Void> deletePlatformCategory(@PathVariable Long id, @PathVariable String platform) {
        masterPlatformCategoryService.delete(id, Platform.from(platform));
        return ResponseEntity.noContent().build();
    }

    // ---------------------------------------------------------------- category meta (47)

    @GetMapping("/{id}/category-meta")
    @Operation(summary = "Get the (platform × category) required-attribute/notice schema + master values")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<CategoryMetaResponse>> getCategoryMeta(
            @PathVariable Long id, @RequestParam String platform) {
        return ResponseEntity.ok(ResponseDTO.success(categoryMetaService.getMeta(id, Platform.from(platform))));
    }

    @PatchMapping("/{id}/category-attributes")
    @Operation(summary = "Store master-level category attribute + notice values (no regeneration)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<Void>> updateCategoryAttributes(
            @PathVariable Long id, @RequestBody CategoryAttributesRequest request) {
        categoryMetaService.updateCategoryAttributes(id, request.getAttributes(), request.getNotices(),
                request.getNoticeGroup());
        return ResponseEntity.ok(ResponseDTO.success(null));
    }

    // ---------------------------------------------------------------- image pool + field mapping (37)

    @PostMapping(value = "/{id}/images", consumes = "multipart/form-data")
    @Operation(summary = "Upload an image into the master's pool")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductImageResponse>> uploadToPool(
            @PathVariable Long id, @RequestParam("file") MultipartFile file) {
        MasterProductImageResponse response = masterProductImageService.uploadToPool(id, file);
        return ResponseEntity.status(HttpStatus.CREATED).body(ResponseDTO.success(response));
    }

    @PostMapping("/{id}/images/import")
    @Operation(summary = "Import product image slots into the pool as reference entries (live-links)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<List<MasterProductImageResponse>>> importProductImages(
            @PathVariable Long id, @Valid @RequestBody ImportProductImagesRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(
                masterProductImageService.importProductImages(id, request.getProductImageIds())));
    }

    @GetMapping("/{id}/images")
    @Operation(summary = "List the master's pool images (with mapping state)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<List<MasterProductImageResponse>>> listPool(@PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterProductImageService.listPool(id)));
    }

    @DeleteMapping("/{id}/images/{imageId}")
    @Operation(summary = "Remove a pool image (and its mappings)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<Void> removeFromPool(@PathVariable Long id, @PathVariable Long imageId) {
        masterProductImageService.removeFromPool(id, imageId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{id}/zones/{zoneId}/images")
    @Operation(summary = "Set a zone's mapped images: detail zone or thumbnail template group (ordered; empty clears)")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<List<MasterProductImageResponse>>> setZoneImages(
            @PathVariable Long id, @PathVariable String zoneId,
            @Valid @RequestBody MasterZoneImagesRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(
                masterProductImageService.setZoneImages(id, zoneId, request.getImageIds())));
    }

    @PutMapping("/{id}/source-image")
    @Operation(summary = "Set (imageId) or clear (null) the master's cover photo")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterProductImageResponse>> setSourceImage(
            @PathVariable Long id, @RequestBody MasterSourceImageRequest request) {
        MasterProductImageResponse response = masterProductImageService.setSourceImage(id, request.getImageId());
        // imageId != null → 200 with the set cover image; imageId == null (cleared) → 204.
        return response == null
                ? ResponseEntity.noContent().build()
                : ResponseEntity.ok(ResponseDTO.success(response));
    }
}
