package com.pms.service.shipping;

import com.pms.domain.TenantShippingCostSetting;
import com.pms.dto.request.ShippingCostSettingRequest;
import com.pms.dto.response.ShippingCostSettingResponse;
import com.pms.repository.SellerShippingPayerRepository;
import com.pms.repository.TenantShippingCostSettingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

/** Shipping cost VAT settings (FEATURE_2612_10 D9 · R4 · R15). */
@ExtendWith(MockitoExtension.class)
class ShippingCostSettingServiceImplTest {

    @Mock private TenantShippingCostSettingRepository tenantShippingCostSettingRepository;
    @Mock private SellerShippingPayerRepository sellerShippingPayerRepository;

    private ShippingCostSettingServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ShippingCostSettingServiceImpl(tenantShippingCostSettingRepository,
                sellerShippingPayerRepository, new BigDecimal("0.1"));
    }

    @Test
    void testGetDefaultsWithoutRow() {
        given(tenantShippingCostSettingRepository.findFirstByOrderByIdAsc()).willReturn(Optional.empty());
        given(sellerShippingPayerRepository.count()).willReturn(0L);

        assertThat(service.get()).isEqualTo(new ShippingCostSettingResponse(true, false, false));
        assertThat(service.carrierVatRate()).isEqualByComparingTo("0.1");
        assertThat(service.boxVatRate()).isEqualByComparingTo("0");
    }

    @Test
    void testUpdateOverwritesRow() {
        TenantShippingCostSetting row = TenantShippingCostSetting.builder().id(1L).carrierVat(true).boxVat(false).build();
        given(tenantShippingCostSettingRepository.findFirstByOrderByIdAsc()).willReturn(Optional.of(row));
        given(tenantShippingCostSettingRepository.save(any(TenantShippingCostSetting.class)))
                .willAnswer(inv -> inv.getArgument(0));
        given(sellerShippingPayerRepository.count()).willReturn(2L);

        ShippingCostSettingResponse response = service.update(new ShippingCostSettingRequest(false, true));

        ArgumentCaptor<TenantShippingCostSetting> captor = ArgumentCaptor.forClass(TenantShippingCostSetting.class);
        verify(tenantShippingCostSettingRepository).save(captor.capture());
        assertThat(captor.getValue().getCarrierVat()).isFalse();
        assertThat(captor.getValue().getBoxVat()).isTrue();
        assertThat(response).isEqualTo(new ShippingCostSettingResponse(false, true, true));
    }
}
