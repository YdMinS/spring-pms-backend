package com.pms.repository;

import com.pms.domain.ProductUnitStock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * Repository for {@link ProductUnitStock} (FEATURE_2612_13 / D10 · R1).
 *
 * <p>🔴 Lock order (R1): the master component lock ({@code MasterStockRecalculator.lockComponents}) first, then
 * {@link #lockByProductIdIn} — product id, then row id ascending.</p>
 */
public interface ProductUnitStockRepository extends JpaRepository<ProductUnitStock, Long> {

    List<ProductUnitStock> findByProductIdIn(Collection<Long> productIds);

    /** R1: pessimistic write lock on the stock rows of these products, product id then row id ascending. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ProductUnitStock s where s.product.id in :productIds order by s.product.id asc, s.id asc")
    List<ProductUnitStock> lockByProductIdIn(@Param("productIds") Collection<Long> productIds);

    /** D80 ②: the stock rows of these products with their seller and product loaded (both LAZY). */
    @EntityGraph(attributePaths = {"seller", "product"})
    List<ProductUnitStock> findWithSellerByProductIdIn(Collection<Long> productIds);

    void deleteByProductId(Long productId);
}
