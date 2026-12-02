package com.pms.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

@Entity
@Table(name = "carrier_rate")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class CarrierRate extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Tenant dimension (changeset 002). Hibernate auto-sets this on INSERT and auto-filters
    // SELECTs from TenantIdentifierResolver — do NOT add manual tenant conditions to queries.
    @TenantId
    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    // FK to Carrier master (was: String carrier name). Normalized in FEATURE_CARRIER_03.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "carrier_id", nullable = false)
    private Carrier carrier;

    @Column(length = 50, nullable = false)
    private String type;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal cost;

    @Column(name = "effective_date", nullable = false)
    private LocalDate effectiveDate;

    @Column(name = "is_default", nullable = false)
    private Boolean isDefault;

    /**
     * What the carrier is paid for one parcel: registered cost × (1 + VAT), rounded to the won (FEATURE_2611_35 D2 · D6).
     *
     * <p>Used only by the 「택배비 내역」 report — the price, margin, sales and packing-savings paths keep the registered
     * cost (D2). Round each parcel, then add; never round a sum.
     */
    public static BigDecimal chargeWithVat(BigDecimal cost, BigDecimal vatRate) {
        return cost.multiply(BigDecimal.ONE.add(vatRate)).setScale(0, RoundingMode.HALF_UP);
    }
}
