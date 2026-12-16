package com.pms.repository;

import com.pms.domain.TenantShippingCostSetting;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/** Tenant shipping cost VAT settings (FEATURE_2612_10 D9). The {@code @TenantId} filter shows only the current row. */
public interface TenantShippingCostSettingRepository extends JpaRepository<TenantShippingCostSetting, Long> {

    Optional<TenantShippingCostSetting> findFirstByOrderByIdAsc();
}
