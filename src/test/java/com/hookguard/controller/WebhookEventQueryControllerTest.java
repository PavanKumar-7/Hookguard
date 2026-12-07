package com.hookguard.controller;

import com.hookguard.config.SecurityConfig;
import com.hookguard.dto.DeliveryAttemptResponse;
import com.hookguard.dto.DeliveryAttemptResult;
import com.hookguard.dto.PagedResponse;
import com.hookguard.dto.WebhookEndpointResponse;
import com.hookguard.dto.WebhookEventDetailResponse;
import com.hookguard.dto.WebhookEventSummaryResponse;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.exception.DeliveryNotEligibleException;
import com.hookguard.exception.InvalidQueryParameterException;
import com.hookguard.exception.WebhookEventNotFoundException;
import com.hookguard.security.OrganizationContext;
import com.hookguard.security.OrganizationContextResolver;
import com.hookguard.security.RestAccessDeniedHandler;
import com.hookguard.security.RestAuthenticationEntryPoint;
import com.hookguard.service.DashboardQueryService;
import com.hookguard.service.ManualRetryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(WebhookEventQueryController.class)
@Import({SecurityConfig.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class})
@WithMockUser
class WebhookEventQueryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DashboardQueryService queryService;

    @MockitoBean
    private ManualRetryService manualRetryService;

    @MockitoBean
    private OrganizationContextResolver organizationContextResolver;

    private static final OrganizationContext ORG_CONTEXT = new OrganizationContext(1L, 10L, OrganizationRole.OWNER);

    @BeforeEach
    void setUpOrganizationContext() {
        when(organizationContextResolver.resolve(any()))
                .thenReturn(ORG_CONTEXT);
    }

    @Test
    void listEventsReturnsPagedSummariesWithoutPayloadOrSecret() throws Exception {
        WebhookEventSummaryResponse summary = new WebhookEventSummaryResponse(
                10L,
                "evt_10",
                "order.created",
                WebhookEventStatus.RETRYING,
                1,
                4,
                Instant.parse("2026-12-03T10:00:00Z"),
                Instant.parse("2026-12-03T10:00:10Z"),
                1L,
                "Orders Listener"
        );
        PagedResponse<WebhookEventSummaryResponse> page = new PagedResponse<>(
                List.of(summary),
                0,
                20,
                1,
                1,
                true,
                true
        );

        when(queryService.listEvents(ORG_CONTEXT, WebhookEventStatus.RETRYING, 1L, 0, 20, "desc")).thenReturn(page);

        mockMvc.perform(get("/api/events")
                        .param("status", "RETRYING")
                        .param("endpointId", "1")
                        .param("page", "0")
                        .param("size", "20")
                        .param("sortDir", "desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(10))
                .andExpect(jsonPath("$.content[0].eventId").value("evt_10"))
                .andExpect(jsonPath("$.content[0].status").value("RETRYING"))
                .andExpect(jsonPath("$.content[0].endpointName").value("Orders Listener"))
                .andExpect(jsonPath("$.content[0].payload").doesNotExist())
                .andExpect(jsonPath("$.content[0].signingSecret").doesNotExist())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(true));
    }

    @Test
    void listEventsReturnsBadRequestForInvalidQueryParameters() throws Exception {
        when(queryService.listEvents(ORG_CONTEXT, null, null, -1, 20, "desc"))
                .thenThrow(new InvalidQueryParameterException("Page index must be >= 0"));

        mockMvc.perform(get("/api/events").param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(get("/api/events").param("status", "UNKNOWN_STATUS"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void getEventDetailsReturnsEventWithoutSigningSecretAnd404WhenMissing() throws Exception {
        WebhookEventDetailResponse detail = new WebhookEventDetailResponse(
                10L,
                "evt_10",
                "order.created",
                "{\"id\":10}",
                WebhookEventStatus.PENDING,
                0,
                4,
                false,
                Instant.parse("2026-12-03T10:00:00Z"),
                null,
                new WebhookEndpointResponse(1L, "Orders Listener", "https://example.com/hook", true)
        );
        when(queryService.getEventDetails(ORG_CONTEXT, 10L)).thenReturn(detail);
        when(queryService.getEventDetails(ORG_CONTEXT, 999L)).thenThrow(new WebhookEventNotFoundException(999L));

        mockMvc.perform(get("/api/events/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(10))
                .andExpect(jsonPath("$.payload").value("{\"id\":10}"))
                .andExpect(jsonPath("$.endpoint.name").value("Orders Listener"))
                .andExpect(jsonPath("$.endpoint.signingSecret").doesNotExist());

        mockMvc.perform(get("/api/events/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void getEventAttemptsReturnsAttemptsAnd404WhenEventMissing() throws Exception {
        DeliveryAttemptResponse attempt = new DeliveryAttemptResponse(
                100L,
                1,
                500,
                false,
                "Internal Server Error",
                "Destination returned HTTP 500",
                42L,
                Instant.parse("2026-12-03T10:00:01Z")
        );
        when(queryService.getEventAttempts(ORG_CONTEXT, 10L)).thenReturn(List.of(attempt));
        when(queryService.getEventAttempts(ORG_CONTEXT, 999L)).thenThrow(new WebhookEventNotFoundException(999L));

        mockMvc.perform(get("/api/events/10/attempts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].attemptNumber").value(1))
                .andExpect(jsonPath("$[0].httpStatus").value(500))
                .andExpect(jsonPath("$[0].success").value(false));

        mockMvc.perform(get("/api/events/999/attempts"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void retryEventReturnsAttemptResultAndMapsConflictsAndNotFound() throws Exception {
        DeliveryAttemptResult result = new DeliveryAttemptResult(
                105L,
                10L,
                5,
                200,
                true,
                WebhookEventStatus.DELIVERED,
                null,
                "{\"ok\":true}",
                null,
                21L,
                Instant.parse("2026-12-03T10:05:00Z")
        );
        when(manualRetryService.retryEvent(ORG_CONTEXT, 10L)).thenReturn(result);
        when(manualRetryService.retryEvent(ORG_CONTEXT, 11L))
                .thenThrow(new DeliveryNotEligibleException("Event is already DELIVERED"));
        when(manualRetryService.retryEvent(ORG_CONTEXT, 999L))
                .thenThrow(new WebhookEventNotFoundException(999L));

        mockMvc.perform(post("/api/events/10/retry").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attemptNumber").value(5))
                .andExpect(jsonPath("$.eventStatus").value("DELIVERED"))
                .andExpect(jsonPath("$.success").value(true));

        mockMvc.perform(post("/api/events/11/retry").with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        mockMvc.perform(post("/api/events/999/retry").with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void queryAndRetryRoutesRejectZeroAndNegativeIdsWithBadRequest() throws Exception {
        mockMvc.perform(get("/api/events").param("endpointId", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("endpointId: Endpoint ID must be positive"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        mockMvc.perform(get("/api/events").param("endpointId", "-10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("endpointId: Endpoint ID must be positive"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        String[] zeroAndNegativeRoutes = {"/api/events/0", "/api/events/-1", "/api/events/0/attempts", "/api/events/-5/attempts"};
        for (String route : zeroAndNegativeRoutes) {
            mockMvc.perform(get(route))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Bad Request"))
                    .andExpect(jsonPath("$.message").value("id: Event ID must be positive"))
                    .andExpect(jsonPath("$.timestamp").isNotEmpty());
        }

        mockMvc.perform(post("/api/events/0/retry").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("id: Event ID must be positive"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        mockMvc.perform(post("/api/events/-2/retry").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("id: Event ID must be positive"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(queryService, manualRetryService);
    }
}
