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
import com.pms.dto.response.InquiryAttachmentResponse;
import com.pms.exception.BusinessException;
import com.pms.exception.PrivateFileNotFoundException;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.LotteonInquiryAttachmentRepository;
import com.pms.service.PrivateFileStorage;
import com.pms.service.inquiry.LotteonInquiryAttachmentRecorder.AttachmentRow;
import com.pms.service.lotteon.LotteonApiClient;
import com.pms.service.lotteon.LotteonFileException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

/**
 * FEATURE_2612_19: reading {@code atflList} (R7 · R9), the storage key and type (D19 · D26), the round rules (D27), the
 * detail answer (D22), the file (D30) and the retry (D28).
 */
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

    @Test
    void getAttachments_mapsEveryStatus() {
        given(repository.findByCustomerInquiry_IdOrderBySeqAsc(77L)).willReturn(List.of(
                attachment(1).status(LotteonInquiryAttachmentStatus.STORED).storedKey("k").contentType("image/png")
                        .build(),
                attachment(2).status(LotteonInquiryAttachmentStatus.STORED).storedKey("k")
                        .contentType("application/octet-stream").build(),
                attachment(3).build(),
                attachment(4).status(LotteonInquiryAttachmentStatus.FAILED).failureReason("만료된 파일입니다").build(),
                attachment(5).status(LotteonInquiryAttachmentStatus.FAILED).build(),
                attachment(6).status(LotteonInquiryAttachmentStatus.TOO_LARGE).build()));

        assertThat(service.getAttachments(77L)).containsExactly(
                new InquiryAttachmentResponse(5L, 1, true, true, null, false),
                new InquiryAttachmentResponse(5L, 2, true, false, null, false),
                new InquiryAttachmentResponse(5L, 3, false, false, "첨부파일을 불러오지 못했습니다", true),
                new InquiryAttachmentResponse(5L, 4, false, false, "만료된 파일입니다", true),
                new InquiryAttachmentResponse(5L, 5, false, false, "첨부파일을 불러오지 못했습니다", true),
                new InquiryAttachmentResponse(5L, 6, false, false, "첨부파일이 너무 커서 저장할 수 없습니다", false));
    }

    @Test
    void getFile_returnsTheCopyWithItsName() {
        found(attachment(1).fileExt("pdf").storedKey("k").contentType("application/octet-stream").build());
        given(privateFileStorage.get("k")).willReturn(PDF);

        InquiryAttachmentFile file = service.getFile(77L, 5L);

        assertThat(file.content()).isEqualTo(PDF);
        assertThat(file.contentType()).isEqualTo("application/octet-stream");
        assertThat(file.fileName()).isEqualTo("첨부 1.pdf");
    }

    @Test
    void getFile_withoutAnExtension_usesTheNumberOnly() {
        found(attachment(2).storedKey("k").contentType("application/octet-stream").build());
        given(privateFileStorage.get("k")).willReturn(PDF);

        assertThat(service.getFile(77L, 5L).fileName()).isEqualTo("첨부 2");
    }

    @Test
    void getFile_otherInquiryOrNoCopy_is404() {
        given(repository.findByIdAndCustomerInquiry_Id(5L, 78L)).willReturn(Optional.empty());
        found(attachment(1).build());

        assertThatThrownBy(() -> service.getFile(78L, 5L)).isInstanceOf(ResourceNotFoundException.class);
        assertBusinessError(() -> service.getFile(77L, 5L), HttpStatus.NOT_FOUND, "첨부파일을 불러오지 못했습니다");
        verifyNoInteractions(privateFileStorage);
    }

    @Test
    void getFile_objectGone_is410_otherErrors502() {
        found(attachment(1).storedKey("k").contentType("image/png").build());
        given(privateFileStorage.get("k")).willThrow(new PrivateFileNotFoundException("k", null))
                .willThrow(new IllegalStateException("s3"));

        assertBusinessError(() -> service.getFile(77L, 5L), HttpStatus.GONE, "지운 첨부입니다");
        assertBusinessError(() -> service.getFile(77L, 5L), HttpStatus.BAD_GATEWAY, "첨부파일을 불러오지 못했습니다");
    }

    @Test
    void retry_fetchesAndReturnsTheNewState() {
        found(attachment(1).status(LotteonInquiryAttachmentStatus.FAILED).build(),
                attachment(1).status(LotteonInquiryAttachmentStatus.STORED).storedKey("k").contentType("image/png")
                        .build());
        given(lotteonApiClient.downloadFile(url(1), "KEY")).willReturn(PNG);

        InquiryAttachmentResponse response = service.retry(77L, 5L);

        verify(lotteonApiClient, times(1)).downloadFile(url(1), "KEY");
        verify(privateFileStorage, times(1)).put("tenants/3/inquiry-attachments/77/1", PNG, "image/png");
        assertThat(response.stored()).isTrue();
        assertThat(response.image()).isTrue();
    }

    @Test
    void retry_failedAgain_returnsTheReason() {
        found(attachment(1).build(),
                attachment(1).status(LotteonInquiryAttachmentStatus.FAILED).failureReason("인증 오류").build());
        given(lotteonApiClient.downloadFile(url(1), "KEY"))
                .willThrow(new LotteonFileException(LotteonFileException.Reason.STOP_ROUND, "인증 오류"));

        InquiryAttachmentResponse response = service.retry(77L, 5L);

        verify(recorder).recordFetchFailure(5L, LotteonInquiryAttachmentStatus.FAILED, "인증 오류");
        assertThat(response).isEqualTo(new InquiryAttachmentResponse(5L, 1, false, false, "인증 오류", true));
    }

    @Test
    void retry_copyOrTooLarge_neverCallsLotteon() {
        found(attachment(1).status(LotteonInquiryAttachmentStatus.STORED).storedKey("k").contentType("image/png")
                        .build(),
                attachment(1).status(LotteonInquiryAttachmentStatus.TOO_LARGE).build());

        assertThat(service.retry(77L, 5L)).isEqualTo(new InquiryAttachmentResponse(5L, 1, true, true, null, false));
        assertThat(service.retry(77L, 5L)).isEqualTo(
                new InquiryAttachmentResponse(5L, 1, false, false, "첨부파일이 너무 커서 저장할 수 없습니다", false));
        verifyNoInteractions(lotteonApiClient, recorder);
    }

    @Test
    void retry_devServerThenStorage_is503() {
        found(attachment(1).build());
        given(privateFileStorage.isReady()).willReturn(false);

        properties.setOutboundEnabled(false);
        assertBusinessError(() -> service.retry(77L, 5L), HttpStatus.SERVICE_UNAVAILABLE,
                "개발 서버에서는 롯데ON 을 부르지 않습니다");

        properties.setOutboundEnabled(true);
        assertBusinessError(() -> service.retry(77L, 5L), HttpStatus.SERVICE_UNAVAILABLE,
                "첨부 저장 공간이 아직 준비되지 않았습니다");

        verifyNoInteractions(lotteonApiClient, recorder);
    }

    /** Attachment 5 of inquiry 77, asked 30 days ago; PENDING unless the test says otherwise. */
    private LotteonInquiryAttachment.LotteonInquiryAttachmentBuilder attachment(int seq) {
        return LotteonInquiryAttachment.builder().id(5L).tenantId(3L)
                .customerInquiry(CustomerInquiry.builder().id(77L).marketplaceAccount(account)
                        .inquiredAt(LocalDateTime.now().minusDays(30)).build())
                .fileId("F" + seq).openApiUrl(url(seq)).seq(seq)
                .status(LotteonInquiryAttachmentStatus.PENDING);
    }

    /** What each read of attachment 5 returns, in order. */
    private void found(LotteonInquiryAttachment first, LotteonInquiryAttachment... next) {
        given(repository.findByIdAndCustomerInquiry_Id(5L, 77L)).willReturn(Optional.of(first),
                Arrays.stream(next).map(Optional::of).<Optional<LotteonInquiryAttachment>>toArray(Optional[]::new));
    }

    private static void assertBusinessError(ThrowingCallable call, HttpStatus status, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getMessage()).isEqualTo(message);
        });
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
