package com.hookguard.integration;

import com.hookguard.config.RestClientConfig;
import com.hookguard.dto.DeliveryAttemptResult;
import com.hookguard.entity.Organization;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.exception.InvalidDestinationUrlException;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.DestinationUrlValidator;
import com.hookguard.service.DeliveryService;
import com.hookguard.service.RetryPolicy;
import com.hookguard.service.WebhookSignatureService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.delivery.allow-private-targets=true",
        "hookguard.delivery.connect-timeout-ms=500",
        "hookguard.delivery.read-timeout-ms=1000",
        "hookguard.delivery.total-deadline-ms=350"
})
class SsrfAndDeliveryHardeningIntegrationTest {

    @Autowired
    private DeliveryService deliveryService;

    @Autowired
    private OrganizationJpaRepository organizationRepository;

    @Autowired
    private OrganizationMemberJpaRepository memberRepository;

    @Autowired
    private AppUserJpaRepository userRepository;

    @Autowired
    private WebhookEndpointJpaRepository endpointRepository;

    @Autowired
    private WebhookEventJpaRepository eventRepository;

    @Autowired
    private DeliveryAttemptJpaRepository attemptRepository;

    @Autowired
    private WebhookSignatureService signatureService;

    @Autowired
    private RetryPolicy retryPolicy;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private HttpServer server;

    @BeforeEach
    void cleanDatabase() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void blocksDnsRebindingAtHttpClientDialTimeWithoutContactingLoopback() throws Exception {
        AtomicBoolean internalEndpointHit = new AtomicBoolean(false);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal-secret", exchange -> {
            internalEndpointHit.set(true);
            byte[] reply = "SECRET_METADATA".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        AtomicInteger lookupCount = new AtomicInteger(0);
        DestinationUrlValidator rebindingValidator = new DestinationUrlValidator(
                false,
                host -> {
                    int call = lookupCount.incrementAndGet();
                    if (call == 1) {
                        // First lookup during claimEventForDelivery returns a public IP
                        return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})};
                    }
                    // Second lookup inside HttpClient DnsResolver rebinds to loopback
                    return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{127, 0, 0, 1})};
                }
        );

        RestClient pinnedRestClient = new RestClientConfig().deliveryRestClient(
                RestClient.builder(),
                rebindingValidator,
                500,
                500
        );
        DeliveryService hardenedDelivery = new DeliveryService(
                eventRepository,
                attemptRepository,
                signatureService,
                rebindingValidator,
                retryPolicy,
                pinnedRestClient,
                transactionTemplate,
                2000L
        );

        WebhookEvent event = persistEvent("http://rebind.attacker.example:" + server.getAddress().getPort() + "/internal-secret");
        DeliveryAttemptResult result = hardenedDelivery.deliverEvent(event.getId());

        assertThat(lookupCount.get()).isGreaterThanOrEqualTo(2);
        assertThat(internalEndpointHit).isFalse();
        assertThat(result.success()).isFalse();
        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorMessage()).isEqualTo("Destination URL target address is not allowed");
    }

    @Test
    void blocksAllExtendedIpv4AndIpv6SpecialRangesAndMixedDnsRecords() throws Exception {
        DestinationUrlValidator strictValidator = new DestinationUrlValidator(
                false,
                host -> switch (host) {
                    case "mixed.example.com" -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34}),
                            InetAddress.getByAddress(host, new byte[]{(byte) 0xFE, (byte) 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1})
                    };
                    case "nat64.example.com" -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{0, 0x64, (byte) 0xFF, (byte) 0x9B, 0, 0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 1})
                    };
                    case "sixtofour.example.com" -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{0x20, 0x02, 127, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1})
                    };
                    case "teredo.example.com" -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{0x20, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1})
                    };
                    case "mapped.example.com" -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 127, 0, 0, 1})
                    };
                    case "aws6.example.com" -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{(byte) 0xFD, 0, 0x0E, (byte) 0xC2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x02, 0x54})
                    };
                    case "testnet.example.com" -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{(byte) 198, 51, 100, 10})
                    };
                    case "broadcast.example.com" -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{(byte) 255, (byte) 255, (byte) 255, (byte) 255})
                    };
                    default -> new InetAddress[]{
                            InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})
                    };
                }
        );

        String[] blockedUrls = {
                "https://mixed.example.com/hook",
                "https://nat64.example.com/hook",
                "https://sixtofour.example.com/hook",
                "https://teredo.example.com/hook",
                "https://mapped.example.com/hook",
                "https://aws6.example.com/hook",
                "https://testnet.example.com/hook",
                "https://broadcast.example.com/hook",
                "http://[64:ff9b::127.0.0.1]/hook",
                "http://[2002:7f00:1::1]/hook",
                "http://[::ffff:93.184.216.34]/hook",
                "http://[fd00:ec2::254]/latest/meta-data/",
                "http://192.0.2.1/hook",
                "http://198.18.0.1/hook",
                "http://203.0.113.1/hook",
                "http://255.255.255.255/hook"
        };

        for (String blocked : blockedUrls) {
            assertThatThrownBy(() -> strictValidator.validate(blocked))
                    .as("Expected SSRF rejection for %s", blocked)
                    .isInstanceOf(InvalidDestinationUrlException.class);
        }

        assertThat(strictValidator.validate("https://public.example.com/hook").getHost())
                .isEqualTo("public.example.com");
    }

    @Test
    void doesNotFollowRedirectsToInternalTargets() throws Exception {
        AtomicBoolean redirectTargetHit = new AtomicBoolean(false);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/start", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/forbidden-redirect");
            exchange.sendResponseHeaders(302, -1);
        });
        server.createContext("/forbidden-redirect", exchange -> {
            redirectTargetHit.set(true);
            exchange.sendResponseHeaders(200, -1);
        });
        server.start();

        WebhookEvent event = persistEvent("http://127.0.0.1:" + port + "/start");
        DeliveryAttemptResult result = deliveryService.deliverEvent(event.getId());

        assertThat(redirectTargetHit).isFalse();
        assertThat(result.success()).isFalse();
        assertThat(result.httpStatus()).isEqualTo(302);
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
    }

    @Test
    void enforcesTotalDeliveryDeadlineAgainstSlowDripResponses() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/slow-drip", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                for (int i = 0; i < 20; i++) {
                    os.write('x');
                    os.flush();
                    Thread.sleep(60);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
                // Client closed stream on deadline expiration
            }
        });
        server.start();

        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/slow-drip");
        DeliveryAttemptResult result = deliveryService.deliverEvent(event.getId());

        assertThat(result.success()).isFalse();
        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorMessage()).isEqualTo("Destination connection timed out");
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
    }

    @Test
    void disablesKeepAlivePoolingSoDnsValidationRunsOnEveryDelivery() throws Exception {
        AtomicInteger dnsLookupCount = new AtomicInteger(0);
        AtomicInteger serverHits = new AtomicInteger(0);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/no-pool", exchange -> {
            serverHits.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        DestinationUrlValidator countingValidator = new DestinationUrlValidator(
                true,
                host -> {
                    dnsLookupCount.incrementAndGet();
                    return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{127, 0, 0, 1})};
                }
        );

        RestClient unpooledClient = new RestClientConfig().deliveryRestClient(
                RestClient.builder(),
                countingValidator,
                500,
                500
        );
        DeliveryService delivery = new DeliveryService(
                eventRepository,
                attemptRepository,
                signatureService,
                countingValidator,
                retryPolicy,
                unpooledClient,
                transactionTemplate,
                2000L
        );

        String targetUrl = "http://nopool.example.test:" + server.getAddress().getPort() + "/no-pool";
        WebhookEvent event1 = persistEvent(targetUrl);
        WebhookEvent event2 = persistEvent(targetUrl);

        assertThat(delivery.deliverEvent(event1.getId()).success()).isTrue();
        int lookupsAfterFirst = dnsLookupCount.get();
        assertThat(delivery.deliverEvent(event2.getId()).success()).isTrue();

        assertThat(serverHits.get()).isEqualTo(2);
        assertThat(lookupsAfterFirst).isGreaterThanOrEqualTo(1);
        assertThat(dnsLookupCount.get()).isGreaterThan(lookupsAfterFirst);
    }

    private WebhookEvent persistEvent(String targetUrl) {
        Organization org = organizationRepository.saveAndFlush(new Organization("SSRF Test Org", Instant.now()));
        WebhookEndpoint endpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Test Endpoint", targetUrl, true, signatureService.generateSecret(), org)
        );
        return eventRepository.saveAndFlush(
                new WebhookEvent(
                        "evt_" + System.nanoTime(),
                        "order.created",
                        "{\"test\":true}",
                        5,
                        null,
                        Instant.now(),
                        endpoint
                )
        );
    }
}
