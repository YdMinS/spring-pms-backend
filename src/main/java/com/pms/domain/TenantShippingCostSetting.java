package com.pms.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

/**
 * Tenant shipping cost VAT settings (FEATURE_2612_10 D9). One row per tenant.
 *
 * <p>No row = carrier VAT on, box VAT off ({@code ShippingCostSettingServiceImpl.DEFAULT_CARRIER_VAT} ·
 * {@code DEFAULT_BOX_VAT}).
 */
@Entity
@Table(name = "tenant_shipping_cost_setting",
        uniqueConstraints = @UniqueConstraint(name = "uq_tenant_shipping_cost_setting_tenant", columnNames = {"tenant_id"}))
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class TenantShippingCostSetting extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @TenantId
    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    /** 「택배비에 부가세 10% 더하기」. */
    @Column(name = "carrier_vat", nullable = false)
    private Boolean carrierVat;

    /** 「상자비에 부가세 10% 더하기」. */
    @Column(name = "box_vat", nullable = false)
    private Boolean boxVat;
}
