package com.pms.dto.response;

import com.pms.domain.MasterProductOption;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.service.listing.ListingStockPolicy;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Response of the per-channel option endpoints (FEATURE_2608_06 / 42): the listing's full option set (active and
 * inactive) so the toggle UI can render everything, plus a listing-level {@code needsResync} flag.
 *
 * <p>{@code needsResync} is filled by the option writes; GET and the price write return {@code false}. The
 * set-active and name writes return {@code true} when this listing is already pushed ({@code status != DRAFT}) —
 * that change alone does not reach the market, so the front prompts a re-register/update. The stock write does the
 * same only for a platform without a stock push; a Coupang, LotteON, 11st or ESM listing sends the saved stock right
 * after the save and returns {@code false} (FEATURE_2611_19 / D7).</p>
 */
@Getter
@Builder
@Schema(description = "Full option set for a channel listing + needsResync flag")
public class ListingOptionsResponse {

    @Schema(description = "Product listing (cell) id", example = "1")
    private Long productListingId;

    @Schema(description = "Cell status", example = "DRAFT")
    private String status;

    @Schema(description = "True when the active-set change needs a market re-push (cell already SUBMITTED/SELLING)",
            example = "false")
    private boolean needsResync;

    @Schema(description = "Registration name (등록상품명): the listing's own stored name, else the automatic name for "
            + "this listing's current active options (67 · FEATURE_2611_11 / D15)", example = "노브랜드 생수 x 6")
    private String registrationName;

    @Schema(description = "Every option of the listing (active + inactive)")
    private List<OptionItem> options;

    @Getter
    @Builder
    @Schema(description = "One option: id/name/price + active + approval state")
    public static class OptionItem {

        @Schema(description = "Option id", example = "50")
        private Long optionId;

        @Schema(description = "Option name/label", example = "Size M")
        private String optionName;

        @Schema(description = "Selling price", example = "12999.99")
        private BigDecimal sellingPrice;

        @Schema(description = "Active on this channel (included in the market payload)", example = "true")
        private boolean active;

        @Schema(description = "Approval state (source of truth)", example = "APPROVED")
        private String approvalStatus;

        @Schema(description = "Per-channel stock override (102); null = inherit the master option's stock. "
                + "Effective value = stockQuantity ?? maxStock (derived — not sent separately).",
                nullable = true, example = "30")
        private Integer stockQuantity;

        @Schema(description = "Upper bound for this option's channel stock = master stock ?? 9999 (102/D5); "
                + "also the effective value while stockQuantity is null", example = "50")
        private int maxStock;

        @Schema(description = "Origin of the selling price (2609_19/D1): AUTO = calculated, "
                + "MANUAL_OVERRIDE = set by hand for this channel. sellingPrice is the effective price either way.",
                example = "AUTO")
        private String priceSource;

        @Schema(description = "FEATURE_2610_26 / D50: Auction selling price of an ESM option (sellingPrice = Gmarket); "
                + "null on every other platform", nullable = true, example = "13000.00")
        private BigDecimal auctionSellingPrice;

        @Schema(description = "FEATURE_2610_26 / D50: origin of auctionSellingPrice (AUTO / MANUAL_OVERRIDE); "
                + "null on every other platform", nullable = true, example = "AUTO")
        private String auctionPriceSource;

        @Schema(description = "Origin of the option name (2609_22/D3): AUTO = follows the master option, "
                + "MANUAL_OVERRIDE = named for this channel. optionName is the effective name either way.",
                example = "AUTO")
        private String optionNameSource;

        @Schema(description = "Channel-only option (2609_22/D2): no master option behind it, so master "
                + "propagation never touches it", example = "false")
        private boolean channelOnly;

        @Schema(description = "옵션 ID on the marketplace (Coupang vendorItemId, 2609_61). null until the "
                + "market approves the option — fetchStatus fills it, so a blank here is not an error.",
                nullable = true, example = "1234567890")
        private String platformOptionId;

        @Schema(description = "Master option this channel option is linked to (2609_22/D1 id axis); "
                + "null = channel-only option", nullable = true, example = "50")
        private Long masterOptionId;

        @Schema(description = "FEATURE_2612_13 / D75: sale pause (MASTER_SOLD_OUT | CHANNEL); null = on sale",
                nullable = true, example = "MASTER_SOLD_OUT")
        private String salePause;

        /**
         * {@code master} may be null (channel-only option, 2609_22/D2) → maxStock 9999.
         *
         * <p>⚠️ {@code masterOptionId} is read from the option's own FK, never from {@code master}: the
         * caller resolves {@code master} through a map that can miss on a legacy cell even when the FK is
         * set (see {@link #linkedMaster}). The FK is the axis.</p>
         */
        public static OptionItem from(ProductListingOption option, MasterProductOption master) {
            // FK id only — safe on a LAZY proxy (same reason as linkedMaster).
            MasterProductOption fk = option.getMasterProductOption();
            return OptionItem.builder()
                    .optionId(option.getId())
                    .optionName(option.getOptionName())
                    .sellingPrice(option.getSellingPrice())
                    .active(Boolean.TRUE.equals(option.getActive()))
                    .approvalStatus(option.getApprovalStatus() != null ? option.getApprovalStatus().name() : null)
                    .stockQuantity(option.getStockQuantity())
                    .maxStock(ListingStockPolicy.ceiling(master))
                    .priceSource(option.getPriceSource() != null ? option.getPriceSource().name() : null)
                    .auctionSellingPrice(option.getAuctionSellingPrice())
                    .auctionPriceSource(option.getAuctionPriceSource() != null
                            ? option.getAuctionPriceSource().name() : null)
                    .optionNameSource(option.getOptionNameSource() != null
                            ? option.getOptionNameSource().name() : null)
                    .channelOnly(option.isChannelOnly())
                    .platformOptionId(option.getPlatformOptionId())
                    .masterOptionId(fk != null ? fk.getId() : null)
                    .salePause(option.getSalePause() == null ? null : option.getSalePause().name())
                    .build();
        }
    }

    /**
     * @param masterOptionsById master options of this listing's master, keyed by <b>id</b> — the single
     *        master↔channel matching axis since 2609_22/D1 (never the option name). Empty map on a legacy
     *        cell without a master. Passed in (never queried here): a DTO mapper must not reach for a
     *        repository.
     */
    public static ListingOptionsResponse of(ProductListing listing, List<ProductListingOption> options,
                                            boolean needsResync, String registrationName,
                                            Map<Long, MasterProductOption> masterOptionsById) {
        return ListingOptionsResponse.builder()
                .productListingId(listing.getId())
                .status(listing.getStatus() != null ? listing.getStatus().name() : null)
                .needsResync(needsResync)
                .registrationName(registrationName)
                .options(options.stream()
                        .map(o -> OptionItem.from(o, linkedMaster(o, masterOptionsById)))
                        .toList())
                .build();
    }

    /**
     * The master option a cell option is linked to, or null for a channel-only option (2609_22/D2).
     * ⚠️ Reads the FK's id only — safe on a LAZY proxy.
     */
    private static MasterProductOption linkedMaster(ProductListingOption option,
                                                    Map<Long, MasterProductOption> byId) {
        MasterProductOption linked = option.getMasterProductOption();
        return linked == null ? null : byId.get(linked.getId());
    }
}
