package com.pms.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

/**
 * Stock number of an actual-stock product (FEATURE_2612_13 / D2 · D10 · D37): one row per (product, seller) —
 * {@code seller} null = 「판매자 통합」 (one number for every seller).
 *
 * <p>A derived value: ledger balance − the order share since the product was switched on. The only writer is
 * {@code ProductStockSync.recompute}, which locks these rows ({@code ProductUnitStockRepository.lockByProductIdIn})
 * before reading them (R1 · R2).</p>
 *
 * <p>❌ Do not save or delete these rows from any other class.</p>
 */
@Entity
@Table(name = "product_unit_stock",
        uniqueConstraints = @UniqueConstraint(name = "uq_product_unit_stock_product_seller",
                columnNames = {"product_id", "seller_id"}))
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class ProductUnitStock extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Tenant dimension. Hibernate auto-sets this on INSERT and auto-filters SELECTs.
    @TenantId
    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    /** null = integrated number of every seller. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "seller_id")
    private Seller seller;

    @Column(name = "unit_stock", nullable = false)
    private int unitStock;
}
