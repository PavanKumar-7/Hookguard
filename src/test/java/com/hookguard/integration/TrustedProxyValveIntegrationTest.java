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
                "hookguard.rate-limit.enabled=false",
                "server.forward-headers-strategy=native",
                "server.tomcat.remoteip.remote-ip-header=x-forwarded-for",
                "server.tomcat.remoteip.protocol-header=x-forwarded-proto",
                "server.tomcat.remoteip.internal-proxies=127\\.0\\.0\\.1|::1|0:0:0:0:0:0:0:1"
        }
)
class TrustedProxyValveIntegrationTest {

    @LocalServerPort
    private int port;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    @Test
    void trustedLoopbackProxyEmitsHstsWithoutIncludeSubDomainsAndHandlesMalformedForwardedForSafely() throws Exception {
        HttpRequest proxiedHttpsRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/health"))
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-For", "198.51.100.10")
                .GET()
                .build();

        HttpResponse<String> proxiedResponse = httpClient.send(proxiedHttpsRequest, HttpResponse.BodyHandlers.ofString());
        assertThat(proxiedResponse.statusCode()).isEqualTo(200);
        String hsts = proxiedResponse.headers().firstValue("Strict-Transport-Security").orElse(null);
        assertThat(hsts).isNotNull().contains("max-age=31536000").doesNotContain("includeSubDomains");

        // Malformed X-Forwarded-For does not crash request handling
        HttpRequest malformedHeaderRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/health"))
                .header("X-Forwarded-For", "malformed@@ip, , 203.0.113.999")
                .GET()
                .build();

        HttpResponse<String> malformedResponse = httpClient.send(malformedHeaderRequest, HttpResponse.BodyHandlers.ofString());
        assertThat(malformedResponse.statusCode()).isEqualTo(200);
        assertThat(malformedResponse.headers().firstValue("Strict-Transport-Security")).isEmpty();
    }
}
