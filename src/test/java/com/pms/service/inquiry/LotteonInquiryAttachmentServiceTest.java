package com.pms.service.inquiry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pms.config.LotteonProperties;
import com.pms.domain.CustomerInquiry;
import com.pms.domain.LotteonAccountCredential;
import com.pms.domain.LotteonInquiryAttachment;
import com.pms.domain.LotteonInquiryAttachmentStatus;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Platform;
import com.pms.repository.LotteonInquiryAttachmentRepository;
import com.pms.service.PrivateFileStorage;
import com.pms.service.inquiry.LotteonInquiryAttachmentRecorder.AttachmentRow;
import com.pms.service.lotteon.LotteonApiClient;
import com.pms.service.lotteon.LotteonFileException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** FEATURE_2612_19: reading {@code atflList} (R7 · R9), the storage key and type (D19 · D26), the round rules (D27). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LotteonInquiryAttachmentServiceTest {

    private static final String URL1 =
            "https://openapi.lotteon.com/v1/openapi/customer/v1/downloadInquiryFile/F1";
    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x01};
    private static final byte[] PDF = "%PDF-1.4".getBytes(StandardCharsets.US_ASCII);
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 25, 0, 0);

    @Mock private LotteonInquiryAttachmentRepository repository;
    @Mock private LotteonInquiryAttachmentRecorder recorder;
    @Mock private LotteonApiClient lotteonApiClient;
    @Mock private PrivateFileStorage privateFileStorage;

    private final LotteonProperties properties = new LotteonProperties();
    private final MarketplaceAccount account = MarketplaceAccount.builder().id(9L).platform(Platform.LOTTEON)
            .lotteonCredential(LotteonAccountCredential.builder().apiKey("KEY").build())
            .build();

    private LotteonInquiryAttachmentServiceImpl service;

    @BeforeEach
    void setUp() {
        given(privateFileStorage.isReady()).willReturn(true);
        service = new LotteonInquiryAttachmentServiceImpl(repository, recorder, lotteonApiClient, properties,
                privateFileStorage);
    }

    @Test
    void attachmentRows_keepsReadableItems() {
        JsonNode row = json("{\"slrInqNo\":\"779\",\"atflList\":["
                + item("F1", URL1, "영수증.pdf") + "," + item("F2", URL1, "사진.JPG") + "," + item("F3", URL1, "사진")
                + ",{\"fileId\":\"F4\",\"atflNm\":\"a.png\"},{\"atflOpenApiUrl\":\"" + URL1 + "\"}]}");

        assertThat(LotteonInquiryAttachmentServiceImpl.attachmentRows(row)).containsExactly(
                new AttachmentRow("F1", URL1, "pdf"), new AttachmentRow("F2", URL1, "JPG"),
                new AttachmentRow("F3", URL1, null));
    }

    @Test
    void register_noList_doesNothing_andFailureIsSwallowed() {
        service.register(account, json("{\"slrInqNo\":\"779\"}"));
        verifyNoInteractions(recorder);

        willThrow(new RuntimeException("db")).given(recorder).register(any(), any(), any());
        JsonNode row = json("{\"slrInqNo\":\"779\",\"atflList\":[" + item("F1", URL1, "a.png") + "]}");

        assertThatCode(() -> service.register(account, row)).doesNotThrowAnyException();
        verify(recorder).register(9L, "779", List.of(new AttachmentRow("F1", URL1, "png")));
    }

    @Test
    void fetchPending_storesUnderTheInquiryKey_withTheDetectedType() {
        fetchable(1, 2);
        given(lotteonApiClient.downloadFile(url(1), "KEY")).willReturn(PNG);
        given(lotteonApiClient.downloadFile(url(2), "KEY")).willReturn(PDF);

        service.fetchPending(account, FROM);

        verify(privateFileStorage).put("tenants/3/inquiry-attachments/77/1", PNG, "image/png");
        verify(privateFileStorage).put("tenants/3/inquiry-attachments/77/2", PDF, "application/octet-stream");
        verify(recorder).recordFetched(1L, "tenants/3/inquiry-attachments/77/1", "image/png");
        verify(recorder).recordFetched(2L, "tenants/3/inquiry-attachments/77/2", "application/octet-stream");
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findFetchable(eq(9L), eq(FROM), page.capture());
        assertThat(page.getValue().getPageSize()).isEqualTo(20);
    }

    @Test
    void fetchPending_stopRound_leavesTheRest() {
        fetchable(1, 2);
        given(lotteonApiClient.downloadFile(url(1), "KEY"))
                .willThrow(new LotteonFileException(LotteonFileException.Reason.STOP_ROUND, "인증 오류"));

        service.fetchPending(account, FROM);

        verify(recorder).recordFetchFailure(1L, LotteonInquiryAttachmentStatus.FAILED, "인증 오류");
        verifyNoMoreInteractions(recorder);
        verify(lotteonApiClient, times(1)).downloadFile(anyString(), anyString());
        verify(privateFileStorage, never()).put(any(), any(), any());
    }

    @Test
    void fetchPending_otherFailures_continue() {
        fetchable(1, 2, 3, 4);
        given(lotteonApiClient.downloadFile(url(1), "KEY"))
                .willThrow(new LotteonFileException(LotteonFileException.Reason.REJECTED, null));
        given(lotteonApiClient.downloadFile(url(2), "KEY"))
                .willThrow(new LotteonFileException(LotteonFileException.Reason.TOO_LARGE, null));
        given(lotteonApiClient.downloadFile(url(3), "KEY")).willReturn(PNG);
        given(lotteonApiClient.downloadFile(url(4), "KEY")).willReturn(PNG);
        willThrow(new RuntimeException("s3")).given(privateFileStorage)
                .put("tenants/3/inquiry-attachments/77/3", PNG, "image/png");

        service.fetchPending(account, FROM);

        verify(recorder).recordFetchFailure(1L, LotteonInquiryAttachmentStatus.FAILED, null);
        verify(recorder).recordFetchFailure(2L, LotteonInquiryAttachmentStatus.TOO_LARGE,
                "첨부파일이 너무 커서 저장할 수 없습니다");
        verify(recorder).recordFetchFailure(3L, LotteonInquiryAttachmentStatus.FAILED, null);
        verify(recorder).recordFetched(4L, "tenants/3/inquiry-attachments/77/4", "image/png");
        verifyNoMoreInteractions(recorder);
    }

    @Test
    void fetchPending_outboundOffOrNoBucket_doesNothing() {
        properties.setOutboundEnabled(false);
        service.fetchPending(account, FROM);

        properties.setOutboundEnabled(true);
        given(privateFileStorage.isReady()).willReturn(false);
        service.fetchPending(account, FROM);

        verifyNoInteractions(repository, lotteonApiClient);
    }

    private void fetchable(int... seqs) {
        given(repository.findFetchable(any(), any(), any())).willReturn(Arrays.stream(seqs)
                .mapToObj(seq -> LotteonInquiryAttachment.builder().id((long) seq).tenantId(3L)
                        .customerInquiry(CustomerInquiry.builder().id(77L).build())
                        .fileId("F" + seq).openApiUrl(url(seq)).seq(seq)
                        .status(LotteonInquiryAttachmentStatus.PENDING).build())
                .toList());
    }

    private static String url(int seq) {
        return "https://openapi.lotteon.com/v1/openapi/customer/v1/downloadInquiryFile/F" + seq;
    }

    private static String item(String fileId, String url, String name) {
        return "{\"fileId\":\"" + fileId + "\",\"atflOpenApiUrl\":\"" + url + "\",\"atflNm\":\"" + name + "\"}";
    }

    private static JsonNode json(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
