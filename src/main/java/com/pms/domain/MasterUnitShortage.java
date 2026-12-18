package com.pms.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

/**
 * Shortage record (FEATURE_2612_03 / D51 · R18): one row = the short units of one order line × component product.
 * Only {@code short_units > 0} is stored.
 *
 * <p>No master column — the master is the one the line expands to ({@code OrderLineExpander} → master option →
 * its master), so a merge or a master delete that moves the line also moves the shortage. Read through
 * {@code MasterShortageReader} (shipped lines are filtered by {@code MasterShortageReader.isShipped}).</p>
 *
 * <p>No {@code BaseEntity} — a derived row, rewritten by {@code ProductStockSync}.</p>
 *
 * <p>❌ Do not save or delete these rows from any other class. The only writers are {@code ProductStockSync} (FEATURE_2612_13 / R8), the turn-off delete in {@code ProductActualStockServiceImpl} (R10), the composition-change delete in {@code MasterProductServiceImpl} (D55) and the product merge {@code MasterUnitShortageRepository.reassignProduct} (D54).</p>
 */
@Entity
@Table(name = "master_unit_shortage",
        uniqueConstraints = @UniqueConstraint(name = "uq_mus_line_product", columnNames = {"order_line_id", "product_id"}))
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class MasterUnitShortage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Tenant dimension (PLAN D25). Hibernate auto-sets this on INSERT and auto-filters SELECTs.
    @TenantId
    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_line_id", nullable = false)
    private OrderLine orderLine;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(name = "short_units", nullable = false)
    private Integer shortUnits;
}
