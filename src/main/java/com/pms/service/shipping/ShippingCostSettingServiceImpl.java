package com.pms.service.shipping;

import com.pms.domain.TenantShippingCostSetting;
import com.pms.dto.request.ShippingCostSettingRequest;
import com.pms.dto.response.ShippingCostSettingResponse;
import com.pms.repository.SellerShippingPayerRepository;
import com.pms.repository.TenantShippingCostSettingRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/** {@link ShippingCostSettingService} implementation. No row = carrier VAT on, box VAT off (FEATURE_2612_10 D9). */
@Service
@Transactional(readOnly = true)
public class ShippingCostSettingServiceImpl implements ShippingCostSettingService {

    public static final boolean DEFAULT_CARRIER_VAT = true;
    public static final boolean DEFAULT_BOX_VAT = false;

    private final TenantShippingCostSettingRepository tenantShippingCostSettingRepository;
    private final SellerShippingPayerRepository sellerShippingPayerRepository;
    private final BigDecimal feeVatRate;

    public ShippingCostSettingServiceImpl(TenantShippingCostSettingRepository tenantShippingCostSettingRepository,
                                          SellerShippingPayerRepository sellerShippingPayerRepository,
                                          @Value("${oclyx.pricing.fee-vat-rate:0.1}") BigDecimal feeVatRate) {
        this.tenantShippingCostSettingRepository = tenantShippingCostSettingRepository;
        this.sellerShippingPayerRepository = sellerShippingPayerRepository;
        this.feeVatRate = feeVatRate;
    }

    @Override
    public ShippingCostSettingResponse get() {
        return tenantShippingCostSettingRepository.findFirstByOrderByIdAsc()
                .map(row -> new ShippingCostSettingResponse(row.getCarrierVat(), row.getBoxVat(), payerDesignated()))
                .orElseGet(() -> new ShippingCostSettingResponse(DEFAULT_CARRIER_VAT, DEFAULT_BOX_VAT,
                        payerDesignated()));
    }

    @Override
    @Transactional
    public ShippingCostSettingResponse update(ShippingCostSettingRequest request) {
        TenantShippingCostSetting next = tenantShippingCostSettingRepository.findFirstByOrderByIdAsc()
                .map(row -> row.toBuilder().carrierVat(request.carrierVat()).boxVat(request.boxVat()).build())
                .orElseGet(() -> TenantShippingCostSetting.builder()
                        .carrierVat(request.carrierVat())
                        .boxVat(request.boxVat())
                        .build());
        TenantShippingCostSetting saved = tenantShippingCostSettingRepository.save(next);
        return new ShippingCostSettingResponse(saved.getCarrierVat(), saved.getBoxVat(), payerDesignated());
    }

    @Override
    public BigDecimal carrierVatRate() {
        boolean on = tenantShippingCostSettingRepository.findFirstByOrderByIdAsc()
                .map(TenantShippingCostSetting::getCarrierVat)
                .orElse(DEFAULT_CARRIER_VAT);
        return on ? feeVatRate : BigDecimal.ZERO;
    }

    @Override
    public BigDecimal boxVatRate() {
        boolean on = tenantShippingCostSettingRepository.findFirstByOrderByIdAsc()
                .map(TenantShippingCostSetting::getBoxVat)
                .orElse(DEFAULT_BOX_VAT);
        return on ? feeVatRate : BigDecimal.ZERO;
    }

    /** R15: the 「배송비 대납」 history has at least one row. */
    private boolean payerDesignated() {
        return sellerShippingPayerRepository.count() > 0;
    }
}
