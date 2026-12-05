package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.domain.MasterStockMode;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.MasterUnitStockResponse;
import com.pms.exception.MasterStockStateChangedException;
import com.pms.service.masterstock.MasterStockService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MasterStockController security (401/403/200) and the empty-ids 400 (FEATURE_2612_03 / E1~E6 · PLAN §3-9).
 * The service is a {@code @MockBean} — the stock rules are covered by {@code MasterStockServiceImplTest}.
 */
public class MasterStockControllerTest extends BaseIntegrationTest {

    private static final MasterStockResult RESULT =
            new MasterStockResult(1L, "생수", null, 0, 0, 0, List.of());

    @MockBean
    private MasterStockService masterStockService;

    @Test
    public void testSoldOutRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testSoldOutForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testSoldOutReturnsOkForAdmin() throws Exception {
        given(masterStockService.soldOut(any())).willReturn(new MasterStockBatchResponse(List.of(RESULT)));

        mockMvc.perform(post("/api/admin/master-products/sold-out").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testReleaseSoldOutRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out/release").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testReleaseSoldOutForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out/release").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testReleaseSoldOutReturnsOkForAdmin() throws Exception {
        given(masterStockService.release(any())).willReturn(new MasterStockBatchResponse(List.of(RESULT)));

        mockMvc.perform(post("/api/admin/master-products/sold-out/release").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testReleaseSoldOutReturnsConflictWhenStateChanged() throws Exception {
        given(masterStockService.release(any())).willThrow(new MasterStockStateChangedException());

        mockMvc.perform(post("/api/admin/master-products/sold-out/release").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value("FAILURE"))
                .andExpect(jsonPath("$.message").value("그 사이 품절 상태가 바뀐 마스터가 있어 아무것도 바꾸지 않았습니다. 새로 불러온 뒤 다시 골라 주세요."));
    }

    @Test
    public void testGetUnitStocksRequiresAuth() throws Exception {
        mockMvc.perform(get("/api/admin/master-products/1/unit-stocks"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testGetUnitStocksForbiddenForUser() throws Exception {
        mockMvc.perform(get("/api/admin/master-products/1/unit-stocks")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testGetUnitStocksReturnsOkForAdmin() throws Exception {
        given(masterStockService.getUnitStocks(1L)).willReturn(new MasterUnitStockResponse(1L, MasterStockMode.ACTUAL, true, List.of()));

        mockMvc.perform(get("/api/admin/master-products/1/unit-stocks")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testSaveUnitStocksRequiresAuth() throws Exception {
        mockMvc.perform(put("/api/admin/master-products/1/unit-stocks").contentType(MediaType.APPLICATION_JSON).content("{\"units\":[{\"productId\":10,\"unitStock\":4}],\"release\":false}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testSaveUnitStocksForbiddenForUser() throws Exception {
        mockMvc.perform(put("/api/admin/master-products/1/unit-stocks").contentType(MediaType.APPLICATION_JSON).content("{\"units\":[{\"productId\":10,\"unitStock\":4}],\"release\":false}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testSaveUnitStocksReturnsOkForAdmin() throws Exception {
        given(masterStockService.saveUnitStocks(eq(1L), any())).willReturn(RESULT);

        mockMvc.perform(put("/api/admin/master-products/1/unit-stocks").contentType(MediaType.APPLICATION_JSON).content("{\"units\":[{\"productId\":10,\"unitStock\":4}],\"release\":false}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testChangeStockModeRequiresAuth() throws Exception {
        mockMvc.perform(put("/api/admin/master-products/1/stock-mode").contentType(MediaType.APPLICATION_JSON).content("{\"stockMode\":\"ACTUAL\",\"units\":[{\"productId\":10,\"unitStock\":4}]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testChangeStockModeForbiddenForUser() throws Exception {
        mockMvc.perform(put("/api/admin/master-products/1/stock-mode").contentType(MediaType.APPLICATION_JSON).content("{\"stockMode\":\"ACTUAL\",\"units\":[{\"productId\":10,\"unitStock\":4}]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testChangeStockModeReturnsOkForAdmin() throws Exception {
        given(masterStockService.changeStockMode(eq(1L), any())).willReturn(RESULT);

        mockMvc.perform(put("/api/admin/master-products/1/stock-mode").contentType(MediaType.APPLICATION_JSON).content("{\"stockMode\":\"ACTUAL\",\"units\":[{\"productId\":10,\"unitStock\":4}]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testReleaseChannelSoldOutRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/1/channels/5/sold-out/release"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testReleaseChannelSoldOutForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/1/channels/5/sold-out/release")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testReleaseChannelSoldOutReturnsOkForAdmin() throws Exception {
        given(masterStockService.releaseChannel(eq(1L), eq(5L), any())).willReturn(RESULT);

        mockMvc.perform(post("/api/admin/master-products/1/channels/5/sold-out/release")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testSoldOutWithEmptyIdsReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
    }
}
