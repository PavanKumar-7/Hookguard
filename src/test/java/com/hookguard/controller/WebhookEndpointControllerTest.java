package com.hookguard.controller;

import com.hookguard.config.SecurityConfig;
import com.hookguard.dto.CreateWebhookEndpointRequest;
import com.hookguard.dto.CreateWebhookEndpointResponse;
import com.hookguard.dto.WebhookEndpointResponse;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.exception.InvalidDestinationUrlException;
import com.hookguard.security.OrganizationContext;
import com.hookguard.security.OrganizationContextResolver;
import com.hookguard.security.RestAccessDeniedHandler;
import com.hookguard.security.RestAuthenticationEntryPoint;
import com.hookguard.service.WebhookEndpointService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(WebhookEndpointController.class)
@Import({SecurityConfig.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class})
@WithMockUser
class WebhookEndpointControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private WebhookEndpointService endpointService;

    @MockitoBean
    private OrganizationContextResolver organizationContextResolver;

    private static final OrganizationContext ORG_CONTEXT = new OrganizationContext(1L, 10L, OrganizationRole.OWNER);

    @BeforeEach
    void setUpOrganizationContext() {
        when(organizationContextResolver.resolve(any()))
                .thenReturn(ORG_CONTEXT);
    }

    @Test
    void listActiveEndpointsReturnsActiveEndpoints() throws Exception {
        List<WebhookEndpointResponse> activeEndpoints = List.of(
                new WebhookEndpointResponse(1L, "Order Service", "https://example.com/webhooks/orders", true),
                new WebhookEndpointResponse(2L, "Billing Service", "https://example.com/webhooks/billing", true)
        );
        when(endpointService.getActiveEndpoints(ORG_CONTEXT)).thenReturn(activeEndpoints);

        mockMvc.perform(get("/api/endpoints"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].name").value("Order Service"))
                .andExpect(jsonPath("$[0].targetUrl").value("https://example.com/webhooks/orders"))
                .andExpect(jsonPath("$[0].active").value(true))
                .andExpect(jsonPath("$[0].signingSecret").doesNotExist())
                .andExpect(jsonPath("$[1].id").value(2))
                .andExpect(jsonPath("$[1].name").value("Billing Service"));
    }

    @Test
    void getEndpointByIdReturnsSafeEndpointAndMapsNotFoundAndInvalidId() throws Exception {
        WebhookEndpointResponse endpoint = new WebhookEndpointResponse(
                1L, "Order Service", "https://example.com/webhooks/orders", true
        );
        when(endpointService.getEndpoint(ORG_CONTEXT, 1L)).thenReturn(endpoint);
        when(endpointService.getEndpoint(ORG_CONTEXT, 999L)).thenThrow(new EndpointNotFoundException(999L));

        mockMvc.perform(get("/api/endpoints/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.signingSecret").doesNotExist());

        mockMvc.perform(get("/api/endpoints/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        mockMvc.perform(get("/api/endpoints/0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void createEndpointReturnsCreatedStatusAndEndpointWithSecret() throws Exception {
        CreateWebhookEndpointRequest request = new CreateWebhookEndpointRequest(
                "Payments Service",
                "https://example.com/webhooks/payments",
                true
        );
        CreateWebhookEndpointResponse created = new CreateWebhookEndpointResponse(
                4L,
                "Payments Service",
                "https://example.com/webhooks/payments",
                true,
                "whsec_testsecret123"
        );
        when(endpointService.createEndpoint(ORG_CONTEXT, request)).thenReturn(created);

        String requestBody = """
                {
                  "name": "Payments Service",
                  "targetUrl": "https://example.com/webhooks/payments",
                  "active": true
                }
                """;

        mockMvc.perform(post("/api/endpoints")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(4))
                .andExpect(jsonPath("$.name").value("Payments Service"))
                .andExpect(jsonPath("$.targetUrl").value("https://example.com/webhooks/payments"))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.signingSecret").value("whsec_testsecret123"));
    }

    @Test
    void createEndpointReturnsBadRequestWhenNameIsBlank() throws Exception {
        String requestBody = """
                {
                  "name": "   ",
                  "targetUrl": "https://example.com/webhooks/payments"
                }
                """;

        mockMvc.perform(post("/api/endpoints")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("name: Endpoint name must not be blank"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(endpointService);
    }

    @Test
    void createEndpointReturnsBadRequestWhenTargetUrlIsBlank() throws Exception {
        String requestBody = """
                {
                  "name": "Payments Service",
                  "targetUrl": ""
                }
                """;

        mockMvc.perform(post("/api/endpoints")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("targetUrl: Target URL must not be blank"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(endpointService);
    }

    @Test
    void createEndpointReturnsBadRequestWhenNameExceedsMaxLength() throws Exception {
        String longName = "a".repeat(256);
        String requestBody = """
                {
                  "name": "%s",
                  "targetUrl": "https://example.com/webhooks/payments"
                }
                """.formatted(longName);

        mockMvc.perform(post("/api/endpoints")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("name: Endpoint name must not exceed 255 characters"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(endpointService);
    }

    @Test
    void createEndpointReturnsBadRequestWhenTargetUrlExceedsMaxLength() throws Exception {
        String prefix = "https://example.com/webhooks/";
        String longUrl = prefix + "a".repeat(256 - prefix.length());
        String requestBody = """
                {
                  "name": "Payments Service",
                  "targetUrl": "%s"
                }
                """.formatted(longUrl);

        mockMvc.perform(post("/api/endpoints")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("targetUrl: Target URL must not exceed 255 characters"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(endpointService);
    }

    @Test
    void createEndpointAcceptsExact255CharacterBoundaryValues() throws Exception {
        String maxName = "n".repeat(255);
        String prefix = "https://example.com/webhooks/";
        String maxUrl = prefix + "u".repeat(255 - prefix.length());

        CreateWebhookEndpointRequest expectedRequest = new CreateWebhookEndpointRequest(maxName, maxUrl, null);
        CreateWebhookEndpointResponse created = new CreateWebhookEndpointResponse(
                15L,
                maxName,
                maxUrl,
                true,
                "whsec_boundary123"
        );
        when(endpointService.createEndpoint(ORG_CONTEXT, expectedRequest)).thenReturn(created);

        String requestBody = """
                {
                  "name": "%s",
                  "targetUrl": "%s"
                }
                """.formatted(maxName, maxUrl);

        mockMvc.perform(post("/api/endpoints")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(15))
                .andExpect(jsonPath("$.name").value(maxName))
                .andExpect(jsonPath("$.targetUrl").value(maxUrl))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.signingSecret").value("whsec_boundary123"));
    }

    @Test
    void createEndpointReturnsBadRequestWhenJsonIsMalformed() throws Exception {
        mockMvc.perform(post("/api/endpoints")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Orders\", \"targetUrl\": "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Malformed or unreadable JSON request body"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(endpointService);
    }

    @Test
    void endpointsRouteReturnsMethodNotAllowedForUnsupportedHttpMethod() throws Exception {
        mockMvc.perform(delete("/api/endpoints")
                        .with(csrf()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405))
                .andExpect(jsonPath("$.error").value("Method Not Allowed"))
                .andExpect(jsonPath("$.message").value(containsString("DELETE")))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(endpointService);
    }

    @Test
    void unknownRouteReturnsNotFoundWithApiErrorResponse() throws Exception {
        mockMvc.perform(get("/api/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value("Resource not found"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(endpointService);
    }

    @Test
    void unexpectedExceptionReturnsInternalServerErrorWithoutInternalDetails() throws Exception {
        when(endpointService.getActiveEndpoints(ORG_CONTEXT))
                .thenThrow(new IllegalStateException("internal jdbc:h2:mem:hookguarddb secret-leak"));

        mockMvc.perform(get("/api/endpoints"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.error").value("Internal Server Error"))
                .andExpect(jsonPath("$.message").value("An unexpected internal error occurred"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(content().string(not(containsString("jdbc"))))
                .andExpect(content().string(not(containsString("secret-leak"))))
                .andExpect(content().string(not(containsString("IllegalStateException"))));
    }

    @Test
    void createEndpointReturnsBadRequestWithApiErrorResponseWhenUrlValidationFails() throws Exception {
        CreateWebhookEndpointRequest request = new CreateWebhookEndpointRequest(
                "Bad Endpoint",
                "http://127.0.0.1:8080/hook",
                true
        );
        when(endpointService.createEndpoint(ORG_CONTEXT, request))
                .thenThrow(new InvalidDestinationUrlException("Destination URL target address is not allowed"));

        mockMvc.perform(post("/api/endpoints")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Bad Endpoint",
                                  "targetUrl": "http://127.0.0.1:8080/hook",
                                  "active": true
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Destination URL target address is not allowed"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }
}
