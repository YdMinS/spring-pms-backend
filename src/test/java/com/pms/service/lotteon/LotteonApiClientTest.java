package com.pms.service.lotteon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pms.config.LotteonProperties;
import com.pms.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** FEATURE_2610_24: bearer key (D4) · dev stop (D8) · LotteON text on failure (D23) · per-line results. */
class LotteonApiClientTest {

    private static final String URL1 = "https://openapi.lotteon.com/v1/openapi/customer/v1/downloadInquiryFile/F1";
    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x01};

    private LotteonProperties properties;
    private MockRestServiceServer server;
    private LotteonApiClient client;

    @BeforeEach
    void setUp() {
        properties = new LotteonProperties();
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new LotteonApiClient(builder, properties);
    }

    @Test
    void post_sendsTheKeyAsBearer_andTheJsonBody() {
        server.expect(requestTo("https://openapi.lotteon.com" + LotteonPaths.PRODUCT_STATUS))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer key-1"))
                .andExpect(content().json("{\"spdNo\":\"LO1\"}"))
                .andRespond(withSuccess("{\"returnCode\":\"0000\",\"data\":[]}", MediaType.APPLICATION_JSON));

        JsonNode body = client.post(LotteonPaths.PRODUCT_STATUS, Map.of("spdNo", "LO1"), "key-1");

        assertThat(body.path("returnCode").asText()).isEqualTo("0000");
        server.verify();
    }

    @Test
    void getCategory_goesToTheCategoryHost() {
        server.expect(requestTo("https://onpick-api.lotteon.com" + LotteonPaths.STANDARD_CATEGORY + "&skip=0"))
                .andExpect(header("Authorization", "Bearer key-1"))
                .andRespond(withSuccess("{\"itemList\":[]}", MediaType.APPLICATION_JSON));

        assertThat(client.getCategory(LotteonPaths.STANDARD_CATEGORY + "&skip=0", "key-1").has("itemList")).isTrue();
        server.verify();
    }

    @Test
    void outboundDisabled_is503_withoutCalling() {
        properties.setOutboundEnabled(false);

        assertThatThrownBy(() -> client.get(LotteonPaths.IDENTITY, "key-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("개발 서버에서는 롯데ON 을 부르지 않습니다")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        server.verify();
    }

    @Test
    void returnCodeNotSuccess_is502_withLotteonText() {
        server.expect(requestTo("https://openapi.lotteon.com" + LotteonPaths.IDENTITY))
                .andRespond(withSuccess("{\"returnCode\":\"3000\",\"message\":\"처리중 오류가 발생하였습니다.\"}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.get(LotteonPaths.IDENTITY, "key-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("처리중 오류가 발생하였습니다.")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    void httpError_is502_withLotteonTextOrTheFallback() {
        server.expect(requestTo("https://openapi.lotteon.com" + LotteonPaths.IDENTITY))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"message\":\"등록되지 않은 OpenAPI Key 입니다.\"}"));

        assertThatThrownBy(() -> client.get(LotteonPaths.IDENTITY, "bad"))
                .hasMessage("등록되지 않은 OpenAPI Key 입니다.");

        server.reset();
        server.expect(requestTo("https://openapi.lotteon.com" + LotteonPaths.IDENTITY))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertThatThrownBy(() -> client.get(LotteonPaths.IDENTITY, "bad"))
                .hasMessage("롯데ON 응답 오류(HTTP 429)");
    }

    @Test
    void lineFailure_isTheFirstFailedLinesText() throws Exception {
        JsonNode ok = new ObjectMapper().readTree("{\"data\":[{\"resultCode\":\"0000\"}]}");
        JsonNode failed = new ObjectMapper().readTree("{\"message\":\"정상\",\"data\":[{\"resultCode\":\"0000\"},"
                + "{\"resultCode\":\"1001\",\"resultMessage\":\"[원산지코드]은 필수입력입니다.\"}]}");

        assertThat(LotteonApiClient.lineFailure(ok)).isNull();
        assertThat(LotteonApiClient.lineFailure(failed)).isEqualTo("[원산지코드]은 필수입력입니다.");
    }

    @Test
    void postList_treatsReturnCode3000AsAnEmptyAnswer() {
        server.expect(requestTo("https://openapi.lotteon.com" + LotteonPaths.CANCEL_LIST))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"returnCode\":\"3000\",\"message\":\"조회내역이 없습니다.\"}",
                        MediaType.APPLICATION_JSON));

        JsonNode body = client.postList(LotteonPaths.CANCEL_LIST, Map.of(), "key-1");

        assertThat(body.has("data")).isFalse();
        server.verify();
    }

    @Test
    void post_stillFailsOnReturnCode3000() {
        server.expect(requestTo("https://openapi.lotteon.com" + LotteonPaths.CANCEL_LIST))
                .andRespond(withSuccess("{\"returnCode\":\"3000\",\"message\":\"조회내역이 없습니다.\"}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.post(LotteonPaths.CANCEL_LIST, Map.of(), "key-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("조회내역이 없습니다.")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    // ---------------------------------------------------------------- downloadFile (FEATURE_2612_19)

    @Test
    void downloadFile_sendsTheFileHeaders_andReturnsTheBytes() {
        server.expect(requestTo(URL1))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer key-1"))
                .andExpect(header("Accept", "*/*"))
                .andExpect(header("Accept-Language", "ko"))
                .andExpect(header("X-Timezone", "GMT+09:00"))
                .andRespond(withSuccess(PNG, MediaType.APPLICATION_JSON));

        assertThat(client.downloadFile(URL1, "key-1")).isEqualTo(PNG);
        server.verify();
    }

    @Test
    void downloadFile_outboundDisabled_is503_withoutCalling() {
        properties.setOutboundEnabled(false);

        assertThatThrownBy(() -> client.downloadFile(URL1, "key-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("개발 서버에서는 롯데ON 을 부르지 않습니다")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        server.verify();
    }

    @Test
    void downloadFile_otherHostOrPlainHttp_isRejected_withoutCalling() {
        for (String url : List.of("http://openapi.lotteon.com/f", "https://evil.example.com/f",
                "https://openapi.lotteon.com@evil.example.com/f")) {
            // No expectation is set, so any request would fail with an AssertionError instead.
            assertFileFailure(url, LotteonFileException.Reason.REJECTED, null);
        }
    }

    @Test
    void downloadFile_authAndLimitErrors_stopTheRound() {
        for (HttpStatus status : List.of(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN,
                HttpStatus.TOO_MANY_REQUESTS)) {
            respondOnce(withStatus(status).contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"인증 오류\"}"));
            assertFileFailure(URL1, LotteonFileException.Reason.STOP_ROUND, "인증 오류");
        }
    }

    @Test
    void downloadFile_connectionFailure_stopsTheRound() {
        respondOnce(withException(new IOException("reset")));

        assertFileFailure(URL1, LotteonFileException.Reason.STOP_ROUND, null);
    }

    @Test
    void downloadFile_redirectOrServerError_isRejected() {
        respondOnce(withStatus(HttpStatus.FOUND).location(URI.create("https://evil.example.com/f")));
        assertFileFailure(URL1, LotteonFileException.Reason.REJECTED, null);
        server.verify();

        respondOnce(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertFileFailure(URL1, LotteonFileException.Reason.REJECTED, null);
        server.verify();
    }

    @Test
    void downloadFile_emptyOrResultCodeJson_isRejected() {
        respondOnce(withSuccess());
        assertFileFailure(URL1, LotteonFileException.Reason.REJECTED, null);

        respondOnce(withSuccess("{\"returnCode\":\"9999\",\"message\":\"파일이 없습니다\"}",
                MediaType.APPLICATION_OCTET_STREAM));
        assertFileFailure(URL1, LotteonFileException.Reason.REJECTED, "파일이 없습니다");

        respondOnce(withSuccess("{\"rsltCd\":\"3000\",\"rsltMsg\":\"만료된 파일입니다\"}", MediaType.APPLICATION_JSON));
        assertFileFailure(URL1, LotteonFileException.Reason.REJECTED, "만료된 파일입니다");
    }

    @Test
    void downloadFile_sizeLimit() {
        respondOnce(withSuccess(new byte[20_971_520], MediaType.APPLICATION_OCTET_STREAM));
        assertThat(client.downloadFile(URL1, "key-1")).hasSize(20_971_520);

        respondOnce(withSuccess(new byte[20_971_521], MediaType.APPLICATION_OCTET_STREAM));
        assertFileFailure(URL1, LotteonFileException.Reason.TOO_LARGE, null);
    }

    /** A real socket: MockRestServiceServer cannot answer with headers and then a stalled body. */
    @Test
    void downloadFile_stalledBody_stopsTheRoundAtTheTimeLimit() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CountDownLatch partSent = new CountDownLatch(1);
            CountDownLatch testDone = new CountDownLatch(1);
            Thread stalledServer = new Thread(() -> {
                try (Socket connection = socket.accept()) {
                    connection.getInputStream().read(new byte[8192]);
                    connection.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n"
                            + "Content-Length: 1000\r\n\r\npart").getBytes(StandardCharsets.US_ASCII));
                    connection.getOutputStream().flush();
                    partSent.countDown();
                    testDone.await(30, TimeUnit.SECONDS);
                } catch (IOException | InterruptedException e) {
                    // The test fails on its own assertions.
                }
            });
            stalledServer.setDaemon(true);
            stalledServer.start();

            // Same request factory type as RestClientConfig; only the address is turned to the local plain socket.
            JdkClientHttpRequestFactory jdkFactory = new JdkClientHttpRequestFactory();
            jdkFactory.setReadTimeout(Duration.ofSeconds(5));
            URI local = URI.create("http://127.0.0.1:" + socket.getLocalPort() + "/f");
            LotteonApiClient socketClient = new LotteonApiClient(RestClient.builder()
                    .requestFactory((uri, httpMethod) -> jdkFactory.createRequest(local, httpMethod)), properties);

            try {
                assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                        assertThatThrownBy(() -> socketClient.downloadFile(URL1, "key-1", Duration.ofSeconds(1)))
                                .isInstanceOfSatisfying(LotteonFileException.class, e -> {
                                    assertThat(e.getReason()).isEqualTo(LotteonFileException.Reason.STOP_ROUND);
                                    assertThat(e.getMessage()).isNull();
                                }));
                assertThat(partSent.getCount()).isZero();
            } finally {
                testDone.countDown();
            }
        }
    }

    private void respondOnce(ResponseCreator response) {
        server.reset();
        server.expect(requestTo(URL1)).andRespond(response);
    }

    private void assertFileFailure(String url, LotteonFileException.Reason reason, String text) {
        assertThatThrownBy(() -> client.downloadFile(url, "key-1"))
                .isInstanceOfSatisfying(LotteonFileException.class, e -> {
                    assertThat(e.getReason()).isEqualTo(reason);
                    assertThat(e.getMessage()).isEqualTo(text);
                });
    }
}
