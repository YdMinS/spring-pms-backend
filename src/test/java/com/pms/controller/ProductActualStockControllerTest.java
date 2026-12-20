package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.domain.MasterStockState;
import com.pms.dto.request.ActualStockOffRequest;
import com.pms.dto.response.ActualStockOffPreviewResponse;
import com.pms.dto.response.ActualStockOnPreviewResponse;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.ProductActualStockResponse;
import com.pms.service.masterstock.MasterStockService;
import com.pms.service.masterstock.ProductActualStockService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ProductActualStockController security (401/403/200) for E8 ~ E14 (FEATURE_2612_13). The services are
 * {@code @MockBean} — the rules are covered by {@code ProductActualStockServiceImplTest} and
 * {@code MasterStockServiceImplTest}.
 */
public class ProductActualStockControllerTest extends BaseIntegrationTest {

    private static final MasterStockBatchResponse BATCH = new MasterStockBatchResponse(
            List.of(new MasterStockResult(1L, "생수", null, 0, 0, 0, List.of())));

    @MockBean
    private ProductActualStockService productActualStockService;

    @MockBean
    private MasterStockService masterStockService;

    @Test
    public void testOnPreviewRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/actual-stock/on/preview").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testOnPreviewForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/actual-stock/on/preview").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testOnPreviewReturnsOkForAdmin() throws Exception {
        given(productActualStockService.onPreview(any())).willReturn(new ActualStockOnPreviewResponse(true, List.of(), List.of(), List.of()));

        mockMvc.perform(post("/api/admin/actual-stock/on/preview").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testTurnOnRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/actual-stock/on").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10],\"perSeller\":false}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testTurnOnForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/actual-stock/on").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10],\"perSeller\":false}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testTurnOnReturnsOkForAdmin() throws Exception {
        given(productActualStockService.turnOn(any())).willReturn(BATCH);

        mockMvc.perform(post("/api/admin/actual-stock/on").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10],\"perSeller\":false}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testOffPreviewRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/actual-stock/off/preview").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testOffPreviewForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/actual-stock/off/preview").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testOffPreviewReturnsOkForAdmin() throws Exception {
        given(productActualStockService.offPreview(any())).willReturn(new ActualStockOffPreviewResponse(List.of()));

        mockMvc.perform(post("/api/admin/actual-stock/off/preview").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testTurnOffRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/actual-stock/off").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testTurnOffForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/actual-stock/off").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testTurnOffReturnsOkForAdmin() throws Exception {
        given(productActualStockService.turnOff(any())).willReturn(BATCH);

        mockMvc.perform(post("/api/admin/actual-stock/off").contentType(MediaType.APPLICATION_JSON).content("{\"productIds\":[10]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testGetActualStockRequiresAuth() throws Exception {
        mockMvc.perform(get("/api/admin/products/10/actual-stock"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testGetActualStockForbiddenForUser() throws Exception {
        mockMvc.perform(get("/api/admin/products/10/actual-stock")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testGetActualStockReturnsOkForAdmin() throws Exception {
        given(productActualStockService.get(10L)).willReturn(new ProductActualStockResponse(10L, "생수", false, false, null, null, List.of(), List.of()));

        mockMvc.perform(get("/api/admin/products/10/actual-stock")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testChangeMethodRequiresAuth() throws Exception {
        mockMvc.perform(put("/api/admin/products/10/actual-stock/method").contentType(MediaType.APPLICATION_JSON).content("{\"perSeller\":true}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testChangeMethodForbiddenForUser() throws Exception {
        mockMvc.perform(put("/api/admin/products/10/actual-stock/method").contentType(MediaType.APPLICATION_JSON).content("{\"perSeller\":true}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testChangeMethodReturnsOkForAdmin() throws Exception {
        given(productActualStockService.changeMethod(eq(10L), any())).willReturn(BATCH);

        mockMvc.perform(put("/api/admin/products/10/actual-stock/method").contentType(MediaType.APPLICATION_JSON).content("{\"perSeller\":true}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testClearSalePausesRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/admin/sale-pauses/clear").contentType(MediaType.APPLICATION_JSON).content("{\"listingOptionIds\":[700]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testClearSalePausesForbiddenForUser() throws Exception {
        mockMvc.perform(post("/api/admin/sale-pauses/clear").contentType(MediaType.APPLICATION_JSON).content("{\"listingOptionIds\":[700]}")
                .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testClearSalePausesReturnsOkForAdmin() throws Exception {
        given(masterStockService.clearSalePauses(any())).willReturn(BATCH);

        mockMvc.perform(post("/api/admin/sale-pauses/clear").contentType(MediaType.APPLICATION_JSON).content("{\"listingOptionIds\":[700]}")
                .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    public void testTurnOffPassesReleaseMasterState() throws Exception {
        given(productActualStockService.turnOff(any())).willReturn(BATCH);

        mockMvc.perform(post("/api/admin/actual-stock/off").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productIds\":[10],\"releaseMasterId\":7,\"releaseMasterState\":\"STOPPED\"}")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        ArgumentCaptor<ActualStockOffRequest> captor = ArgumentCaptor.forClass(ActualStockOffRequest.class);
        verify(productActualStockService).turnOff(captor.capture());
        assertThat(captor.getValue().getReleaseMasterState()).isEqualTo(MasterStockState.STOPPED);
    }
}
