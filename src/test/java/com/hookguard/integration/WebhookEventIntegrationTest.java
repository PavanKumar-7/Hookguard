package com.hookguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.HookGuardUserPrincipal;
import com.hookguard.service.WebhookEventService;
import com.hookguard.service.WebhookSignatureService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "hookguard.scheduler.enabled=false")
@AutoConfigureMockMvc
class WebhookEventIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private WebhookSignatureService signatureService;

    @Autowired
    private DeliveryAttemptJpaRepository attemptRepository;

    @Autowired
    private WebhookEventJpaRepository eventRepository;

    @Autowired
    private WebhookEndpointJpaRepository endpointRepository;

    @Autowired
    private OrganizationJpaRepository organizationRepository;

    @Autowired
    private OrganizationMemberJpaRepository memberRepository;

    @Autowired
    private AppUserJpaRepository userRepository;

    private Organization defaultOrganization;
    private AppUser testUser;
    private HookGuardUserPrincipal testPrincipal;

    @BeforeEach
    void cleanDatabase() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();
        defaultOrganization = organizationRepository.saveAndFlush(new Organization("Default Organization", Instant.now()));
        testUser = userRepository.saveAndFlush(
                new AppUser("webhook-admin@example.com", "hashed", "Webhook Admin", true, Instant.now())
        );
        memberRepository.saveAndFlush(
                new OrganizationMember(testUser, defaultOrganization, OrganizationRole.OWNER, Instant.now())
        );
        testPrincipal = new HookGuardUserPrincipal(testUser);
    }

    @Test
    void fullEndpointCreationAndSignedEventIngestionFlow() throws Exception {
        MvcResult createResult = mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Orders Listener",
                                  "targetUrl": "https://example.com/webhooks/orders"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.signingSecret").isNotEmpty())
                .andReturn();

        JsonNode endpointJson = objectMapper.readTree(createResult.getResponse().getContentAsString());
        long endpointId = endpointJson.get("id").asLong();
        String secret = endpointJson.get("signingSecret").asText();

        assertThat(secret).startsWith("whsec_");

        // GET /api/endpoints must never expose signingSecret
        mockMvc.perform(get("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(endpointId))
                .andExpect(jsonPath("$[0].signingSecret").doesNotExist());

        String rawPayload = "{ \"orderId\" : \"ord_77\",  \"total\" : 1500 }";
        byte[] rawBytes = rawPayload.getBytes(StandardCharsets.UTF_8);
        String validSignature = signatureService.computeSignatureHeader(rawBytes, secret);
        String uppercaseSignature = "sha256=" + validSignature.substring(7).toUpperCase(Locale.ROOT);

        // 1. Valid signed event -> 202 Accepted
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_int_1")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", validSignature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.duplicate").value(false));

        assertThat(eventRepository.count()).isEqualTo(1);

        // 2. Identical duplicate with valid uppercase hex signature -> 200 OK, no second DB row
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_int_1")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", uppercaseSignature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));

        assertThat(eventRepository.count()).isEqualTo(1);

        // 3. Identical duplicate with invalid signature -> 401 Unauthorized
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_int_1")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", "sha256=" + "f".repeat(64))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isUnauthorized());

        // 4. Modified body with original signature -> 401 Unauthorized
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_int_2")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", validSignature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"ord_77\",\"total\":1500}"))
                .andExpect(status().isUnauthorized());

        // 5. Missing signature -> 401 Unauthorized
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_int_2")
                        .header("X-Event-Type", "order.created")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isUnauthorized());

        // 6. Conflicting duplicate with valid signature -> 409 Conflict
        byte[] conflictingBytes = "{\"orderId\":\"ord_77\",\"total\":9999}".getBytes(StandardCharsets.UTF_8);
        String conflictingSig = signatureService.computeSignatureHeader(conflictingBytes, secret);
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_int_1")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", conflictingSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(conflictingBytes))
                .andExpect(status().isConflict());

        assertThat(eventRepository.count()).isEqualTo(1);
    }

    @Test
    void inactiveAndMissingEndpointsRejectEventRequests() throws Exception {
        MvcResult inactiveResult = mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Paused Service",
                                  "targetUrl": "https://example.com/webhooks/paused",
                                  "active": false
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode inactiveJson = objectMapper.readTree(inactiveResult.getResponse().getContentAsString());
        long inactiveId = inactiveJson.get("id").asLong();
        String inactiveSecret = inactiveJson.get("signingSecret").asText();
        byte[] payload = "{\"ping\":true}".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(payload, inactiveSecret);

        mockMvc.perform(post("/api/webhooks/{endpointId}/events", inactiveId)
                        .header("X-Event-Id", "evt_inactive")
                        .header("X-Event-Type", "ping")
                        .header("X-HookGuard-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/webhooks/99999/events")
                        .header("X-Event-Id", "evt_missing")
                        .header("X-Event-Type", "ping")
                        .header("X-HookGuard-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isNotFound());
    }

    @Test
    void endpointCreationPersists255CharBoundariesAndRejectsOverlongInputs() throws Exception {
        String maxName = "e".repeat(255);
        String urlPrefix = "https://example.com/webhooks/";
        String maxUrl = urlPrefix + "p".repeat(255 - urlPrefix.length());

        MvcResult createdResult = mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "%s",
                                  "targetUrl": "%s"
                                }
                                """.formatted(maxName, maxUrl)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(maxName))
                .andExpect(jsonPath("$.targetUrl").value(maxUrl))
                .andExpect(jsonPath("$.active").value(true))
                .andReturn();

        JsonNode createdJson = objectMapper.readTree(createdResult.getResponse().getContentAsString());
        long createdId = createdJson.get("id").asLong();
        var savedEndpoint = endpointRepository.findById(createdId).orElseThrow();
        assertThat(savedEndpoint.getName()).hasSize(255);
        assertThat(savedEndpoint.getTargetUrl()).hasSize(255);
        assertThat(savedEndpoint.isActive()).isTrue();

        mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "%s",
                                  "targetUrl": "https://example.com/webhooks/valid"
                                }
                                """.formatted("x".repeat(256))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("name: Endpoint name must not exceed 255 characters"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Valid Name",
                                  "targetUrl": "%s"
                                }
                                """.formatted(urlPrefix + "q".repeat(256 - urlPrefix.length()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("targetUrl: Target URL must not exceed 255 characters"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    @Test
    void endpointCreationRejectsUnsafeAndInvalidUrlsViaApiErrorResponse() throws Exception {
        String[] invalidUrls = {
                "ftp://example.com/hook",
                "https://user:pass@example.com/hook",
                "https://example.com:70000/hook",
                "http://127.0.0.1:8080/hook",
                "http://192.168.1.10/hook",
                "http://169.254.169.254/latest/meta-data/"
        };

        for (String targetUrl : invalidUrls) {
            mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "name": "Unsafe Endpoint",
                                      "targetUrl": "%s"
                                    }
                                    """.formatted(targetUrl)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Bad Request"))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.timestamp").isNotEmpty());
        }

        assertThat(endpointRepository.count()).isZero();

        mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Valid HTTP Endpoint",
                                  "targetUrl": "http://example.com:8080/webhooks/orders"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.targetUrl").value("http://example.com:8080/webhooks/orders"));

        assertThat(endpointRepository.count()).isEqualTo(1);
    }

    @Test
    void eventIngestionRejectsHeaderControlCharsAndMalformedUtf8AfterSignatureCheck() throws Exception {
        MvcResult createResult = mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "UTF8 Endpoint",
                                  "targetUrl": "https://example.com/webhooks/utf8"
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode endpointJson = objectMapper.readTree(createResult.getResponse().getContentAsString());
        long endpointId = endpointJson.get("id").asLong();
        String secret = endpointJson.get("signingSecret").asText();

        byte[] validPayload = "{\"msg\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
        String validSig = signatureService.computeSignatureHeader(validPayload, secret);

        // Control chars like \n in X-Event-Id are blocked at the StrictHttpFirewall boundary -> 400 ApiErrorResponse
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_1\nevil")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Invalid HTTP request"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // Tab (\t) is permitted by RFC 9110 OWS / StrictHttpFirewall, then rejected by WebhookEventService -> 400 ApiErrorResponse
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_1")
                        .header("X-Event-Type", "order\tcreated")
                        .header("X-HookGuard-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Header 'X-Event-Type' must not contain control characters"));

        // Overlong header > 100 chars -> 400 ApiErrorResponse
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "e".repeat(101))
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        // Malformed UTF-8 bytes
        byte[] malformedUtf8 = new byte[]{'{', '"', 'a', '"', ':', '"', (byte) 0xFF, '"', '}'};
        String malformedSig = signatureService.computeSignatureHeader(malformedUtf8, secret);

        // Missing/invalid HMAC must fail signature verification first -> 401
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_bad_utf8_1")
                        .header("X-Event-Type", "order.created")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformedUtf8))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_bad_utf8_2")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", "sha256=" + "0".repeat(64))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformedUtf8))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        // Valid HMAC over exact malformed UTF-8 bytes -> 400 ApiErrorResponse without decoder internals
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .header("X-Event-Id", "evt_bad_utf8_3")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", malformedSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformedUtf8))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Webhook payload must be valid UTF-8"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void eventIngestionRejectsOversizedPayloadWithoutPersistingEvent() throws Exception {
        CreatedEndpoint endpoint = createActiveEndpoint("Large Payload Endpoint", "https://example.com/webhooks/large");
        String filler = "a".repeat(WebhookEventService.MAX_PAYLOAD_BYTES);
        byte[] oversizedPayload = ("{\"data\":\"" + filler + "\"}").getBytes(StandardCharsets.UTF_8);
        assertThat(oversizedPayload.length).isGreaterThan(WebhookEventService.MAX_PAYLOAD_BYTES);
        String signature = signatureService.computeSignatureHeader(oversizedPayload, endpoint.signingSecret());

        performWebhookPost(endpoint.id(), "evt_oversized", "order.created", signature, MediaType.APPLICATION_JSON, oversizedPayload)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413))
                .andExpect(jsonPath("$.error").value("Payload Too Large"))
                .andExpect(jsonPath("$.message").value(
                        "Webhook payload exceeds maximum allowed size of " + WebhookEventService.MAX_PAYLOAD_BYTES + " bytes"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void eventIngestionRejectsMalformedJsonWithoutPersistingEvent() throws Exception {
        CreatedEndpoint endpoint = createActiveEndpoint("Malformed JSON Endpoint", "https://example.com/webhooks/json");

        String[] malformedPayloads = {
                "{not valid json",
                "{\"ok\":true}{\"extra\":1}"
        };

        for (int i = 0; i < malformedPayloads.length; i++) {
            byte[] payloadBytes = malformedPayloads[i].getBytes(StandardCharsets.UTF_8);
            String signature = signatureService.computeSignatureHeader(payloadBytes, endpoint.signingSecret());

            performWebhookPost(endpoint.id(), "evt_malformed_" + i, "order.created", signature, MediaType.APPLICATION_JSON, payloadBytes)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Bad Request"))
                    .andExpect(jsonPath("$.message").value("Webhook payload must be valid JSON"))
                    .andExpect(jsonPath("$.timestamp").isNotEmpty());
        }

        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void eventIngestionRejectsNonObjectJsonWithoutPersistingEvent() throws Exception {
        CreatedEndpoint endpoint = createActiveEndpoint("Non-Object JSON Endpoint", "https://example.com/webhooks/non-object");

        String[] nonObjectPayloads = {
                "[1, 2, 3]",
                "\"plain-string\"",
                "42"
        };

        for (int i = 0; i < nonObjectPayloads.length; i++) {
            byte[] payloadBytes = nonObjectPayloads[i].getBytes(StandardCharsets.UTF_8);
            String signature = signatureService.computeSignatureHeader(payloadBytes, endpoint.signingSecret());

            performWebhookPost(endpoint.id(), "evt_non_obj_" + i, "order.created", signature, MediaType.APPLICATION_JSON, payloadBytes)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Bad Request"))
                    .andExpect(jsonPath("$.message").value("Webhook payload must be a valid JSON object"))
                    .andExpect(jsonPath("$.timestamp").isNotEmpty());
        }

        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void eventIngestionRejectsEmptyBodyWithoutPersistingEvent() throws Exception {
        CreatedEndpoint endpoint = createActiveEndpoint("Empty Body Endpoint", "https://example.com/webhooks/empty");
        byte[] emptyBody = new byte[0];
        String signature = signatureService.computeSignatureHeader(emptyBody, endpoint.signingSecret());

        performWebhookPost(endpoint.id(), "evt_empty", "order.created", signature, MediaType.APPLICATION_JSON, emptyBody)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Request body must not be empty"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void eventIngestionRejectsMissingAndBlankRequiredHeaders() throws Exception {
        CreatedEndpoint endpoint = createActiveEndpoint("Headers Endpoint", "https://example.com/webhooks/headers");
        byte[] payloadBytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(payloadBytes, endpoint.signingSecret());

        // Missing X-Event-Id
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpoint.id())
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadBytes))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Missing required header: X-Event-Id"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // Missing X-Event-Type
        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpoint.id())
                        .header("X-Event-Id", "evt_missing_type")
                        .header("X-HookGuard-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadBytes))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Missing required header: X-Event-Type"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // Blank X-Event-Id
        performWebhookPost(endpoint.id(), "   ", "order.created", signature, MediaType.APPLICATION_JSON, payloadBytes)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Header 'X-Event-Id' must not be blank"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // Blank X-Event-Type
        performWebhookPost(endpoint.id(), "evt_blank_type", "   ", signature, MediaType.APPLICATION_JSON, payloadBytes)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Header 'X-Event-Type' must not be blank"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void eventIngestionRejectsUnsupportedContentTypeWithoutPersistingEvent() throws Exception {
        CreatedEndpoint endpoint = createActiveEndpoint("Content-Type Endpoint", "https://example.com/webhooks/media");
        byte[] payloadBytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(payloadBytes, endpoint.signingSecret());

        performWebhookPost(endpoint.id(), "evt_plain_text", "order.created", signature, MediaType.TEXT_PLAIN, payloadBytes)
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415))
                .andExpect(jsonPath("$.error").value("Unsupported Media Type"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void eventIngestionScopesIdempotencyIndependentlyPerEndpoint() throws Exception {
        CreatedEndpoint endpointA = createActiveEndpoint("Endpoint A", "https://example.com/webhooks/a");
        CreatedEndpoint endpointB = createActiveEndpoint("Endpoint B", "https://example.com/webhooks/b");

        String sharedEventId = "evt_shared_across_endpoints";
        byte[] payloadA = "{\"source\":\"endpoint-a\"}".getBytes(StandardCharsets.UTF_8);
        byte[] payloadB = "{\"source\":\"endpoint-b\"}".getBytes(StandardCharsets.UTF_8);

        String signatureA = signatureService.computeSignatureHeader(payloadA, endpointA.signingSecret());
        String signatureB = signatureService.computeSignatureHeader(payloadB, endpointB.signingSecret());

        performWebhookPost(endpointA.id(), sharedEventId, "order.created", signatureA, MediaType.APPLICATION_JSON, payloadA)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.endpointId").value(endpointA.id()))
                .andExpect(jsonPath("$.eventId").value(sharedEventId))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.duplicate").value(false));

        performWebhookPost(endpointB.id(), sharedEventId, "order.created", signatureB, MediaType.APPLICATION_JSON, payloadB)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.endpointId").value(endpointB.id()))
                .andExpect(jsonPath("$.eventId").value(sharedEventId))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.duplicate").value(false));

        assertThat(eventRepository.count()).isEqualTo(2);

        WebhookEvent savedA = eventRepository.findByEndpoint_IdAndEventId(endpointA.id(), sharedEventId).orElseThrow();
        WebhookEvent savedB = eventRepository.findByEndpoint_IdAndEventId(endpointB.id(), sharedEventId).orElseThrow();
        assertThat(savedA.getId()).isNotEqualTo(savedB.getId());
        assertThat(savedA.getEndpoint().getId()).isEqualTo(endpointA.id());
        assertThat(savedB.getEndpoint().getId()).isEqualTo(endpointB.id());
        assertThat(savedA.getPayload()).isEqualTo("{\"source\":\"endpoint-a\"}");
        assertThat(savedB.getPayload()).isEqualTo("{\"source\":\"endpoint-b\"}");
    }

    @Test
    void endpointCreationAssignsEndpointToActiveOrganizationInsteadOfDefaultOrganization() throws Exception {
        Organization customOrganization = organizationRepository.saveAndFlush(
                new Organization("Custom Tenant Org", Instant.now())
        );
        memberRepository.saveAndFlush(
                new OrganizationMember(testUser, customOrganization, OrganizationRole.OWNER, Instant.now())
        );

        MvcResult created = mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .with(csrf())
                        .header("X-Organization-Id", customOrganization.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Tenant Endpoint",
                                  "targetUrl": "https://example.com/webhooks/tenant"
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        long createdId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();
        var saved = endpointRepository.findByIdAndOrganization_Id(createdId, customOrganization.getId()).orElseThrow();
        assertThat(saved.getOrganization().getId()).isEqualTo(customOrganization.getId());
        assertThat(endpointRepository.findByIdAndOrganization_Id(createdId, defaultOrganization.getId())).isEmpty();
    }

    private CreatedEndpoint createActiveEndpoint(String name, String targetUrl) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/endpoints")
                        .with(user(testPrincipal))
                        .header("X-Organization-Id", defaultOrganization.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "%s",
                                  "targetUrl": "%s"
                                }
                                """.formatted(name, targetUrl)))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return new CreatedEndpoint(json.get("id").asLong(), json.get("signingSecret").asText());
    }

    private ResultActions performWebhookPost(
            long endpointId,
            String eventId,
            String eventType,
            String signature,
            MediaType contentType,
            byte[] rawPayload
    ) throws Exception {
        return mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                .header("X-Event-Id", eventId)
                .header("X-Event-Type", eventType)
                .header("X-HookGuard-Signature", signature)
                .contentType(contentType)
                .content(rawPayload));
    }

    private record CreatedEndpoint(long id, String signingSecret) {
    }
}
