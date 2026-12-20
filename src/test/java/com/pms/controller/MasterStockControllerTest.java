package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.ReleasePreviewResponse;
import com.pms.dto.response.SoldOutPreviewResponse;
import com.pms.exception.MasterSaleStatusChangedException;
import com.pms.exception.MasterStockStateChangedException;
import com.pms.service.masterstock.MasterStockService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MasterStockController security (401/403/200) and the empty-ids 400 (FEATURE_2612_03 / E1 · E2 · E6,
 * FEATURE_2612_13 / E1P · E2P · E7).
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
        given(masterStockService.release(any(), anyBoolean())).willReturn(new MasterStockBatchResponse(List.of(RESULT)));

        mockMvc.perform(post("/api/admin/master-products/sold-out/release").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testReleaseSoldOutReturnsConflictWhenStateChanged() throws Exception {
        given(masterStockService.release(any(), anyBoolean())).willThrow(new MasterStockStateChangedException());

        mockMvc.perform(post("/api/admin/master-products/sold-out/release").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value("FAILURE"))
                .andExpect(jsonPath("$.message").value("그 사이 품절 상태가 바뀐 마스터가 있어 아무것도 바꾸지 않았습니다. 새로 불러온 뒤 다시 골라 주세요."));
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
        given(masterStockService.releaseChannel(eq(1L), eq(5L))).willReturn(RESULT);

        mockMvc.perform(post("/api/admin/master-products/1/channels/5/sold-out/release")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testSoldOutPreviewRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out/preview").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testSoldOutPreviewForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out/preview").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testSoldOutPreviewReturnsOkForAdmin() throws Exception {
        given(masterStockService.soldOutPreview(any())).willReturn(new SoldOutPreviewResponse(List.of(), List.of()));

        mockMvc.perform(post("/api/admin/master-products/sold-out/preview").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testReleasePreviewRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out/release/preview").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testReleasePreviewForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sold-out/release/preview").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testReleasePreviewReturnsOkForAdmin() throws Exception {
        given(masterStockService.releasePreview(any())).willReturn(new ReleasePreviewResponse(List.of()));

        mockMvc.perform(post("/api/admin/master-products/sold-out/release/preview").contentType(MediaType.APPLICATION_JSON).content("{\"masterIds\":[1]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testPauseChannelRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/1/channels/5/pause"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testPauseChannelForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/1/channels/5/pause")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testPauseChannelReturnsOkForAdmin() throws Exception {
        given(masterStockService.pauseChannel(1L, 5L)).willReturn(RESULT);

        mockMvc.perform(post("/api/admin/master-products/1/channels/5/pause")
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

    @Test
    public void testStopSaleRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sale-stop").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"masterIds\":[1]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testStopSaleForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sale-stop").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"masterIds\":[1]}")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testStopSaleReturnsOkForAdmin() throws Exception {
        given(masterStockService.stopSale(any())).willReturn(new MasterStockBatchResponse(List.of(RESULT)));

        mockMvc.perform(post("/api/admin/master-products/sale-stop").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"masterIds\":[1]}")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testResumeSaleRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sale-resume").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"masterIds\":[1],\"reviveChannelPauses\":true}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testResumeSaleForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/master-products/sale-resume").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"masterIds\":[1],\"reviveChannelPauses\":true}")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testResumeSaleReturnsOkForAdmin() throws Exception {
        given(masterStockService.resumeSale(List.of(1L), true)).willReturn(new MasterStockBatchResponse(List.of(RESULT)));

        mockMvc.perform(post("/api/admin/master-products/sale-resume").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"masterIds\":[1],\"reviveChannelPauses\":true}")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testStopSaleReturnsConflictWhenStatusChanged() throws Exception {
        given(masterStockService.stopSale(any())).willThrow(new MasterSaleStatusChangedException());

        mockMvc.perform(post("/api/admin/master-products/sale-stop").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"masterIds\":[1]}")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("그 사이 판매 상태가 바뀐 마스터가 있어 아무것도 바꾸지 않았습니다. 새로 불러온 뒤 다시 골라 주세요."));
    }
}
