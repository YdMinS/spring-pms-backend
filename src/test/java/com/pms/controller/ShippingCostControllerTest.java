package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.dto.response.ShippingCostByChannelResponse;
import com.pms.dto.response.ShippingCostCounts;
import com.pms.dto.response.ShippingCostUnknownRow;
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
    private static final String UNKNOWN_AMOUNTS_PATH = "/api/admin/shipping-costs/unknown-amounts";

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

    @Test
    public void unknownAmounts_권한_401_403() throws Exception {
        mockMvc.perform(get(UNKNOWN_AMOUNTS_PATH))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(UNKNOWN_AMOUNTS_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testUnknownAmountsPassesFilters() throws Exception {
        given(shippingCostService.unknownAmounts(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 1L, 11L))
                .willReturn(List.of(new ShippingCostUnknownRow(3L, "2026-11-02", "A상사", "COUPANG", "본계정",
                        "ORD-3", "INV-3", null, null, "CARRIER_UNKNOWN", "택배사 모름", true)));

        mockMvc.perform(get(UNKNOWN_AMOUNTS_PATH).param("from", "2026-11-01").param("to", "2026-11-30")
                        .param("sellerId", "1").param("accountId", "11")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].parcelId").value(3))
                .andExpect(jsonPath("$.data[0].reason").value("CARRIER_UNKNOWN"))
                .andExpect(jsonPath("$.data[0].carrierPickable").value(true));

        verify(shippingCostService, times(1)).unknownAmounts(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30),
                1L, 11L);
    }
}
