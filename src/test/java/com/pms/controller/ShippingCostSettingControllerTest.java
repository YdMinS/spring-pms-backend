package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.domain.Seller;
import com.pms.repository.SellerRepository;
import com.pms.repository.SellerShippingPayerRepository;
import com.pms.repository.TenantShippingCostSettingRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Shipping cost VAT settings (FEATURE_2612_10 S1 · S2 · D9 · R15) on the real schema, plus ADMIN authority. */
class ShippingCostSettingControllerTest extends BaseIntegrationTest {

    private static final String PATH = "/api/admin/shipping-cost-settings";

    @Autowired private SellerRepository sellerRepository;
    @Autowired private TenantShippingCostSettingRepository tenantShippingCostSettingRepository;
    @Autowired private SellerShippingPayerRepository sellerShippingPayerRepository;

    @AfterEach
    void cleanUp() {
        sellerShippingPayerRepository.deleteAll();
        tenantShippingCostSettingRepository.deleteAll();
    }

    @Test
    void settings_권한_401_403() throws Exception {
        String body = "{\"carrierVat\":false,\"boxVat\":true}";
        mockMvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mockMvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void testSettingsRoundTrip() throws Exception {
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.carrierVat").value(true))
                .andExpect(jsonPath("$.data.boxVat").value(false))
                .andExpect(jsonPath("$.data.payerDesignated").value(false));

        mockMvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carrierVat\":false,\"boxVat\":true}")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.carrierVat").value(false))
                .andExpect(jsonPath("$.data.boxVat").value(true));

        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.carrierVat").value(false))
                .andExpect(jsonPath("$.data.boxVat").value(true));
    }

    @Test
    void testPayerDesignatedAfterOneRow() throws Exception {
        Seller sellerA = sellerRepository.save(Seller.builder().sellerName("A상사").businessRegistration("111-11-11111").build());
        Seller sellerB = sellerRepository.save(Seller.builder().sellerName("B상사").businessRegistration("222-22-22222").build());
        mockMvc.perform(put("/api/admin/seller/" + sellerA.getId() + "/shipping-payers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startMonth\":\"2026-12\",\"payerSellerId\":" + sellerB.getId() + "}")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payerDesignated").value(true));
    }
}
