package com.hookguard.service;

import com.hookguard.dto.DeliveryAttemptResult;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ManualRetryServiceTest {

    @Mock
    private DeliveryService deliveryService;

    private ManualRetryService manualRetryService;

    @BeforeEach
    void setUp() {
        manualRetryService = new ManualRetryService(deliveryService, new OrganizationAuthorizationService());
    }

    @Test
    void retryEventAuthorizesAdminOrOwnerAndDelegatesWithOrganizationId() {
        OrganizationContext adminContext = new OrganizationContext(1L, 10L, OrganizationRole.ADMIN);
        DeliveryAttemptResult expected = new DeliveryAttemptResult(
                10L,
                42L,
                5,
                200,
                true,
                WebhookEventStatus.DELIVERED,
                null,
                "ok",
                null,
                15L,
                Instant.parse("2026-12-03T10:00:00Z")
        );
        when(deliveryService.deliverManualRetry(42L, 10L)).thenReturn(expected);

        DeliveryAttemptResult actual = manualRetryService.retryEvent(adminContext, 42L);

        assertThat(actual).isEqualTo(expected);
        verify(deliveryService).deliverManualRetry(42L, 10L);
    }

    @Test
    void retryEventRejectsMemberWithoutCallingDeliveryService() {
        OrganizationContext memberContext = new OrganizationContext(3L, 10L, OrganizationRole.MEMBER);

        assertThatThrownBy(() -> manualRetryService.retryEvent(memberContext, 42L))
                .isInstanceOf(AccessDeniedException.class);

        verifyNoInteractions(deliveryService);
    }
}
