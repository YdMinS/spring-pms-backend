package com.pms.service.lotteon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pms.config.LotteonProperties;
import com.pms.exception.BusinessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The single client for the LotteON Open API (FEATURE_2610_24 / D35).
 * Every call carries the seller's own key as a bearer token. The JSON calls return the parsed response;
 * {@link #downloadFile} returns the bytes of a customer inquiry attachment (FEATURE_2612_19 / D16).
 *
 * <p><b>Rules</b></p>
 * <ul>
 *   <li>D8 — {@code oklyx.lotteon.outbound-enabled=false} (dev · local) → 503 {@value #OUTBOUND_DISABLED_MESSAGE}
 *       before any network I/O. No exception for category lookups (D10).</li>
 *   <li>D23 · D30 — an HTTP error (429 included), or a body whose {@code returnCode} is not {@code 0000}, becomes a
 *       502 whose message is LotteON's own text ({@link #messageOf}) — except {@value #NO_DATA} through
 *       {@link #postList}, which is an empty answer (D66 · R28). Per-line results ({@code data[].resultCode})
 *       are the caller's to read ({@link #lineFailure}).</li>
 *   <li>FEATURE_2612_19 — {@link #downloadFile} does not follow the 502 rule above: its failures are
 *       {@link LotteonFileException} (the outbound stop is still the 503).</li>
 * </ul>
 *
 * <p>❌ Do not call the LotteON API from anywhere else, and never put a LotteON key getter on
 * {@code MarketplaceAccount} (read it with {@link LotteonCredentials#of}).</p>
 */
@Component
public class LotteonApiClient {

    public static final String OUTBOUND_DISABLED_MESSAGE = "개발 서버에서는 롯데ON 을 부르지 않습니다";
    static final String FALLBACK_MESSAGE_PREFIX = "롯데ON 응답 오류(HTTP ";
    static final String SUCCESS = "0000";
    /**
     * FEATURE_2611_23 / D66 · R28: the {@code returnCode} the LotteON list APIs answer when the window holds nothing —
     * an empty answer for {@link #postList}, still a failure for {@link #post}.
     */
    static final String NO_DATA = "3000";

    /** FEATURE_2612_19 / D20: the largest attachment {@link #downloadFile} returns (20MB). */
    static final int MAX_FILE_BYTES = 20_971_520;

    /**
     * FEATURE_2612_19 / D27: the longest {@link #downloadFile} reads one response body. The shared read timeout ends
     * when the headers arrive, so without this a body that stalls would hold the sync thread forever.
     */
    static final Duration FILE_BODY_TIMEOUT = Duration.ofSeconds(60);

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RestClient restClient;
    private final LotteonProperties properties;

    public LotteonApiClient(RestClient.Builder builder, LotteonProperties properties) {
        this.restClient = builder.build();
        this.properties = properties;
    }

    public JsonNode get(String path, String apiKey) {
        return execute(HttpMethod.GET, properties.getBaseUrl() + path, null, apiKey, true);
    }

    public JsonNode post(String path, Object body, String apiKey) {
        return execute(HttpMethod.POST, properties.getBaseUrl() + path, body, apiKey, true);
    }

    /**
     * FEATURE_2611_23 / D66 · R28: {@link #post} for the LotteON list APIs only — a {@code returnCode} of
     * {@value #NO_DATA} (nothing in the window) is an empty answer {@code {}}; any other code but {@code 0000} is the
     * same 502 as {@link #post}. ❌ Do not use it for writes or for product calls.
     */
    public JsonNode postList(String path, Object body, String apiKey) {
        JsonNode node = execute(HttpMethod.POST, properties.getBaseUrl() + path, body, apiKey, false);
        JsonNode returnCode = node.get("returnCode");
        if (returnCode != null && !returnCode.isNull()) {
            if (NO_DATA.equals(returnCode.asText())) {
                return JSON.createObjectNode();
            }
            if (!SUCCESS.equals(returnCode.asText())) {
                throw new BusinessException(messageOf(node, 200), HttpStatus.BAD_GATEWAY);
            }
        }
        return node;
    }

    /** [205] on the category host — its answer has no {@code returnCode} ({@code itemList} only). */
    public JsonNode getCategory(String pathAndQuery, String apiKey) {
        return execute(HttpMethod.GET, properties.getCategoryBaseUrl() + pathAndQuery, null, apiKey, false);
    }

    /**
     * FEATURE_2612_19 / D16 · D19 ~ D21: the bytes of one customer inquiry attachment. The key goes only to an
     * {@code https} address on the {@code oklyx.lotteon.base-url} host, and a redirect is not followed (the shared
     * request factory never follows one).
     *
     * @param url {@code atflOpenApiUrl} exactly as LotteON sent it
     * @throws LotteonFileException when no file came back — its message is LotteON's own text or null
     */
    public byte[] downloadFile(String url, String apiKey) {
        return downloadFile(url, apiKey, FILE_BODY_TIMEOUT);
    }

    /** Package-private so that a test can shorten the body time limit. */
    byte[] downloadFile(String url, String apiKey, Duration bodyTimeout) {
        if (!properties.isOutboundEnabled()) {
            throw new BusinessException(OUTBOUND_DISABLED_MESSAGE, HttpStatus.SERVICE_UNAVAILABLE);
        }
        // A URI, not a String: a String goes through template encoding, which changes the value.
        URI uri = lotteonFileUri(url);
        try {
            return restClient.get().uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .header(HttpHeaders.ACCEPT, "*/*")
                    .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")
                    .header("X-Timezone", "GMT+09:00")
                    .exchange((request, response) -> readFile(response, bodyTimeout));
        } catch (ResourceAccessException e) {
            throw new LotteonFileException(LotteonFileException.Reason.STOP_ROUND, null);
        }
    }

    /** D21: the key must not leave for any other server. */
    private URI lotteonFileUri(String url) {
        try {
            URI uri = new URI(url == null ? "" : url);
            String lotteonHost = URI.create(properties.getBaseUrl()).getHost();
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getHost().equalsIgnoreCase(lotteonHost)) {
                return uri;
            }
        } catch (URISyntaxException e) {
            // Unreadable address: rejected below, without the address in the message.
        }
        throw new LotteonFileException(LotteonFileException.Reason.REJECTED, null);
    }

    private static byte[] readFile(ClientHttpResponse response, Duration bodyTimeout) throws IOException {
        InputStream body = response.getBody();
        byte[] content = readBody(body, bodyTimeout);
        boolean tooLarge = content.length > MAX_FILE_BYTES;
        if (tooLarge) {
            // Closed here because closing the response would first read the rest of the body to its end.
            body.close();
        }
        int status = response.getStatusCode().value();
        if (status == 401 || status == 403 || status == 429) {
            throw new LotteonFileException(LotteonFileException.Reason.STOP_ROUND, lotteonText(parse(content)));
        }
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new LotteonFileException(LotteonFileException.Reason.REJECTED, lotteonText(parse(content)));
        }
        if (tooLarge) {
            throw new LotteonFileException(LotteonFileException.Reason.TOO_LARGE, null);
        }
        if (content.length == 0) {
            throw new LotteonFileException(LotteonFileException.Reason.REJECTED, null);
        }
        // D19: a result code means an error answer, whatever its value and whatever the Content-Type says.
        JsonNode node = parse(content);
        if (node.isObject() && (node.has("returnCode") || node.has("rsltCd"))) {
            throw new LotteonFileException(LotteonFileException.Reason.REJECTED, lotteonText(node));
        }
        return content;
    }

    /**
     * Reads up to one byte over {@link #MAX_FILE_BYTES}. At the time limit the body is closed from the timer thread,
     * which ends the blocked read; whatever was read by then is dropped, so a partial file is never returned.
     */
    private static byte[] readBody(InputStream body, Duration bodyTimeout) throws IOException {
        CompletableFuture<Void> reading = new CompletableFuture<>();
        reading.orTimeout(bodyTimeout.toMillis(), TimeUnit.MILLISECONDS).whenComplete((done, timeout) -> {
            if (timeout != null) {
                closeQuietly(body);
            }
        });
        byte[] content;
        boolean timedOut;
        try {
            content = body.readNBytes(MAX_FILE_BYTES + 1);
        } finally {
            // Also cancels the timer. False when the time limit was reached first.
            timedOut = !reading.complete(null);
        }
        if (timedOut) {
            throw new LotteonFileException(LotteonFileException.Reason.STOP_ROUND, null);
        }
        return content;
    }

    private static void closeQuietly(InputStream body) {
        try {
            body.close();
        } catch (IOException e) {
            // The download already ends as STOP_ROUND.
        }
    }

    /** R3: LotteON's own text of a file failure; none → null (no 「롯데ON 응답 오류」 fallback, unlike messageOf). */
    private static String lotteonText(JsonNode node) {
        if (!node.isObject()) {
            return null;
        }
        for (String field : List.of("rsltMsg", "rslt", "message")) {
            String text = LotteonOrderRows.text(node, field);
            if (text != null) {
                return text;
            }
        }
        return null;
    }

    private JsonNode execute(HttpMethod method, String url, Object body, String apiKey, boolean checkReturnCode) {
        if (!properties.isOutboundEnabled()) {
            throw new BusinessException(OUTBOUND_DISABLED_MESSAGE, HttpStatus.SERVICE_UNAVAILABLE);
        }
        RestClient.RequestBodySpec request = restClient.method(method).uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .accept(MediaType.APPLICATION_JSON);
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        String raw;
        try {
            raw = request.retrieve().body(String.class);
        } catch (RestClientResponseException e) {
            throw new BusinessException(messageOf(parse(e.getResponseBodyAsString()), e.getStatusCode().value()),
                    HttpStatus.BAD_GATEWAY);
        }
        JsonNode node = parse(raw);
        if (checkReturnCode) {
            JsonNode returnCode = node.get("returnCode");
            if (returnCode != null && !returnCode.isNull() && !SUCCESS.equals(returnCode.asText())) {
                throw new BusinessException(messageOf(node, 200), HttpStatus.BAD_GATEWAY);
            }
        }
        return node;
    }

    /** LotteON's own text ({@code message}); none → 「롯데ON 응답 오류(HTTP {n})」. */
    public static String messageOf(JsonNode node, int httpStatus) {
        JsonNode message = node == null ? null : node.get("message");
        if (message != null && message.isTextual() && !message.asText().isBlank()) {
            return message.asText();
        }
        return FALLBACK_MESSAGE_PREFIX + httpStatus + ")";
    }

    /**
     * D23: the first {@code data[]} line whose {@code resultCode} is not {@code 0000} → its {@code resultMessage}
     * (else the body's {@code message}); null when every line succeeded.
     */
    public static String lineFailure(JsonNode body) {
        for (JsonNode line : body.path("data")) {
            String code = line.path("resultCode").asText(null);
            if (code != null && !SUCCESS.equals(code)) {
                String text = line.path("resultMessage").asText("");
                return text.isBlank() ? messageOf(body, 200) : text;
            }
        }
        return null;
    }

    /** Bytes that are not JSON (a real file) → an empty object. */
    private static JsonNode parse(byte[] raw) {
        try {
            return JSON.readTree(raw);
        } catch (IOException e) {
            return JSON.createObjectNode();
        }
    }

    private static JsonNode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return JSON.createObjectNode();
        }
        try {
            return JSON.readTree(raw);
        } catch (IOException e) {
            return JSON.createObjectNode();
        }
    }
}
