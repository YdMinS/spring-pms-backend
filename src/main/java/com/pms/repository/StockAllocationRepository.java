package com.pms.repository;

import com.pms.domain.StockAllocation;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

/** The per-lot pieces of outgoing and return rows (FEATURE_2612_06 D30 · D41). */
@Repository
public interface StockAllocationRepository extends JpaRepository<StockAllocation, Long> {

    /** Every piece of one product, record order. */
    @EntityGraph(attributePaths = {"movement", "lotMovement", "lotMovement.seller", "shareRecord", "ownerSeller"})
    List<StockAllocation> findByProductIdOrderByIdAsc(Long productId);

    /** The pieces of these rows, record order. */
    @EntityGraph(attributePaths = {"movement", "lotMovement", "lotMovement.seller", "shareRecord", "ownerSeller"})
    List<StockAllocation> findByMovementIdInOrderByIdAsc(Collection<Long> movementIds);

    /** A rebuild deletes the product's pieces first. Bulk delete; no automatic clear. */
    @Modifying(flushAutomatically = true)
    @Query("delete from StockAllocation a where a.product.id = :productId")
    int deleteByProductId(@Param("productId") Long productId);
}
