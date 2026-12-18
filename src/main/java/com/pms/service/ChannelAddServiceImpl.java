package com.pms.service;

import com.pms.domain.GeneratedContentSource;
import com.pms.domain.ListingStatus;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.Platform;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.Seller;
import com.pms.dto.request.BatchChannelAddRequest;
import com.pms.dto.request.ChannelAddRequest;
import com.pms.dto.response.BatchChannelAddResponse;
import com.pms.dto.response.ChannelAddResponse;
import com.pms.exception.DuplicateChannelException;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.CategoryMappingRepository;
import com.pms.repository.MasterPlatformCategoryRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.repository.SellerRepository;
import com.pms.service.listing.ListingOptionNames;
import com.pms.service.masterstock.NewChannelOptionStock;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Channel add (FEATURE_2608_06 / 15). See {@link ChannelAddService}.
 *
 * <p>{@code addChannel} copies <em>all</em> of the master's options (the master is the single option
 * universe — no subset selection) into a new DRAFT cell, then reuses the {@link ListingAssetService#regenerateAssets}
 * seam. It runs as {@code REQUIRES_NEW} so the copy + regenerate are atomic per cell <em>and</em> so the batch
 * path ({@link #addChannelsBatch}) gets per-cell transaction isolation: each target commits or rolls back
 * independently, and one failure never marks a shared transaction rollback-only.</p>
 *
 * <p>Options are copied with a placeholder {@code sellingPrice} (the NOT-NULL column is filled by regenerate
 * before commit) and a null {@code platformOptionId} (issued by 3c). FEATURE_2610_13 / D66: an 11st cell's option
 * name is the 11st-safe form of the master name.</p>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ChannelAddServiceImpl implements ChannelAddService {

    private static final Logger log = LoggerFactory.getLogger(ChannelAddServiceImpl.class);

    private final MasterProductRepository masterProductRepository;
    private final MasterProductOptionRepository masterProductOptionRepository;
    private final ProductListingRepository productListingRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    private final SellerRepository sellerRepository;
    private final CategoryMappingRepository categoryMappingRepository;
    private final MasterPlatformCategoryRepository masterPlatformCategoryRepository;
    private final ListingAssetService listingAssetService;
    private final NewChannelOptionStock newChannelOptionStock;

    /**
     * Self proxy so the batch loop reaches {@link #addChannel} through the {@code REQUIRES_NEW} advice (a direct
     * self-invocation would bypass the proxy → no new transaction per cell → no partial-success isolation).
     */
    @Autowired
    @Lazy
    private ChannelAddService self;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ChannelAddResponse addChannel(Long masterProductId, ChannelAddRequest request) {
        // --- validation (MUST-KEEP) ---
        Platform platform = Platform.from(request.getPlatform());
        MasterProduct master = masterProductRepository.findScopedById(masterProductId)
                .orElseThrow(() -> new ResourceNotFoundException("MasterProduct", masterProductId));
        if (Boolean.FALSE.equals(master.getActive())) {
            throw new IllegalArgumentException("비활성 마스터");
        }

        if (productListingRepository.existsByMasterProductIdAndSellerIdAndPlatform(
                masterProductId, request.getSellerId(), platform)) {
            throw new DuplicateChannelException();
        }

        // The master is the single option universe → copy all of its options (no subset selection).
        List<MasterProductOption> masterOptions = masterProductOptionRepository.findByMasterProductId(masterProductId);
        if (masterOptions.isEmpty()) {
            throw new IllegalArgumentException("옵션 없는 마스터");
        }

        Seller seller = sellerRepository.findById(request.getSellerId())
                .orElseThrow(() -> new ResourceNotFoundException("Seller", request.getSellerId()));

        // Category/delivery/box are derived from the master (13). Standard category = master.category (44), and
        // the platform code is resolved from the master's own platform category (FEATURE_2610_12 / D41) or else
        // CategoryMapping — pre-validate both before creating the cell so an un-mappable channel is blocked
        // (SSOT §4). delivery/box are checked by the reused regenerate seam. The cell's own
        // category/delivery/package columns stay null (deprecated).
        if (master.getCategory() == null) {
            throw new IllegalArgumentException("표준 카테고리 미설정");
        }
        if (!categoryMappingRepository.existsByCategoryIdAndPlatform(
                master.getCategory().getId(), platform)
                && !masterPlatformCategoryRepository.existsByMasterProductIdAndPlatform(masterProductId, platform)) {
            throw new IllegalArgumentException(platform + " 카테고리 매핑 미설정");
        }

        NewChannelOptionStock.Baseline baseline = newChannelOptionStock.before(masterProductId);

        // --- copy: master options → listing options (구성품은 마스터 옵션이 갖는다, 2609_71) ---
        ProductListing cell = productListingRepository.save(ProductListing.builder()
                .masterProduct(master)
                .seller(seller)
                .platform(platform)
                .platformProductId(null)              // no market id until 3c push
                .name(master.getName())
                .status(ListingStatus.DRAFT)
                .build());

        for (MasterProductOption masterOption : masterOptions) {
            productListingOptionRepository.save(ProductListingOption.builder()
                    .productListing(cell)
                    // 🔴 2609_22/D1: the master↔cell link is this FK, not the name. Omitting it would make every
                    // option of a new channel "channel-only" (D2) — silently skipped by propagation, price
                    // recalculation and the stock clamp for ever.
                    .masterProductOption(masterOption)
                    // 2610_13/D66 · 2610_26/D26: an 11st cell stores the 11st-safe form of the master name, an
                    // ESM cell its 50-byte cut.
                    .optionName(ListingOptionNames.nameForCell(cell, masterOption.getName()))
                    .sellingPrice(BigDecimal.ZERO)    // placeholder; regenerate fills the real price below
                    // 2610_26/D50: an ESM option starts its Auction price the same way (regenerate fills it).
                    .auctionSellingPrice(cell.getPlatform() == Platform.ESM ? BigDecimal.ZERO : null)
                    .auctionPriceSource(cell.getPlatform() == Platform.ESM ? GeneratedContentSource.AUTO : null)
                    .platformOptionId(null)           // issued by 3c
                    .build());
        }
        // Flush so the reused seam reads the copied options.
        productListingRepository.flush();

        // --- auto-generate (reuse 3b-2 seam; margin/box/delivery unset → 400 rolls back) ---
        listingAssetService.regenerateAssets(cell);

        // FEATURE_2612_13 / D81: an ACTUAL master computes and sends the new channel's options; a fully sold-out master pauses them too.
        newChannelOptionStock.after(baseline, List.of());

        return ChannelAddResponse.builder()
                .productListingId(cell.getId())
                .status(ListingStatus.DRAFT.name())
                .generated(listingAssetService.getGenerated(cell.getId()))
                .build();
    }

    /**
     * ⚠️ NOT_SUPPORTED: the class default is {@code @Transactional(readOnly=true)}, but the batch orchestrator
     * must run with no surrounding transaction so each {@link #addChannel} opens its own {@code REQUIRES_NEW}
     * boundary. A single wrapping transaction would go rollback-only on the first caught exception and block the
     * later successful commits (no partial success). This method just loops and aggregates.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public BatchChannelAddResponse addChannelsBatch(Long masterProductId, BatchChannelAddRequest request) {
        List<BatchChannelAddResponse.Result> results = new ArrayList<>();
        int succeeded = 0, failed = 0;
        for (BatchChannelAddRequest.Target target : request.getTargets()) {
            ChannelAddRequest single = ChannelAddRequest.builder()
                    .sellerId(target.getSellerId()).platform(target.getPlatform()).build();
            try {
                // Through the self proxy → REQUIRES_NEW: independent commit per cell.
                ChannelAddResponse added = self.addChannel(masterProductId, single);
                results.add(BatchChannelAddResponse.Result.builder()
                        .sellerId(target.getSellerId()).platform(target.getPlatform())
                        .success(true).productListingId(added.getProductListingId()).build());
                succeeded++;
            } catch (Exception e) {
                // Isolate: a failed target must not abort the remaining targets.
                results.add(BatchChannelAddResponse.Result.builder()
                        .sellerId(target.getSellerId()).platform(target.getPlatform())
                        .success(false).errorMessage(e.getMessage()).build());
                failed++;
                log.warn("[CHANNEL-ADD-BATCH] masterId={} sellerId={} platform={} add failed: {}",
                        masterProductId, target.getSellerId(), target.getPlatform(), e.getMessage());
            }
        }
        return BatchChannelAddResponse.builder()
                .requested(request.getTargets().size())
                .succeeded(succeeded).failed(failed).results(results).build();
    }
}
