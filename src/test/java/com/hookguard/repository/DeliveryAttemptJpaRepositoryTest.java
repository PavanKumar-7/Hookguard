package com.hookguard.repository;

import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.Organization;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import jakarta.persistence.Persistence;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
class DeliveryAttemptJpaRepositoryTest {

    @Autowired
    private OrganizationJpaRepository organizationRepository;

    @Autowired
    private WebhookEndpointJpaRepository endpointRepository;

    @Autowired
    private WebhookEventJpaRepository eventRepository;

    @Autowired
    private DeliveryAttemptJpaRepository attemptRepository;

    @Test
    void savesAndFindsAttemptsInChronologicalOrderAndLoadsEventWithEndpoint() {
        WebhookEndpoint endpoint = saveEndpoint("Orders", "https://example.com/orders", true, "whsec_test123");
        WebhookEvent event = eventRepository.save(
                new WebhookEvent(
                        "evt_1",
                        "order.created",
                        "{\"id\":1}",
                        5,
                        null,
                        Instant.parse("2026-12-03T00:00:00Z"),
                        endpoint
                )
        );

        Instant t1 = Instant.parse("2026-12-03T00:01:00Z");
        Instant t2 = Instant.parse("2026-12-03T00:02:00Z");

        attemptRepository.saveAndFlush(new DeliveryAttempt(
                event,
                2,
                200,
                true,
                "{\"ok\":true}",
                null,
                45L,
                t2
        ));
        attemptRepository.saveAndFlush(new DeliveryAttempt(
                event,
                1,
                500,
                false,
                "Internal Server Error",
                "Destination returned HTTP 500",
                120L,
                t1
        ));

        List<DeliveryAttempt> ordered = attemptRepository
                .findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId());

        assertThat(ordered).hasSize(2);
        assertThat(ordered.get(0).getAttemptNumber()).isEqualTo(1);
        assertThat(ordered.get(0).getHttpStatus()).isEqualTo(500);
        assertThat(ordered.get(0).isSuccess()).isFalse();
        assertThat(ordered.get(1).getAttemptNumber()).isEqualTo(2);
        assertThat(ordered.get(1).getHttpStatus()).isEqualTo(200);
        assertThat(ordered.get(1).isSuccess()).isTrue();

        WebhookEvent loaded = eventRepository.findWithEndpointById(event.getId()).orElseThrow();
        assertThat(Persistence.getPersistenceUtil().isLoaded(loaded, "endpoint")).isTrue();
        assertThat(loaded.getEndpoint().getTargetUrl()).isEqualTo("https://example.com/orders");
    }

    @Test
    void enforcesUniqueAttemptNumberPerEvent() {
        WebhookEndpoint endpoint = saveEndpoint("Orders", "https://example.com/orders", true, "whsec_test123");
        WebhookEvent event = eventRepository.save(
                new WebhookEvent(
                        "evt_2",
                        "order.created",
                        "{\"id\":2}",
                        5,
                        null,
                        Instant.parse("2026-12-03T00:00:00Z"),
                        endpoint
                )
        );

        attemptRepository.saveAndFlush(new DeliveryAttempt(
                event,
                1,
                null,
                false,
                null,
                "Connection refused",
                15L,
                Instant.parse("2026-12-03T00:01:00Z")
        ));

        assertThatThrownBy(() -> attemptRepository.saveAndFlush(new DeliveryAttempt(
                event,
                1,
                200,
                true,
                "OK",
                null,
                10L,
                Instant.parse("2026-12-03T00:02:00Z")
        ))).isInstanceOf(DataIntegrityViolationException.class);
    }

    private WebhookEndpoint saveEndpoint(String name, String url, boolean active, String secret) {
        Organization org = organizationRepository.save(new Organization("Test Org", Instant.now()));
        return endpointRepository.save(new WebhookEndpoint(name, url, active, secret, org));
    }
}
