package com.pms.repository;

import com.pms.domain.ProductListingOption;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Repository for ProductListingOption entity.
 *
 * Provides CRUD operations and custom queries for product listing options.
 */
@Repository
public interface ProductListingOptionRepository extends JpaRepository<ProductListingOption, Long> {

    /**
     * Find all options for a specific product listing.
     *
     * @param productListingId ID of the parent ProductListing
     * @return List of ProductListingOption entities
     */
    List<ProductListingOption> findByProductListingId(Long productListingId);

    /**
     * Scalar read of the active option stocks of one listing — always hits the DB, never the persistence context
     * (FEATURE_2612_04 / R6 · D23).
     */
    @Query("select o.stockQuantity from ProductListingOption o "
            + "where o.productListing.id = :listingId and o.active = true")
    List<Integer> findActiveStocksByListingId(@Param("listingId") Long listingId);

    /**
     * The options of the given masters that count for the sold-out state (FEATURE_2612_16 / D7): active, on a listing
     * that is not DRAFT. Listing, seller and master option come along; listing id order, then option id order.
     */
    @Query("select o from ProductListingOption o join fetch o.productListing l join fetch l.seller "
            + "left join fetch o.masterProductOption "
            + "where l.masterProduct.id in :masterIds and o.active = true "
            + "and l.status <> com.pms.domain.ListingStatus.DRAFT "
            + "order by l.id asc, o.id asc")
    List<ProductListingOption> findCountedByMasterIdIn(@Param("masterIds") Collection<Long> masterIds);

    /**
     * Batch-fetch options for several listings at once (coverage matrix selling-price lookup, N+1 guard).
     *
     * @param productListingIds IDs of the parent ProductListings
     * @return List of ProductListingOption entities across all given listings
     */
    List<ProductListingOption> findByProductListingIdIn(Collection<Long> productListingIds);

    /**
     * Find an option by platform option ID.
     *
     * @param platformOptionId Platform-specific option ID
     * @return Optional containing the ProductListingOption if found
     */
    Optional<ProductListingOption> findByPlatformOptionId(String platformOptionId);

    /**
     * Check if an option exists with the given platform option ID.
     *
     * @param platformOptionId Platform-specific option ID
     * @return true if exists, false otherwise
     */
    boolean existsByPlatformOptionId(String platformOptionId);

    /**
     * The option an 11st order line was sold as (FEATURE_2610_17 / D17): our option id read from the order's
     * {@code sellerStockCd}, accepted only when it belongs to an 11st listing of the same sales channel (the
     * account's seller) whose 11st product number is the order's {@code prdNo}.
     *
     * @return empty when the id belongs to another channel, another platform or another 11st product
     */
    @Query("select o from ProductListingOption o join o.productListing l, MarketplaceAccount a "
            + "where o.id = :optionId and a.id = :accountId and l.seller = a.seller "
            + "and l.platform = com.pms.domain.Platform.ELEVENST and l.platformProductId = :prdNo")
    Optional<ProductListingOption> findElevenstOrderOption(@Param("optionId") Long optionId,
                                                           @Param("accountId") Long accountId,
                                                           @Param("prdNo") String prdNo);

    /**
     * The option an 11st order line was sold as, by 11st's own option number (FEATURE_2611_12 / D25): an option of an
     * 11st listing of the same sales channel (the account's seller) whose 11st product number is the order's
     * {@code prdNo} and whose stored market option id is the order's {@code prdStckNo} — set when the product was
     * imported from 11st.
     */
    @Query("select o from ProductListingOption o join o.productListing l, MarketplaceAccount a "
            + "where a.id = :accountId and l.seller = a.seller "
            + "and l.platform = com.pms.domain.Platform.ELEVENST and l.platformProductId = :prdNo "
            + "and o.platformOptionId = :prdStckNo")
    List<ProductListingOption> findElevenstOptionsByMarketId(@Param("accountId") Long accountId,
                                                             @Param("prdNo") String prdNo,
                                                             @Param("prdStckNo") String prdStckNo);

    /**
     * The active options of the account seller's 11st listings whose 11st product number is {@code prdNo}, all such
     * listings together (FEATURE_2611_14 / D1). An order line without {@code sellerStockCd} (and without an imported
     * option for its {@code prdStckNo}, FEATURE_2611_12 / D25) is linked only when this returns exactly one option (D3)
     * — a single active option is registered without an option block, so 11st sends no seller stock code for it.
     */
    @Query("select o from ProductListingOption o join o.productListing l, MarketplaceAccount a "
            + "where a.id = :accountId and l.seller = a.seller "
            + "and l.platform = com.pms.domain.Platform.ELEVENST and l.platformProductId = :prdNo "
            + "and o.active = true")
    List<ProductListingOption> findActiveElevenstOptions(@Param("accountId") Long accountId,
                                                         @Param("prdNo") String prdNo);

    /**
     * The option a LotteON order line was sold as (FEATURE_2611_23 / D12): our option id read from the order's
     * {@code eitmNo}, accepted only when it belongs to a LotteON listing of the same sales channel (the account's
     * seller).
     *
     * @return empty when the id belongs to another channel or another platform
     */
    @Query("select o from ProductListingOption o join o.productListing l, MarketplaceAccount a "
            + "where o.id = :optionId and a.id = :accountId and l.seller = a.seller "
            + "and l.platform = com.pms.domain.Platform.LOTTEON")
    Optional<ProductListingOption> findLotteonOrderOption(@Param("optionId") Long optionId,
                                                          @Param("accountId") Long accountId);

    /**
     * The options of the account seller's LotteON listings whose stored market option id is the order's
     * {@code sitmNo} (FEATURE_2611_23 / D12), oldest first.
     */
    @Query("select o from ProductListingOption o join o.productListing l, MarketplaceAccount a "
            + "where a.id = :accountId and l.seller = a.seller "
            + "and l.platform = com.pms.domain.Platform.LOTTEON "
            + "and o.platformOptionId = :sitmNo order by o.id asc")
    List<ProductListingOption> findLotteonOptionsByMarketId(@Param("accountId") Long accountId,
                                                            @Param("sitmNo") String sitmNo);

    /**
     * Delete all options for a specific product listing.
     *
     * @param productListingId ID of the parent ProductListing
     */
    void deleteByProductListingId(Long productListingId);

    /**
     * Bulk-load options with everything the channel-config resolver needs, in ONE query
     * (FEATURE_2609_30 / 03 Step 3).
     *
     * <p>⚠️ Commission / delivery / box are resolved per cell, and the sales report touches many options at
     * once. Loading them one by one — or letting {@code productListing} / {@code masterProductOption} lazy-load
     * per row — is an immediate N+1 on a report that already scans a whole month.
     */
    @EntityGraph(attributePaths = {"productListing", "productListing.masterProduct",
            "masterProductOption", "masterProductOption.masterProduct"})
    List<ProductListingOption> findWithConfigByIdIn(Collection<Long> ids);

    /**
     * 주어진 마스터 옵션들에 연결된 채널 옵션 + 그 셀·판매자 (FEATURE_2609_71 / 04).
     *
     * <p>「이 물품을 쓰는 판매 옵션은 무엇인가」의 <b>역방향</b> 조회다. 2609_71 이전에는
     * {@code product_listing_product} 를 물품 id 로 뒤졌지만, 셀 구성품 사본이 사라져 이제는
     * 마스터 옵션({@code master_product_option_item})에서 출발해 FK 를 타고 내려온다.
     *
     * <p>⚠️ {@code productListing} · {@code seller} 를 함께 읽는다 — 호출부가 셀의 판매자·플랫폼·상태를
     * 곧바로 쓰므로 LAZY 로 두면 행마다 쿼리가 나간다.
     */
    @EntityGraph(attributePaths = {"productListing", "productListing.seller"})
    List<ProductListingOption> findByMasterProductOption_IdIn(Collection<Long> masterOptionIds);
}
