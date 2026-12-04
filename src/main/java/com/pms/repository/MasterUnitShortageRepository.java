package com.pms.repository;

import com.pms.domain.MasterUnitShortage;
import com.pms.domain.OrderStatus;
import com.pms.domain.Product;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * Repository for {@link MasterUnitShortage} (FEATURE_2612_03 / R24 · D57).
 *
 * <p>🔴 No method reads the whole table. Reads are narrowed to unshipped lines in the query (line status empty or
 * one of {@code MasterShortageReader.unshippedStatuses()}); the Java side drops full cancels only. The
 * {@code statuses} argument is always {@code MasterShortageReader.unshippedStatuses()}.</p>
 */
public interface MasterUnitShortageRepository extends JpaRepository<MasterUnitShortage, Long> {

    /** Unshipped shortages with the line, order, account, seller and product loaded (alerts). */
    @EntityGraph(attributePaths = {"orderLine", "orderLine.order", "orderLine.order.marketplaceAccount",
            "orderLine.order.marketplaceAccount.seller", "product"})
    @Query("select s from MasterUnitShortage s where s.orderLine.status is null or s.orderLine.status in :statuses")
    List<MasterUnitShortage> findUnshippedWithLine(@Param("statuses") Collection<OrderStatus> statuses);

    /** Unshipped shortages of lines whose listing option links to one of these masters (D57). */
    @EntityGraph(attributePaths = {"orderLine", "product"})
    @Query("select s from MasterUnitShortage s join s.orderLine l join l.productListingOption plo "
            + "join plo.masterProductOption mo "
            + "where (l.status is null or l.status in :statuses) and mo.masterProduct.id in :masterIds")
    List<MasterUnitShortage> findUnshippedByMasterIds(@Param("statuses") Collection<OrderStatus> statuses,
                                                      @Param("masterIds") Collection<Long> masterIds);

    /** Unshipped shortages of lines with no listing option (Coupang mirror-row fallback) — expanded by the caller. */
    @EntityGraph(attributePaths = {"orderLine", "product"})
    @Query("select s from MasterUnitShortage s where s.orderLine.productListingOption is null "
            + "and (s.orderLine.status is null or s.orderLine.status in :statuses)")
    List<MasterUnitShortage> findUnshippedWithoutListingOption(@Param("statuses") Collection<OrderStatus> statuses);

    /** Rows of these products, shipped lines included — the composition-change delete (D55). */
    @EntityGraph(attributePaths = {"orderLine"})
    List<MasterUnitShortage> findByProductIdIn(Collection<Long> productIds);

    List<MasterUnitShortage> findByProductIdAndOrderLineIdIn(Long productId, Collection<Long> orderLineIds);

    /**
     * Product merge (FEATURE_2612_03 / D54): moves every shortage row of {@code source} to {@code target}. No sum —
     * the unique key is (order line, product) and the merge guard keeps both products off the same master.
     *
     * @return number of rows moved
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MasterUnitShortage s SET s.product = :target WHERE s.product.id = :source")
    int reassignProduct(@Param("target") Product target, @Param("source") Long source);
}
