package com.pms.dto.response;

import com.pms.domain.MasterStockMode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
@Schema(description = "Master product response (Design 2)")
public class MasterProductResponse {

    @Schema(description = "Master product ID", example = "1")
    private Long id;

    @Schema(description = "Master product name (internal label)", example = "Galaxy S21 Bundle")
    private String name;

    @Schema(description = "Computed registration name (sellerProductName), single-fetch only; null on the list",
            nullable = true, example = "노브랜드 생수 x 6")
    private String registrationName;

    @Schema(description = "Base image override URL", nullable = true)
    private String sourceImageUrl;

    @Schema(description = "UI input field values (key -> value)")
    private Map<String, String> fieldValues;

    @Schema(description = "Master tag pool (33; deduped, folded into channel cells at push time)")
    private List<String> tags;

    @Schema(description = "Default delivery (CarrierRate) ID for the price engine", nullable = true)
    private Long defaultDeliveryId;

    @Schema(description = "Default box (Package) ID for the price engine", nullable = true)
    private Long defaultPackageId;

    @Schema(description = "옵션확인 suffix master-level override (69); null = inherit", nullable = true)
    private Boolean optionCheckSuffixEnabled;

    @Schema(description = "옵션확인 suffix custom text master-level override (69); null = inherit", nullable = true)
    private String optionCheckSuffix;

    @Schema(description = "Master-level shipping overrides (75; key -> string). Place keys are channel-level only.")
    private Map<String, String> shippingOverride;

    @Schema(description = "Component products (the master's product set)")
    private List<Component> components;

    @Schema(description = "Options (SKU variants)")
    private List<MasterOptionResponse> options;

    @Schema(description = "FEATURE_2610_13 / D120: 11st cells whose re-price failed after the master shipping save "
            + "(0 on every other endpoint)", example = "0")
    private int priceRecalcFailedCount;

    @Schema(description = "FEATURE_2612_03 / D17: stock mode (ALWAYS_STOCKED | ACTUAL)", example = "ALWAYS_STOCKED")
    private MasterStockMode stockMode;

    @Schema(description = "FEATURE_2612_03 / D47: sum of unshipped shortage units of this master (0 = no shortage)",
            example = "0")
    private int shortageUnits;

    @Schema(description = "FEATURE_2612_16 / D9: sold-out state computed from the stored column and the channel options (IN_STOCK | PARTIAL | SOLD_OUT | STOPPED)",
            example = "IN_STOCK", nullable = true)
    private String stockState;

    @Schema(description = "FEATURE_2612_12 / D30: marketplace account ids with a succeeded seller cancel the order sync has not read yet (single fetch only; null on the list and save responses)", nullable = true)
    private List<Long> cancelRequestedAccountIds;

    @Schema(description = "FEATURE_2612_16 / D6: channels with at least one sold-out option (list only, PARTIAL masters; empty for the other states; null on the single fetch and save responses)", nullable = true)
    private List<SoldOutChannelLine> soldOutChannels;

    @Getter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @Schema(description = "A component product of the master")
    public static class Component {

        @Schema(description = "Product ID", example = "3")
        private Long productId;

        @Schema(description = "Product name", example = "Galaxy S21")
        private String productName;

        // 100: raw stored value — the client (101) formats it. Never normalise null to "".
        @Schema(description = "Net content of the product (98) — raw stored string, unformatted",
                example = "320", nullable = true)
        private String netContent;

        @Schema(description = "Net content unit as stored: G/KG/L/ML", example = "G", nullable = true)
        private String netContentUnit;

        @Schema(description = "FEATURE_2612_13: the number of an integrated actual-stock product (null otherwise)",
                example = "4", nullable = true)
        private Integer unitStock;

        @Schema(description = "FEATURE_2612_13 / D28: the product keeps an actual stock", example = "false")
        private boolean actualStock;

        @Schema(description = "FEATURE_2612_13 / D2: one number per seller", example = "false")
        private boolean perSeller;

        @Schema(description = "FEATURE_2612_13 / D80 ②: per-seller numbers (empty otherwise)")
        private List<SellerStockLine> sellerStocks;

        @Schema(description = "FEATURE_2612_03 / D47: unshipped shortage units of this component (0 = no shortage)",
                example = "0")
        private int shortUnits;
    }
}
