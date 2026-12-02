package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.dto.response.ShippingCostByChannelResponse;
import com.pms.dto.response.ShippingCostCounts;
import com.pms.service.shipping.ShippingCostService;
import com.pms.service.shipping.ShippingCostUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** ShippingCostController security (401/403/200) and parameter binding (FEATURE_2611_35 / 03). */
public class ShippingCostControllerTest extends BaseIntegrationTest {

    private static final String BY_CHANNEL_PATH = "/api/admin/shipping-costs/by-channel";
    private static final String BY_DATE_PATH = "/api/admin/shipping-costs/by-date";

    @MockBean
    private ShippingCostService shippingCostService;

    @Test
    public void byChannel_권한_401_403() throws Exception {
        mockMvc.perform(get(BY_CHANNEL_PATH))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(BY_CHANNEL_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testByChannelWithAdminTokenReturnsTotal() throws Exception {
        given(shippingCostService.byChannel(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)))
                .willReturn(new ShippingCostByChannelResponse(
                        new ShippingCostCounts(3, new BigDecimal("6820"), 1, 1), List.of()));

        mockMvc.perform(get(BY_CHANNEL_PATH).param("from", "2026-11-01").param("to", "2026-11-30")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total.amount").value(6820))
                .andExpect(jsonPath("$.data.total.unpackedCount").value(1));
    }

    @Test
    public void byDate_권한_401_403() throws Exception {
        mockMvc.perform(get(BY_DATE_PATH))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(BY_DATE_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testByDatePassesUnitAndFilters() throws Exception {
        given(shippingCostService.byDate(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 11, 30),
                ShippingCostUnit.MONTH, 2L, 21L)).willReturn(List.of());

        mockMvc.perform(get(BY_DATE_PATH).param("from", "2026-01-01").param("to", "2026-11-30")
                        .param("unit", "MONTH").param("sellerId", "2").param("accountId", "21")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        verify(shippingCostService, times(1)).byDate(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 11, 30),
                ShippingCostUnit.MONTH, 2L, 21L);
    }
}
