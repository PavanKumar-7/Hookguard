package com.hookguard.integration;

import com.hookguard.entity.Organization;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.service.WebhookEventService;
import com.hookguard.service.WebhookSignatureService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "hookguard.scheduler.enabled=false",
                "hookguard.rate-limit.enabled=false"
        }
)
class BoundedWebhookBodyIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private OrganizationJpaRepository organizationRepository;

    @Autowired
    private OrganizationMemberJpaRepository memberRepository;

    @Autowired
    private WebhookEndpointJpaRepository endpointRepository;

    @Autowired
    private WebhookEventJpaRepository eventRepository;

    @Autowired
    private DeliveryAttemptJpaRepository attemptRepository;

    @Autowired
    private WebhookSignatureService signatureService;

    private WebhookEndpoint endpoint;
    private String secret;

    @BeforeEach
    void setUp() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();

        Organization org = organizationRepository.saveAndFlush(new Organization("Payload Guard Org", Instant.now()));
        secret = signatureService.generateSecret();
        endpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Bounded Endpoint", "https://example.com/hook", true, secret, org)
        );
    }

    @Test
    void acceptsExactlyOneMegabyteWithValidRawByteHmac() throws Exception {
        byte[] exactPayload = buildJsonPayloadOfExactByteLength(WebhookEventService.MAX_PAYLOAD_BYTES);
        assertThat(exactPayload).hasSize(WebhookEventService.MAX_PAYLOAD_BYTES);

        String signature = signatureService.computeSignatureHeader(exactPayload, secret);
        HttpResult result = sendFixedLength("evt_exact_1mb", "order.created", signature, exactPayload);

        assertThat(result.status()).isEqualTo(202);
        assertThat(result.body()).contains("\"status\":\"PENDING\"");
        assertThat(eventRepository.findByEndpoint_IdAndEventId(endpoint.getId(), "evt_exact_1mb")).isPresent();
    }

    @Test
    void rejectsOneByteOverOneMegabyteBeforeSignatureVerificationAndPersistence() throws Exception {
        byte[] overByOne = buildJsonPayloadOfExactByteLength(WebhookEventService.MAX_PAYLOAD_BYTES + 1);
        assertThat(overByOne).hasSize(WebhookEventService.MAX_PAYLOAD_BYTES + 1);

        HttpResult result = sendFixedLength("evt_over_1b", "order.created", "sha256=deadbeef", overByOne);

        assertThat(result.status()).isEqualTo(413);
        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void rejectsVeryLargeDeclaredContentLengthImmediatelyWithoutReadingBody() throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            String headers = "POST /api/webhooks/" + endpoint.getId() + "/events HTTP/1.1\r\n"
                    + "Host: localhost:" + port + "\r\n"
                    + "Content-Type: application/json\r\n"
                    + "X-Event-Id: evt_huge_len\r\n"
                    + "X-Event-Type: order.created\r\n"
                    + "Content-Length: 536870912\r\n"
                    + "Connection: close\r\n\r\n"
                    + "{\"tiny\":true}";

            OutputStream out = socket.getOutputStream();
            out.write(headers.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            socket.shutdownOutput();

            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(response).startsWith("HTTP/1.1 413");
            assertThat(eventRepository.count()).isZero();
        }
    }

    @Test
    void rejectsChunkedOversizedRequestWithoutContentLength() throws Exception {
        byte[] overPayload = buildJsonPayloadOfExactByteLength(WebhookEventService.MAX_PAYLOAD_BYTES + 4096);
        HttpResult result = sendChunked("evt_chunked_over", "order.created", "sha256=invalid", overPayload);

        assertThat(result.status()).isEqualTo(413);
        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void acceptsValidChunkedRequestWithoutContentLengthUsingExactRawBytes() throws Exception {
        byte[] rawPayload = "{  \"chunked\" : true , \"raw\" : \"kept\" }".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(rawPayload, secret);

        HttpResult result = sendChunked("evt_chunked_ok", "order.created", signature, rawPayload);

        assertThat(result.status()).isEqualTo(202);
        assertThat(eventRepository.findByEndpoint_IdAndEventId(endpoint.getId(), "evt_chunked_ok"))
                .get()
                .satisfies(saved -> assertThat(saved.getPayload()).isEqualTo(new String(rawPayload, StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsEmptyBodyAndMalformedUtf8() throws Exception {
        HttpResult emptyResult = sendFixedLength("evt_empty", "order.created", "sha256=invalid", new byte[0]);
        assertThat(emptyResult.status()).isEqualTo(400);

        byte[] invalidUtf8 = new byte[]{'{', '"', 'a', '"', ':', '"', (byte) 0xFF, (byte) 0xFE, '"', '}'};
        String sigForInvalidUtf8 = signatureService.computeSignatureHeader(invalidUtf8, secret);
        HttpResult utf8Result = sendFixedLength("evt_bad_utf8", "order.created", sigForInvalidUtf8, invalidUtf8);
        assertThat(utf8Result.status()).isEqualTo(400);
        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void rejectsConcurrentOversizedChunkedRequestsSafely() throws Exception {
        byte[] overPayload = buildJsonPayloadOfExactByteLength(WebhookEventService.MAX_PAYLOAD_BYTES + 2048);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                int idx = i;
                tasks.add(() -> sendChunked("evt_conc_" + idx, "order.created", "sha256=bad", overPayload).status());
            }
            List<Future<Integer>> futures = pool.invokeAll(tasks);
            for (Future<Integer> future : futures) {
                assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo(413);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(eventRepository.count()).isZero();
    }

    private HttpResult sendFixedLength(String eventId, String eventType, String signature, byte[] payload)
            throws IOException {
        HttpURLConnection conn = openWebhookConnection(eventId, eventType, signature);
        conn.setFixedLengthStreamingMode(payload.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
        }
        return readResponse(conn);
    }

    private HttpResult sendChunked(String eventId, String eventType, String signature, byte[] payload)
            throws IOException {
        HttpURLConnection conn = openWebhookConnection(eventId, eventType, signature);
        conn.setChunkedStreamingMode(4096);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
        } catch (IOException ignored) {
            // Tomcat may close the stream early after emitting HTTP 413 for oversized chunked streams.
        }
        return readResponse(conn);
    }

    private HttpURLConnection openWebhookConnection(String eventId, String eventType, String signature)
            throws IOException {
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/webhooks/" + endpoint.getId() + "/events");
        HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(5000);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("X-Event-Id", eventId);
        conn.setRequestProperty("X-Event-Type", eventType);
        if (signature != null) {
            conn.setRequestProperty("X-HookGuard-Signature", signature);
        }
        return conn;
    }

    private HttpResult readResponse(HttpURLConnection conn) throws IOException {
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        conn.disconnect();
        return new HttpResult(status, body);
    }

    private byte[] buildJsonPayloadOfExactByteLength(int targetLength) {
        byte[] prefix = "{\"pad\":\"".getBytes(StandardCharsets.US_ASCII);
        byte[] suffix = "\"}".getBytes(StandardCharsets.US_ASCII);
        int padLength = targetLength - prefix.length - suffix.length;
        byte[] result = new byte[targetLength];
        System.arraycopy(prefix, 0, result, 0, prefix.length);
        Arrays.fill(result, prefix.length, prefix.length + padLength, (byte) 'a');
        System.arraycopy(suffix, 0, result, prefix.length + padLength, suffix.length);
        return result;
    }

    private record HttpResult(int status, String body) {
    }
}
