package com.hookguard.service;

import com.hookguard.dto.DashboardStatsResponse;
import com.hookguard.dto.DeliveryAttemptResponse;
import com.hookguard.dto.PagedResponse;
import com.hookguard.dto.WebhookEventDetailResponse;
import com.hookguard.dto.WebhookEventSummaryResponse;
import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.exception.InvalidQueryParameterException;
import com.hookguard.exception.WebhookEventNotFoundException;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DashboardQueryServiceTest {

    private static final OrganizationContext MEMBER_CONTEXT = new OrganizationContext(1L, 10L, OrganizationRole.MEMBER);

    @Mock
    private WebhookEndpointJpaRepository endpointRepository;

    @Mock
    private WebhookEventJpaRepository eventRepository;

    @Mock
    private DeliveryAttemptJpaRepository attemptRepository;

    private DashboardQueryService queryService;

    @BeforeEach
    void setUp() {
        queryService = new DashboardQueryService(
                endpointRepository,
                eventRepository,
                attemptRepository,
                new OrganizationAuthorizationService()
        );
    }

    @Test
    void listEventsValidatesQueryParamsAndDelegatesToOrganizationScopedProjectionQuery() {
        WebhookEventSummaryResponse summary = new WebhookEventSummaryResponse(
                1L,
                "evt_1",
                "order.created",
                WebhookEventStatus.PENDING,
                0,
                4,
                Instant.parse("2026-12-03T10:00:00Z"),
                null,
                5L,
                "Orders"
        );
        PageRequest expectedPageable = PageRequest.of(
                0,
                20,
                Sort.by(Sort.Direction.DESC, "receivedAt").and(Sort.by(Sort.Direction.DESC, "id"))
        );

        when(endpointRepository.existsByIdAndOrganization_Id(5L, 10L)).thenReturn(true);
        when(eventRepository.findEventSummariesByOrganization(10L, WebhookEventStatus.PENDING, 5L, expectedPageable))
                .thenReturn(new PageImpl<>(List.of(summary), expectedPageable, 1));

        PagedResponse<WebhookEventSummaryResponse> result =
                queryService.listEvents(MEMBER_CONTEXT, WebhookEventStatus.PENDING, 5L, 0, 20, "desc");

        assertThat(result.content()).containsExactly(summary);
        assertThat(result.totalElements()).isEqualTo(1);
        assertThat(result.first()).isTrue();
        assertThat(result.last()).isTrue();

        when(endpointRepository.existsByIdAndOrganization_Id(999L, 10L)).thenReturn(false);
        assertThatThrownBy(() -> queryService.listEvents(MEMBER_CONTEXT, null, 999L, 0, 20, "desc"))
                .isInstanceOf(EndpointNotFoundException.class);

        assertThatThrownBy(() -> queryService.listEvents(MEMBER_CONTEXT, null, null, -1, 20, "desc"))
                .isInstanceOf(InvalidQueryParameterException.class);
        assertThatThrownBy(() -> queryService.listEvents(MEMBER_CONTEXT, null, null, 0, 0, "desc"))
                .isInstanceOf(InvalidQueryParameterException.class);
        assertThatThrownBy(() -> queryService.listEvents(MEMBER_CONTEXT, null, null, 0, 101, "desc"))
                .isInstanceOf(InvalidQueryParameterException.class);
        assertThatThrownBy(() -> queryService.listEvents(MEMBER_CONTEXT, null, null, 0, 20, "sideways"))
                .isInstanceOf(InvalidQueryParameterException.class);
    }

    @Test
    void getEventDetailsReturnsScopedEventWithoutSigningSecretAndThrowsWhenMissingOrForeign() {
        WebhookEndpoint endpoint = new WebhookEndpoint("Orders", "https://example.com/hook", true, "whsec_secret");
        ReflectionTestUtils.setField(endpoint, "id", 2L);

        WebhookEvent event = new WebhookEvent(
                "evt_9",
                "order.created",
                "{\"id\":9}",
                4,
                null,
                Instant.parse("2026-12-03T10:00:00Z"),
                endpoint
        );
        ReflectionTestUtils.setField(event, "id", 9L);

        when(eventRepository.findWithEndpointByIdAndOrganizationId(9L, 10L)).thenReturn(Optional.of(event));
        when(eventRepository.findWithEndpointByIdAndOrganizationId(99L, 10L)).thenReturn(Optional.empty());

        WebhookEventDetailResponse detail = queryService.getEventDetails(MEMBER_CONTEXT, 9L);

        assertThat(detail.id()).isEqualTo(9L);
        assertThat(detail.payload()).isEqualTo("{\"id\":9}");
        assertThat(detail.endpoint().id()).isEqualTo(2L);
        assertThat(detail.endpoint().name()).isEqualTo("Orders");

        assertThatThrownBy(() -> queryService.getEventDetails(MEMBER_CONTEXT, 99L))
                .isInstanceOf(WebhookEventNotFoundException.class);
    }

    @Test
    void getEventAttemptsThrowsWhenMissingOrForeignAndMapsScopedChronologicalAttempts() {
        WebhookEndpoint endpoint = new WebhookEndpoint("Orders", "https://example.com/hook", true, "whsec_secret");
        WebhookEvent event = new WebhookEvent("evt_1", "order.created", "{}", 4, null, Instant.now(), endpoint);
        DeliveryAttempt attempt = new DeliveryAttempt(
                event,
                1,
                500,
                false,
                "Err",
                "Destination returned HTTP 500",
                35L,
                Instant.parse("2026-12-03T10:00:05Z")
        );
        ReflectionTestUtils.setField(attempt, "id", 50L);

        when(eventRepository.existsByIdAndEndpoint_Organization_Id(1L, 10L)).thenReturn(true);
        when(attemptRepository.findByEvent_IdAndEvent_Endpoint_Organization_IdOrderByAttemptedAtAscAttemptNumberAsc(1L, 10L))
                .thenReturn(List.of(attempt));
        when(eventRepository.existsByIdAndEndpoint_Organization_Id(99L, 10L)).thenReturn(false);

        List<DeliveryAttemptResponse> attempts = queryService.getEventAttempts(MEMBER_CONTEXT, 1L);
        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0).attemptNumber()).isEqualTo(1);
        assertThat(attempts.get(0).httpStatus()).isEqualTo(500);

        assertThatThrownBy(() -> queryService.getEventAttempts(MEMBER_CONTEXT, 99L))
                .isInstanceOf(WebhookEventNotFoundException.class);
    }

    @Test
    void getDashboardStatsAggregatesOrganizationScopedStatusAndAttemptCounts() {
        when(eventRepository.countEventsByStatusAndOrganizationId(10L)).thenReturn(List.of(
                new Object[]{WebhookEventStatus.PENDING, 2L},
                new Object[]{WebhookEventStatus.RETRYING, 3L},
                new Object[]{WebhookEventStatus.DELIVERED, 10L},
                new Object[]{WebhookEventStatus.DEAD_LETTER, 1L}
        ));
        when(attemptRepository.countAttemptsBySuccessAndOrganizationId(10L)).thenReturn(List.of(
                new Object[]{Boolean.TRUE, 10L},
                new Object[]{Boolean.FALSE, 8L}
        ));

        DashboardStatsResponse stats = queryService.getDashboardStats(MEMBER_CONTEXT);

        assertThat(stats.totalEvents()).isEqualTo(16L);
        assertThat(stats.pendingEvents()).isEqualTo(2L);
        assertThat(stats.processingEvents()).isZero();
        assertThat(stats.retryingEvents()).isEqualTo(3L);
        assertThat(stats.deliveredEvents()).isEqualTo(10L);
        assertThat(stats.deadLetterEvents()).isEqualTo(1L);
        assertThat(stats.totalAttempts()).isEqualTo(18L);
        assertThat(stats.successfulAttempts()).isEqualTo(10L);
        assertThat(stats.failedAttempts()).isEqualTo(8L);
    }
}
