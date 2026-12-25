package com.pms.dto.response;

import com.pms.domain.GeneratedContentSource;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Auto-generated assets for a channel cell (FEATURE_2608_06 / 3b-2): thumbnail URL, detail HTML, its
 * source (AUTO / MANUAL_OVERRIDE, Step 2-2 · MARKET, FEATURE_2611_11 / D23), and the per-option selling prices computed by the margin
 * engine. Returned by regenerate/generated/detail-html endpoints.
 */
@Getter
@Builder(toBuilder = true)
public class GeneratedProductResponse {

    private Long productListingId;
    private String thumbnailUrl;
    private String detailHtml;
    private GeneratedContentSource source;
    /**
     * Origin of the thumbnail (25): AUTO = renderer output, MANUAL_OVERRIDE = user-uploaded image, MARKET = a market
     * photo (FEATURE_2611_11 / D7 — the screen shows 「마켓 이미지」).
     */
    private GeneratedContentSource thumbnailSource;
    /** This cell's channel-level field-value overrides (FEATURE_2608_06 / 12); null override → empty map. */
    private Map<String, String> fieldValues;
    /** This cell's channel raw tags (33); null → empty list. */
    private List<String> tags;
    /** De-duplicated master tags; empty without a master or when the cell uses the market's tags (FEATURE_2612_18 / D4). */
    private List<String> masterTags;
    /** Tags to send to the market = the merged list cut to {@code tagLimit} (FEATURE_2612_18 / D4). */
    private List<String> sentTags;
    /** Merged tags dropped by {@code tagLimit}, in order; empty when none is dropped (FEATURE_2612_18 / D4). */
    private List<String> cutTags;
    /** How many tags this market takes; 0 = it takes no search tags (FEATURE_2612_18 / D4). */
    private int tagLimit;
    /** true = already on the market and the market takes no tags on an update (FEATURE_2612_18 / D14). */
    private boolean tagsLockedOnMarket;
    /** This cell's channel-level shipping overrides (75); null → empty map. */
    private Map<String, String> shippingOverride;
    /**
     * Whether this cell's resolved shipping config (channel ?? master ?? account, 75) satisfies the
     * channel's register requirements (77) — the UI guards [마켓 등록] with it. {@code null} when the
     * platform has no adapter yet (no opinion, not a failure) or on a legacy/not-yet-generated response.
     */
    private Boolean shippingReady;
    /**
     * 이 셀에 지정된 상세 템플릿 id(2609_20/D12). null = 계정/테넌트 기본 상속. 해석된 템플릿 자체는
     * {@code GET /api/admin/product-listings/{id}/detail-template}.
     */
    private Long detailTemplateId;
    private List<OptionPrice> optionPrices;
    /**
     * FEATURE_2610_13 / D120: 1 when this 11st cell's re-price failed after a shipping save, else 0. Only the
     * shipping-override save fills it; every other endpoint returns 0.
     */
    private int priceRecalcFailedCount;

    @Getter
    @Builder
    public static class OptionPrice {
        private Long optionId;
        /** Channel option display name (matches MasterProductOption.name); lets the UI show the name
         *  without resolving optionId against the master's option list (different id space). */
        private String optionName;
        private BigDecimal sellingPrice;
        /** Per-channel active flag (42): only active options are pushed to the market. */
        private Boolean active;
        /** 87: the option exists on the marketplace, so the front locks its checkbox (it cannot be unchecked). */
        private Boolean onMarket;
        /** 102: per-channel stock override; null = inherit the master option's stock (effective = maxStock). */
        private Integer stockQuantity;
        /** 102/D5: upper bound for this option's channel stock = master stock ?? 9999; also the inherited value. */
        private int maxStock;
        /** 2609_19/D1: origin of sellingPrice — "AUTO" (calculated) or "MANUAL_OVERRIDE" (user-set for this
         *  channel). The price in {@code sellingPrice} is the effective one either way. */
        private String priceSource;
        /** FEATURE_2610_26 / D50: the Auction price of an ESM option ({@code sellingPrice} = Gmarket); null elsewhere. */
        private BigDecimal auctionSellingPrice;
        /** FEATURE_2610_26 / D50: origin of {@code auctionSellingPrice} ("AUTO" / "MANUAL_OVERRIDE"); null elsewhere. */
        private String auctionPriceSource;
        /** 2609_22/D3: origin of optionName — "AUTO" (follows the master option) or "MANUAL_OVERRIDE"
         *  (named for this channel). {@code optionName} is the effective name either way. */
        private String optionNameSource;
        /** 2609_22/D2: no master option behind this option → master propagation never touches it. */
        private Boolean channelOnly;
    }
}
