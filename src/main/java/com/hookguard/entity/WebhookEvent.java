package com.hookguard.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

@Entity
@Table(
        name = "webhook_events",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_webhook_events_endpoint_event_id",
                columnNames = {"endpoint_id", "event_id"}
        ),
        indexes = {
                @Index(
                        name = "idx_webhook_events_status_next_retry_at",
                        columnList = "status, next_retry_at"
                ),
                @Index(
                        name = "idx_webhook_events_received_at",
                        columnList = "received_at"
                ),
                @Index(
                        name = "idx_webhook_events_endpoint_received_at",
                        columnList = "endpoint_id, received_at"
                )
        }
)
public class WebhookEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private String eventId;

    @Column(name = "event_type", nullable = false)
    private String eventType;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private WebhookEventStatus status;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;

    @Column(name = "manual_retry_used", nullable = false)
    private boolean manualRetryUsed;

    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    @Column(name = "processing_started_at")
    private Instant processingStartedAt;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "endpoint_id", nullable = false)
    private WebhookEndpoint endpoint;

    protected WebhookEvent() {
    }

    public WebhookEvent(
            String eventId,
            String eventType,
            String payload,
            int maxAttempts,
            Instant nextRetryAt,
            Instant receivedAt,
            WebhookEndpoint endpoint
    ) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.payload = payload;
        this.status = WebhookEventStatus.PENDING;
        this.attemptCount = 0;
        this.maxAttempts = maxAttempts;
        this.manualRetryUsed = false;
        this.nextRetryAt = nextRetryAt;
        this.receivedAt = receivedAt;
        this.endpoint = endpoint;
    }

    public Long getId() {
        return id;
    }

    public String getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getPayload() {
        return payload;
    }

    public WebhookEventStatus getStatus() {
        return status;
    }

    public void setStatus(WebhookEventStatus status) {
        this.status = status;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public void setAttemptCount(int attemptCount) {
        this.attemptCount = attemptCount;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public boolean isManualRetryUsed() {
        return manualRetryUsed;
    }

    public Instant getNextRetryAt() {
        return nextRetryAt;
    }

    public void setNextRetryAt(Instant nextRetryAt) {
        this.nextRetryAt = nextRetryAt;
    }

    public Instant getProcessingStartedAt() {
        return processingStartedAt;
    }

    public void setProcessingStartedAt(Instant processingStartedAt) {
        this.processingStartedAt = processingStartedAt;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public WebhookEndpoint getEndpoint() {
        return endpoint;
    }
}
