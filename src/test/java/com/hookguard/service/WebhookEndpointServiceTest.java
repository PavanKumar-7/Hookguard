package com.hookguard.service;

import com.hookguard.config.SecretEncryptionProperties;
import com.hookguard.dto.CreateWebhookEndpointRequest;
import com.hookguard.dto.CreateWebhookEndpointResponse;
import com.hookguard.dto.WebhookEndpointResponse;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.exception.InvalidDestinationUrlException;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.DestinationUrlValidator;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WebhookEndpointServiceTest {

    private static final OrganizationContext OWNER_CONTEXT = new OrganizationContext(1L, 10L, OrganizationRole.OWNER);
    private static final OrganizationContext ADMIN_CONTEXT = new OrganizationContext(2L, 10L, OrganizationRole.ADMIN);
    private static final OrganizationContext MEMBER_CONTEXT = new OrganizationContext(3L, 10L, OrganizationRole.MEMBER);

    @Mock
    private WebhookEndpointJpaRepository endpointRepository;

    @Mock
    private WebhookEventJpaRepository eventRepository;

    @Mock
    private OrganizationJpaRepository organizationRepository;

    @Mock
    private WebhookSignatureService signatureService;

    private SecretEncryptionService secretEncryptionService;
    private WebhookEndpointService endpointService;

    @BeforeEach
    void setUp() {
        SecretEncryptionProperties encryptionProperties = new SecretEncryptionProperties();
        encryptionProperties.setMasterKey("SG9va0d1YXJkVGVzdEFlczI1Nk1hc3RlcktleSEhMDE=");
        encryptionProperties.setKeyVersion("v1");
        secretEncryptionService = new SecretEncryptionService(encryptionProperties);

        endpointService = new WebhookEndpointService(
                endpointRepository,
                eventRepository,
                organizationRepository,
                signatureService,
                secretEncryptionService,
                new DestinationUrlValidator(false),
                new OrganizationAuthorizationService()
        );
    }

    @Test
    void getActiveEndpointsQueriesByOrganizationAndMapsResponses() {
        WebhookEndpoint activeEndpoint = new WebhookEndpoint(
                "Order Service",
                "https://example.com/webhooks/orders",
                true,
                "whsec_secret_1"
        );
        ReflectionTestUtils.setField(activeEndpoint, "id", 1L);

        when(endpointRepository.findAllByOrganization_IdAndActiveTrueOrderByIdAsc(10L))
                .thenReturn(List.of(activeEndpoint));

        List<WebhookEndpointResponse> result = endpointService.getActiveEndpoints(MEMBER_CONTEXT);

        assertThat(result).containsExactly(
                new WebhookEndpointResponse(1L, "Order Service", "https://example.com/webhooks/orders", true)
        );
        verify(endpointRepository).findAllByOrganization_IdAndActiveTrueOrderByIdAsc(10L);
    }

    @Test
    void getEndpointReturnsScopedEndpointAndThrowsNotFoundForForeignOrMissingId() {
        WebhookEndpoint endpoint = new WebhookEndpoint(
                "Order Service",
                "https://example.com/webhooks/orders",
                true,
                "whsec_secret_1"
        );
        ReflectionTestUtils.setField(endpoint, "id", 5L);

        when(endpointRepository.findByIdAndOrganization_Id(5L, 10L)).thenReturn(Optional.of(endpoint));
        when(endpointRepository.findByIdAndOrganization_Id(99L, 10L)).thenReturn(Optional.empty());

        WebhookEndpointResponse response = endpointService.getEndpoint(MEMBER_CONTEXT, 5L);
        assertThat(response.id()).isEqualTo(5L);
        assertThat(response.name()).isEqualTo("Order Service");

        assertThatThrownBy(() -> endpointService.getEndpoint(MEMBER_CONTEXT, 99L))
                .isInstanceOf(EndpointNotFoundException.class);
    }

    @Test
    void createEndpointSavesTrimmedEntityWithActiveOrganizationAndGeneratedSecret() {
        when(signatureService.generateSecret()).thenReturn("whsec_generated_123");
        Organization org = new Organization("Acme Org", Instant.now());
        ReflectionTestUtils.setField(org, "id", 10L);
        when(organizationRepository.findById(10L)).thenReturn(Optional.of(org));

        WebhookEndpoint savedEntity = new WebhookEndpoint(
                "Payments Service",
                "https://example.com/webhooks/payments",
                true,
                "whsec_generated_123",
                org
        );
        ReflectionTestUtils.setField(savedEntity, "id", 100L);

        when(endpointRepository.save(any(WebhookEndpoint.class))).thenReturn(savedEntity);

        CreateWebhookEndpointResponse response = endpointService.createEndpoint(
                ADMIN_CONTEXT,
                new CreateWebhookEndpointRequest("  Payments Service  ", " https://example.com/webhooks/payments ", null)
        );

        ArgumentCaptor<WebhookEndpoint> captor = ArgumentCaptor.forClass(WebhookEndpoint.class);
        verify(endpointRepository).save(captor.capture());

        WebhookEndpoint passedToSave = captor.getValue();
        assertThat(passedToSave.getId()).isNull();
        assertThat(passedToSave.getName()).isEqualTo("Payments Service");
        assertThat(passedToSave.getTargetUrl()).isEqualTo("https://example.com/webhooks/payments");
        assertThat(passedToSave.isActive()).isTrue();
        assertThat(passedToSave.getSigningSecret()).startsWith("enc:v1:");
        assertThat(secretEncryptionService.decrypt(passedToSave.getSigningSecret(), 10L))
                .isEqualTo("whsec_generated_123");
        assertThat(passedToSave.getOrganization()).isSameAs(org);

        assertThat(response).isEqualTo(
                new CreateWebhookEndpointResponse(
                        100L,
                        "Payments Service",
                        "https://example.com/webhooks/payments",
                        true,
                        "whsec_generated_123"
                )
        );
    }

    @Test
    void createEndpointPreservesExplicitFalseActiveFlag() {
        when(signatureService.generateSecret()).thenReturn("whsec_generated_456");
        Organization org = new Organization("Acme Org", Instant.now());
        ReflectionTestUtils.setField(org, "id", 10L);
        when(organizationRepository.findById(10L)).thenReturn(Optional.of(org));

        WebhookEndpoint savedEntity = new WebhookEndpoint(
                "Audit Service",
                "https://example.com/webhooks/audit",
                false,
                "whsec_generated_456",
                org
        );
        ReflectionTestUtils.setField(savedEntity, "id", 11L);

        when(endpointRepository.save(any(WebhookEndpoint.class))).thenReturn(savedEntity);

        CreateWebhookEndpointResponse response = endpointService.createEndpoint(
                OWNER_CONTEXT,
                new CreateWebhookEndpointRequest("Audit Service", "https://example.com/webhooks/audit", false)
        );

        ArgumentCaptor<WebhookEndpoint> captor = ArgumentCaptor.forClass(WebhookEndpoint.class);
        verify(endpointRepository).save(captor.capture());
        assertThat(captor.getValue().isActive()).isFalse();

        assertThat(response.id()).isEqualTo(11L);
        assertThat(response.active()).isFalse();
        assertThat(response.signingSecret()).isEqualTo("whsec_generated_456");
    }

    @Test
    void createEndpointRejectsMemberBeforeValidatingOrSaving() {
        assertThatThrownBy(() -> endpointService.createEndpoint(
                MEMBER_CONTEXT,
                new CreateWebhookEndpointRequest("Blocked", "https://example.com/webhooks/blocked", true)
        )).isInstanceOf(AccessDeniedException.class);

        verifyNoInteractions(endpointRepository, organizationRepository, signatureService);
    }

    @Test
    void createEndpointRejectsUnsafeOrInvalidDestinationUrlsBeforeSaving() {
        assertThatThrownBy(() -> endpointService.createEndpoint(
                OWNER_CONTEXT,
                new CreateWebhookEndpointRequest("Loopback", "http://127.0.0.1:8080/hook", true)
        )).isInstanceOf(InvalidDestinationUrlException.class);

        assertThatThrownBy(() -> endpointService.createEndpoint(
                OWNER_CONTEXT,
                new CreateWebhookEndpointRequest("LinkLocal", "http://169.254.169.254/latest/meta-data/", true)
        )).isInstanceOf(InvalidDestinationUrlException.class);

        assertThatThrownBy(() -> endpointService.createEndpoint(
                OWNER_CONTEXT,
                new CreateWebhookEndpointRequest("BadScheme", "ftp://example.com/hook", true)
        )).isInstanceOf(InvalidDestinationUrlException.class);

        verifyNoInteractions(endpointRepository, organizationRepository, signatureService);
    }

    @Test
    void createEndpointAllowsPrivateTargetWhenOverrideEnabled() {
        WebhookEndpointService localEndpointService = new WebhookEndpointService(
                endpointRepository,
                eventRepository,
                organizationRepository,
                signatureService,
                secretEncryptionService,
                new DestinationUrlValidator(true),
                new OrganizationAuthorizationService()
        );
        when(signatureService.generateSecret()).thenReturn("whsec_local_123");
        Organization org = new Organization("Acme Org", Instant.now());
        ReflectionTestUtils.setField(org, "id", 10L);
        when(organizationRepository.findById(10L)).thenReturn(Optional.of(org));

        WebhookEndpoint savedEntity = new WebhookEndpoint(
                "Local Listener",
                "http://127.0.0.1:8080/hook",
                true,
                "whsec_local_123",
                org
        );
        ReflectionTestUtils.setField(savedEntity, "id", 20L);
        when(endpointRepository.save(any(WebhookEndpoint.class))).thenReturn(savedEntity);

        CreateWebhookEndpointResponse response = localEndpointService.createEndpoint(
                OWNER_CONTEXT,
                new CreateWebhookEndpointRequest("Local Listener", "http://127.0.0.1:8080/hook", true)
        );

        assertThat(response.id()).isEqualTo(20L);
        assertThat(response.targetUrl()).isEqualTo("http://127.0.0.1:8080/hook");
    }
}
