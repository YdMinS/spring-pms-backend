package com.pms.controller;

import com.pms.common.BaseIntegrationTest;
import com.pms.dto.request.ExtraParcelRequest;
import com.pms.dto.request.MarketDirectInvoiceRequest;
import com.pms.dto.request.ParcelCarrierRequest;
import com.pms.exception.ResourceNotFoundException;
import com.pms.service.ExtraParcelService;
import com.pms.service.MarketDirectInvoiceService;
import com.pms.service.ParcelCarrierService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ShipmentParcelController security (401 / 403 / 200) and error mapping (FEATURE_2611_35 D14 · D19).
 *
 * <p>{@link ExtraParcelService} is a {@code @MockBean} — these tests only check the web layer.
 */
public class ShipmentParcelControllerTest extends BaseIntegrationTest {

    private static final String ADD_PATH = "/api/admin/shipment-parcels";
    private static final String ADD_BODY = "{\"orderShipmentId\":10,\"invoiceNumbers\":[\"111\"]}";
    private static final String DELETE_PATH = "/api/admin/shipment-parcels/5";
    private static final String MARKET_DIRECT_PATH = "/api/admin/shipment-parcels/market-direct";
    private static final String MARKET_DIRECT_BODY =
            "{\"orderShipmentId\":10,\"deliveryCompanyCode\":\"CJGLS\",\"invoiceNumber\":\"555000111222\"}";
    private static final String CARRIER_PATH = "/api/admin/shipment-parcels/carrier";
    private static final String CARRIER_BODY = "{\"parcelIds\":[1,2],\"carrierCode\":\"CJGLS\"}";

    @MockBean
    private ExtraParcelService extraParcelService;
    @MockBean
    private MarketDirectInvoiceService marketDirectInvoiceService;
    @MockBean
    private ParcelCarrierService parcelCarrierService;

    @Test
    public void addExtras_권한_401_403() throws Exception {
        mockMvc.perform(post(ADD_PATH).contentType(MediaType.APPLICATION_JSON).content(ADD_BODY))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(ADD_PATH).contentType(MediaType.APPLICATION_JSON).content(ADD_BODY)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        verify(extraParcelService, never()).add(any());
    }

    @Test
    public void testAddExtrasWithAdminTokenReturnsOk() throws Exception {
        mockMvc.perform(post(ADD_PATH).contentType(MediaType.APPLICATION_JSON).content(ADD_BODY)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        ArgumentCaptor<ExtraParcelRequest> request = ArgumentCaptor.forClass(ExtraParcelRequest.class);
        verify(extraParcelService).add(request.capture());
        assertThat(request.getValue().orderShipmentId()).isEqualTo(10L);
        assertThat(request.getValue().invoiceNumbers()).containsExactly("111");
    }

    @Test
    public void testAddExtrasEmptyListReturnsBadRequest() throws Exception {
        mockMvc.perform(post(ADD_PATH).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderShipmentId\":10,\"invoiceNumbers\":[]}")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        verify(extraParcelService, never()).add(any());
    }

    @Test
    public void delete_권한_401_403() throws Exception {
        mockMvc.perform(delete(DELETE_PATH))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(delete(DELETE_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        verify(extraParcelService, never()).delete(any());
    }

    @Test
    public void testDeleteWithAdminTokenReturnsOk() throws Exception {
        mockMvc.perform(delete(DELETE_PATH).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        verify(extraParcelService, times(1)).delete(5L);
    }

    @Test
    public void testDeleteUnknownParcelReturnsNotFound() throws Exception {
        willThrow(new ResourceNotFoundException("ShipmentParcel", 5L)).given(extraParcelService).delete(5L);

        mockMvc.perform(delete(DELETE_PATH).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
    }

    @Test
    public void marketDirect_권한_401_403() throws Exception {
        mockMvc.perform(post(MARKET_DIRECT_PATH).contentType(MediaType.APPLICATION_JSON).content(MARKET_DIRECT_BODY))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(MARKET_DIRECT_PATH).contentType(MediaType.APPLICATION_JSON).content(MARKET_DIRECT_BODY)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        verify(marketDirectInvoiceService, never()).register(any());
    }

    @Test
    public void testMarketDirectWithAdminTokenReturnsOk() throws Exception {
        mockMvc.perform(post(MARKET_DIRECT_PATH).contentType(MediaType.APPLICATION_JSON).content(MARKET_DIRECT_BODY)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        ArgumentCaptor<MarketDirectInvoiceRequest> request = ArgumentCaptor.forClass(MarketDirectInvoiceRequest.class);
        verify(marketDirectInvoiceService).register(request.capture());
        assertThat(request.getValue().orderShipmentId()).isEqualTo(10L);
        assertThat(request.getValue().deliveryCompanyCode()).isEqualTo("CJGLS");
        assertThat(request.getValue().invoiceNumber()).isEqualTo("555000111222");
    }

    @Test
    public void assignCarrier_권한_401_403() throws Exception {
        mockMvc.perform(put(CARRIER_PATH).contentType(MediaType.APPLICATION_JSON).content(CARRIER_BODY))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put(CARRIER_PATH).contentType(MediaType.APPLICATION_JSON).content(CARRIER_BODY)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        verify(parcelCarrierService, never()).assign(any());
    }

    @Test
    public void testAssignCarrierWithAdminTokenReturnsOk() throws Exception {
        mockMvc.perform(put(CARRIER_PATH).contentType(MediaType.APPLICATION_JSON).content(CARRIER_BODY)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        ArgumentCaptor<ParcelCarrierRequest> request = ArgumentCaptor.forClass(ParcelCarrierRequest.class);
        verify(parcelCarrierService).assign(request.capture());
        assertThat(request.getValue().parcelIds()).containsExactly(1L, 2L);
        assertThat(request.getValue().carrierCode()).isEqualTo("CJGLS");
    }

    @Test
    public void testAssignCarrierEmptyIdsReturnsBadRequest() throws Exception {
        mockMvc.perform(put(CARRIER_PATH).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parcelIds\":[],\"carrierCode\":\"CJGLS\"}")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        verify(parcelCarrierService, never()).assign(any());
    }
}
