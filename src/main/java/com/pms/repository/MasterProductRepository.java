package com.pms.repository;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Repository for {@link MasterProduct} (FEATURE_2608_06 / 3a).
 *
 * <p>{@code findAll()} is tenant-filtered by {@code @TenantId} automatically. The inherited PK
 * {@code findById()} is NOT tenant-filtered, so tenant-scoped reads use {@link #findScopedById}
 * (a query-based SELECT, which Hibernate's {@code @TenantId} filter applies to) — this yields
 * empty for a cross-tenant id, giving a natural 404 without a manual tenant compare.</p>
 */
public interface MasterProductRepository extends JpaRepository<MasterProduct, Long> {

    /** Shared by {@link #searchPage} and {@link #countByStockStateMatching} (one search rule). */
    String KEYWORD_MATCH = "lower(m.name) like lower(concat('%', :keyword, '%')) "
            + "or exists (select l.id from ProductListing l "
            + "           where l.masterProduct = m and l.platformProductId = :keyword) "
            + "or exists (select o.id from ProductListingOption o "
            + "           where o.productListing.masterProduct = m and o.platformOptionId = :keyword)";

    /**
     * The sold-out state of a master, computed at read time from the stored column and its channel options
     * (FEATURE_2612_16 / D9 · D18 · D19). Counted option = active, on a listing that is not DRAFT (D7).
     * ⚠️ The zero rule mirrors ListingStockPolicy.resolve — change both together. A stopped master is STOPPED_MATCH and
     * wins over all three states (FEATURE_2612_17 / D8).
     * ❌ Do not judge the state anywhere else.
     */
    String COUNTED_ZERO = "exists (select co.id from ProductListingOption co join co.productListing cl "
            + "left join co.masterProductOption cm "
            + "where cl.masterProduct = m and co.active = true "
            + "and cl.status <> com.pms.domain.ListingStatus.DRAFT "
            + "and (co.salePause is not null or coalesce(co.stockQuantity, cm.stockQuantity, 9999) = 0))";

    String COUNTED_SELLING = "exists (select co.id from ProductListingOption co join co.productListing cl "
            + "left join co.masterProductOption cm "
            + "where cl.masterProduct = m and co.active = true "
            + "and cl.status <> com.pms.domain.ListingStatus.DRAFT "
            + "and co.salePause is null and coalesce(co.stockQuantity, cm.stockQuantity, 9999) <> 0)";

    String SOLD_OUT_MATCH = "(m.stockState = com.pms.domain.MasterStockState.SOLD_OUT or ("
            + COUNTED_ZERO + " and not " + COUNTED_SELLING + "))";

    String PARTIAL_MATCH = "(not " + SOLD_OUT_MATCH
            + " and (m.stockState = com.pms.domain.MasterStockState.PARTIAL or " + COUNTED_ZERO + "))";

    /** A person stopped the sale of the master (FEATURE_2612_17 / D8). */
    String STOPPED_MATCH = "m.saleStatus = com.pms.domain.MasterSaleStatus.STOPPED";

    String STOCK_STATE_MATCH = "(:stockState is null "
            + "or (:stockState = 'STOPPED' and " + STOPPED_MATCH + ") "
            + "or (:stockState = 'SOLD_OUT' and not " + STOPPED_MATCH + " and " + SOLD_OUT_MATCH + ") "
            + "or (:stockState = 'PARTIAL' and not " + STOPPED_MATCH + " and " + PARTIAL_MATCH + ") "
            + "or (:stockState = 'IN_STOCK' and not " + STOPPED_MATCH + " and not " + SOLD_OUT_MATCH + " and not " + PARTIAL_MATCH + "))";

    /** Tenant-scoped fetch by id. Returns empty for a cross-tenant id (Hibernate @TenantId filter). */
    @Query("select m from MasterProduct m where m.id = :id")
    Optional<MasterProduct> findScopedById(@Param("id") Long id);

    /**
     * Tenant-scoped batch fetch by id — the plural of {@link #findScopedById}. Cross-tenant ids are simply
     * absent from the result (Hibernate @TenantId filter), which is how the by-components lookup keeps
     * another tenant's masters out of the duplicate check.
     */
    @Query("select m from MasterProduct m where m.id in :ids")
    java.util.List<MasterProduct> findScopedByIdIn(@Param("ids") java.util.Collection<Long> ids);

    /**
     * Every master of this tenant in the given stock mode (FEATURE_2612_13 / R14 — the deploy-time switch reads the
     * ACTUAL masters). Derived query, so the {@code @TenantId} filter applies.
     */
    List<MasterProduct> findByStockMode(MasterStockMode stockMode);

    /**
     * Every master of this tenant, paged — only the given computed state (MasterStockState.name()) when
     * {@code stockState} is not null (FEATURE_2612_04 / D1 · FEATURE_2612_16 / D9).
     * @TenantId auto-filters tenant (HQL-based queries get the filter; only the inherited PK findById is exempt).
     *
     * <p>Written as an explicit JPQL rather than the inherited {@code findAll(Pageable)}: whether @TenantId
     * applies depends on where the method comes from, and a reader cannot be sure at the call site.</p>
     *
     * <p>Paged since 110 — the sort comes from the {@link Pageable} the service builds off a whitelist.</p>
     */
    @Query(value = "select m from MasterProduct m where "
            + STOCK_STATE_MATCH,
           countQuery = "select count(m) from MasterProduct m where "
            + STOCK_STATE_MATCH)
    Page<MasterProduct> findAllScoped(@Param("stockState") String stockState, Pageable pageable);

    /**
     * Masters matched by ONE keyword against three things (FEATURE_2609_60 / D1·D2):
     * <ul>
     *   <li>master <b>name</b> — case-insensitive partial match (unchanged)</li>
     *   <li><b>platform product id</b> — the marketplace listing id the user typed when creating the
     *       master (Coupang sellerProductId) — <b>exact</b> match</li>
     *   <li><b>platform option id</b> — the marketplace option id (Coupang vendorItemId), the value the
     *       purchase screen shows for unregistered orders — <b>exact</b> match</li>
     * </ul>
     *
     * <p>Ids are matched exactly on purpose: a numeric id under {@code like %..%} would drag in every
     * longer id that merely contains it.</p>
     *
     * <p>Neither the cell's status nor the option's {@code active} flag filters the match (D4) — the
     * question being asked is "which master owns this id", not "is it selling".</p>
     *
     * <p>Tenant isolation comes from the correlation alone (D5): the outer root {@code MasterProduct}
     * carries {@code @TenantId}, and the subqueries are tied to it by {@code l.masterProduct = m}.
     * 🔴 Do NOT add a manual tenant condition.</p>
     *
     * <p><b>Extension point</b>: another platform's id = one more {@code or exists} here. Nothing above
     * this method (service / controller / front) knows which kind of id the keyword was (D8).</p>
     *
     * <p>{@code stockState} narrows the match to one tab state (FEATURE_2612_04 / D1 · FEATURE_2612_17 / D8);
     * null = every state.</p>
     */
    @Query(value = "select m from MasterProduct m where ("
            + KEYWORD_MATCH + ") and "
            + STOCK_STATE_MATCH,
           countQuery = "select count(m) from MasterProduct m where ("
            + KEYWORD_MATCH + ") and "
            + STOCK_STATE_MATCH)
    Page<MasterProduct> searchPage(@Param("keyword") String keyword, @Param("stockState") String stockState,
                                   Pageable pageable);

    /** Master count of one computed state of this tenant (FEATURE_2612_04 / D13 · FEATURE_2612_16 / D19). */
    @Query("select count(m) from MasterProduct m where "
            + STOCK_STATE_MATCH)
    long countByStockState(@Param("stockState") String stockState);

    /**
     * Master count of one computed state among the masters {@link #searchPage} matches for {@code keyword}
     * (FEATURE_2612_04 / D13 · FEATURE_2612_16 / D19).
     */
    @Query("select count(m) from MasterProduct m where ("
            + KEYWORD_MATCH + ") and "
            + STOCK_STATE_MATCH)
    long countByStockStateMatching(@Param("keyword") String keyword, @Param("stockState") String stockState);

    /** The ids among {@code ids} whose master has the given computed state (FEATURE_2612_16 / D9 · D18). */
    @Query("select m.id from MasterProduct m where m.id in :ids and "
            + STOCK_STATE_MATCH)
    List<Long> findIdsByStockState(@Param("ids") Collection<Long> ids, @Param("stockState") String stockState);

    /**
     * Scalar read — always hits the DB, never the persistence context (FEATURE_2612_04 / R6).
     * Row = {@code [Long id, MasterStockState state]}; another tenant's ids give no row (same @TenantId filter as
     * {@link #findScopedByIdIn}). Reads the stored column only; the computed state comes from
     * {@code MasterStockStateReader} (FEATURE_2612_16 / D9).
     */
    @Query("select m.id, m.stockState from MasterProduct m where m.id in :ids")
    List<Object[]> findStockStatesByIdIn(@Param("ids") Collection<Long> ids);

    /**
     * The only write of {@code stock_state} (FEATURE_2612_04 / R2). Native — no tenant filter: pass ids from
     * tenant-scoped reads only.
     *
     * @param state {@code MasterStockState.name()}
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE master_product SET stock_state = :state WHERE id = :id", nativeQuery = true)
    int updateStockState(@Param("id") Long id, @Param("state") String state);

    /**
     * The only write of {@code sale_status} (FEATURE_2612_17 / R1). Native — no tenant filter: pass ids from
     * tenant-scoped reads only.
     *
     * @param status {@code MasterSaleStatus.name()}
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE master_product SET sale_status = :status WHERE id = :id", nativeQuery = true)
    int updateSaleStatus(@Param("id") Long id, @Param("status") String status);

    /**
     * The ids among {@code ids} whose master has the given sale status (FEATURE_2612_17 / R3). Scalar read — always
     * hits the DB, never the persistence context.
     */
    @Query("select m.id from MasterProduct m where m.id in :ids and m.saleStatus = :saleStatus")
    List<Long> findIdsBySaleStatus(@Param("ids") Collection<Long> ids,
                                   @Param("saleStatus") MasterSaleStatus saleStatus);

    /**
     * Number of masters of <b>every tenant</b> whose standard category is {@code categoryId} (FEATURE_2610_05 / D33).
     *
     * <p>Native on purpose: {@code category} has no tenant column, so one standard category can be used by masters
     * of several tenants. A JPQL query gets the {@code @TenantId} filter and would miss the other tenants' masters —
     * the last-mapping guard must see them all.</p>
     */
    @Query(value = "SELECT COUNT(*) FROM master_product WHERE category_id = :categoryId", nativeQuery = true)
    long countAllTenantsByCategoryId(@Param("categoryId") Long categoryId);
}
