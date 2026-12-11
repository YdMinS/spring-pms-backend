package com.pms.repository;

import com.pms.domain.Product;
import com.pms.domain.StockAllocation;
import com.pms.dto.response.AllocationTransfer;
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

    /**
     * The pieces taken from or returned into these lots, record order, with the row they belong to — 「이 입고에서 나간 것」
     * (FEATURE_2612_06 D44 · R21).
     */
    @EntityGraph(attributePaths = {"movement", "movement.seller", "movement.orderLine", "movement.orderLine.order"})
    List<StockAllocation> findByLotMovementIdInOrderByIdAsc(Collection<Long> lotMovementIds);

    /** A rebuild deletes the product's pieces first. Bulk delete; no automatic clear. */
    @Modifying(flushAutomatically = true)
    @Query("delete from StockAllocation a where a.product.id = :productId")
    int deleteByProductId(@Param("productId") Long productId);

    /**
     * Σ piece quantity per (product × owner × row seller) — 「재고 조회」 moves each sum from the row seller to the owner
     * (FEATURE_2612_06 R15 · D41).
     */
    @Query("select new com.pms.dto.response.AllocationTransfer(a.product.id, o.id, s.id, sum(a.quantity)) from StockAllocation a join a.movement m left join a.ownerSeller o left join m.seller s group by a.product.id, o.id, s.id")
    List<AllocationTransfer> findOwnerTransfers();

    /**
     * Move every piece of this product onto another product (product merge, FEATURE_2612_06 D25) — the same shape as
     * {@code StockMovementRepository.reassignProduct}.
     *
     * @return number of pieces moved
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE StockAllocation a SET a.product = :target WHERE a.product.id = :source")
    int reassignProduct(@Param("target") Product target, @Param("source") Long source);
}
