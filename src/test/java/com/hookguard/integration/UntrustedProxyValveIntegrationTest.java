package com.hookguard.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "hookguard.scheduler.enabled=false",
                "hookguard.rate-limit.enabled=true",
                "hookguard.rate-limit.csrf-ip.max-requests=2",
                "hookguard.rate-limit.csrf-ip.window-seconds=60",
                "server.forward-headers-strategy=native",
                "server.tomcat.remoteip.remote-ip-header=x-forwarded-for",
                "server.tomcat.remoteip.protocol-header=x-forwarded-proto",
                "server.tomcat.remoteip.internal-proxies=198\\.51\\.100\\.250"
        }
)
class UntrustedProxyValveIntegrationTest {

    @LocalServerPort
    private int port;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    @Test
    void rejectsSpoofedForwardedProtoAndForwardedForFromUntrustedSource() throws Exception {
        // 127.0.0.1 is NOT in internal-proxies (only 198.51.100.250 is), so X-Forwarded-* must be ignored
        HttpRequest first = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/auth/csrf"))
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-For", "203.0.113.1")
                .GET()
                .build();
        HttpResponse<String> r1 = httpClient.send(first, HttpResponse.BodyHandlers.ofString());
        assertThat(r1.statusCode()).isEqualTo(200);
        assertThat(r1.headers().firstValue("Strict-Transport-Security")).isEmpty();

        HttpRequest second = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/auth/csrf"))
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-For", "203.0.113.2")
                .GET()
                .build();
        assertThat(httpClient.send(second, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);

        // Even with a third distinct spoofed X-Forwarded-For IP, real remoteAddr 127.0.0.1 hits limit -> 429
        HttpRequest third = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/auth/csrf"))
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-For", "203.0.113.3")
                .GET()
                .build();
        HttpResponse<String> r3 = httpClient.send(third, HttpResponse.BodyHandlers.ofString());
        assertThat(r3.statusCode()).isEqualTo(429);
        assertThat(r3.headers().firstValue("Retry-After")).isPresent();
    }
}
