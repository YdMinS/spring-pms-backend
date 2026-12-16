package com.pms.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

import java.time.LocalDate;

/**
 * One row of the 「배송비 대납」 history (FEATURE_2612_10 D3 · D17): from {@code startMonth} on, {@code payerSeller}
 * pays the shipping cost of {@code seller}; a null payer = the seller pays its own.
 *
 * <p>One seller · one month · one row (UNIQUE tenant · seller · start month). The row holds until the next row of
 * the same seller.
 *
 * <p>❌ Do not store the paying seller anywhere else — this history is the only place.
 */
@Entity
@Table(name = "seller_shipping_payer",
        uniqueConstraints = @UniqueConstraint(name = "uq_seller_shipping_payer_month",
                columnNames = {"tenant_id", "seller_id", "start_month"}))
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class SellerShippingPayer extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @TenantId
    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    /** The seller whose shipping cost is paid. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "seller_id", nullable = false)
    private Seller seller;

    /** Always the first day of the month. */
    @Column(name = "start_month", nullable = false)
    private LocalDate startMonth;

    /** The seller who pays it; null = 「본인 부담」. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payer_seller_id")
    private Seller payerSeller;
}
