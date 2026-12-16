package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.domain.Seller;
import com.pms.repository.SellerRepository;
import com.pms.repository.SellerShippingPayerRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The 「배송비 대납」 history API (FEATURE_2612_10 P1 · P2 · P3 · R13 · D37) on the real schema, plus ADMIN authority. */
class SellerShippingPayerControllerTest extends BaseIntegrationTest {

    @Autowired private SellerRepository sellerRepository;
    @Autowired private SellerShippingPayerRepository sellerShippingPayerRepository;

    private Seller sellerA;
    private Seller sellerB;
    private Seller sellerC;

    @BeforeEach
    void seed() {
        sellerA = sellerRepository.save(Seller.builder().sellerName("A상사").businessRegistration("111-11-11111").build());
        sellerB = sellerRepository.save(Seller.builder().sellerName("B상사").businessRegistration("222-22-22222").build());
        sellerC = sellerRepository.save(Seller.builder().sellerName("C상사").businessRegistration("333-33-33333").build());
    }

    @AfterEach
    void cleanUp() {
        sellerShippingPayerRepository.deleteAll();
    }

    private static String path(Long sellerId) {
        return "/api/admin/seller/" + sellerId + "/shipping-payers";
    }

    private static String body(String startMonth, Long payerSellerId) {
        return "{\"startMonth\":\"" + startMonth + "\",\"payerSellerId\":" + payerSellerId + "}";
    }

    private ResultActions save(Long sellerId, String startMonth, Long payerSellerId) throws Exception {
        return mockMvc.perform(put(path(sellerId)).contentType(MediaType.APPLICATION_JSON)
                .content(body(startMonth, payerSellerId))
                .header("Authorization", "Bearer " + adminToken));
    }

    @Test
    void payers_권한_401_403() throws Exception {
        String body = body("2026-12", null);
        mockMvc.perform(get(path(sellerA.getId()))).andExpect(status().isUnauthorized());
        mockMvc.perform(put(path(sellerA.getId())).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(delete(path(sellerA.getId()) + "/1")).andExpect(status().isUnauthorized());

        mockMvc.perform(get(path(sellerA.getId())).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(path(sellerA.getId())).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(path(sellerA.getId()) + "/1").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void testSaveListOverwriteDelete() throws Exception {
        save(sellerA.getId(), "2026-11", sellerB.getId()).andExpect(status().isOk());
        save(sellerA.getId(), "2026-12", null).andExpect(status().isOk());
        save(sellerA.getId(), "2026-12", sellerC.getId()).andExpect(status().isOk());

        String listed = mockMvc.perform(get(path(sellerA.getId())).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].startMonth").value("2026-12"))
                .andExpect(jsonPath("$.data[0].payerSellerName").value("C상사"))
                .andExpect(jsonPath("$.data[1].payerSellerName").value("B상사"))
                .andReturn().getResponse().getContentAsString();
        long decemberId = objectMapper.readTree(listed).get("data").get(0).get("id").asLong();

        mockMvc.perform(delete(path(sellerA.getId()) + "/" + decemberId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void testSaveSelfIsBadRequest() throws Exception {
        save(sellerA.getId(), "2026-12", sellerA.getId())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("자기 자신을 대신 내 주는 판매자로 지정할 수 없습니다"));
    }

    @Test
    void testSaveBadMonthIsBadRequest() throws Exception {
        save(sellerA.getId(), "2026-13", null).andExpect(status().isBadRequest());
    }

    /** D37: mutual payers are refused with the ① message. */
    @Test
    void testMutualPayerIsBadRequest() throws Exception {
        save(sellerA.getId(), "2026-12", sellerB.getId()).andExpect(status().isOk());

        save(sellerB.getId(), "2026-12", sellerA.getId())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "A상사은(는) 2026-12에 배송비를 대신 내 주는 판매자가 지정되어 있어 대신 내 주는 판매자로 고를 수 없습니다"));

        mockMvc.perform(get(path(sellerB.getId())).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }
}
