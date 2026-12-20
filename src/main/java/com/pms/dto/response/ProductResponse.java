package com.pms.dto.response;

import com.pms.domain.Product;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Product response")
public class ProductResponse {

    @Schema(description = "Product ID", example = "1")
    private Long id;

    @Schema(description = "Barcode ID", example = "1234567890123")
    private String barcodeId;

    @Schema(description = "Brand name", example = "Samsung")
    private String brand;

    @Schema(description = "Price", example = "999.99")
    private BigDecimal price;

    @Schema(description = "Product name", example = "Galaxy S21")
    private String productName;

    /**
     * Purchase places in list order, with their CURRENT names (FEATURE_2609_76 / D3).
     *
     * <p>⚠️ nullable: {@link #of(Product)} does not fill it (no query there). Screens read null as "unknown",
     * an empty list as "none".</p>
     */
    @Schema(description = "Purchase places (id + current name), in list order")
    private List<PurchasePlaceRef> purchasePlaces;

    @Schema(description = "Unit of net content (KG, G, L, ML)", example = "KG")
    private String netContentUnit;

    @Schema(description = "Package height", example = "160mm")
    private String packageHeight;

    @Schema(description = "Package length", example = "75mm")
    private String packageLength;

    @Schema(description = "Package width", example = "8.9mm")
    private String packageWidth;

    @Schema(description = "Amount of product inside the package (mass or volume)", example = "170g")
    private String netContent;

    @Schema(description = "Piece count", example = "30")
    private Integer countQuantity;

    @Schema(description = "Piece count unit (개, 장, 매, 봉, 팩, 롤, 입)", example = "개")
    private String countUnit;

    @Schema(description = "Product description")
    private String description;

    @Schema(description = "Product image URL (filename)", example = "product_1_1234567890_abc123.jpg")
    private String imageUrl;

    @Schema(description = "Active status", example = "true")
    private Boolean active;

    /**
     * 이 물품이 연결된 판매채널(채널 셀) 수 — 「연결 현황」과 같은 정의 (2026-09-23).
     *
     * <p>⚠️ nullable: {@link #of(Product)} 같은 값 없는 매핑 경로에서는 채워지지 않는다. 화면은 null 을
     * 0 으로 읽지 말고 「-」 로 표시한다(모르는 것과 없는 것은 다르다).</p>
     */
    @Schema(description = "Number of channel listings linked to this product", example = "3")
    private Integer channelCount;

    /**
     * Stock ledger sum over all sellers, undecided-seller rows included (FEATURE_2612_14 D15).
     *
     * <p>⚠️ nullable: only the product list fills it; every other response leaves it null and screens show
     * 「-」 for null. This is not the sellable quantity.</p>
     */
    @Schema(description = "Sum of the stock ledger over all sellers (list only)", example = "12")
    private Long totalOnHand;

    @Schema(description = "Created timestamp", example = "2024-01-01T00:00:00")
    private LocalDateTime createdDate;

    @Schema(description = "Last updated timestamp", example = "2024-01-01T00:00:00")
    private LocalDateTime modifiedDate;

    public static ProductResponse of(Product product) {
        return ProductResponse.builder()
                .id(product.getId())
                .barcodeId(product.getBarcodeId())
                .brand(product.getBrand())
                .price(product.getPrice())
                .productName(product.getProductName())
                .netContentUnit(product.getNetContentUnit())
                .packageHeight(product.getPackageHeight())
                .packageLength(product.getPackageLength())
                .packageWidth(product.getPackageWidth())
                .netContent(product.getNetContent())
                .countQuantity(product.getCountQuantity())
                .countUnit(product.getCountUnit())
                .description(product.getDescription())
                .imageUrl(product.getImageUrl())
                .active(product.getActive())
                .createdDate(product.getCreatedAt())
                .modifiedDate(product.getUpdatedAt())
                .build();
    }
}
