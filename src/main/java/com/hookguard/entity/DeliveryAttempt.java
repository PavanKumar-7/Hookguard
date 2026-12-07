package com.hookguard.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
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
        name = "delivery_attempts",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_delivery_attempts_event_attempt_number",
                columnNames = {"webhook_event_id", "attempt_number"}
        ),
        indexes = @Index(
                name = "idx_delivery_attempts_event_attempted_at",
                columnList = "webhook_event_id, attempted_at"
        )
)
public class DeliveryAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "webhook_event_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_delivery_attempts_webhook_event")
    )
    private WebhookEvent event;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(nullable = false)
    private boolean success;

    @Column(name = "response_body_summary", length = 1000)
    private String responseBodySummary;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "duration_ms", nullable = false)
    private long durationMs;

    @Column(name = "attempted_at", nullable = false, updatable = false)
    private Instant attemptedAt;

    protected DeliveryAttempt() {
    }

    public DeliveryAttempt(
            WebhookEvent event,
            int attemptNumber,
            Integer httpStatus,
            boolean success,
            String responseBodySummary,
            String errorMessage,
            long durationMs,
            Instant attemptedAt
    ) {
        this.event = event;
        this.attemptNumber = attemptNumber;
        this.httpStatus = httpStatus;
        this.success = success;
        this.responseBodySummary = responseBodySummary;
        this.errorMessage = errorMessage;
        this.durationMs = durationMs;
        this.attemptedAt = attemptedAt;
    }

    public Long getId() {
        return id;
    }

    public WebhookEvent getEvent() {
        return event;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public boolean isSuccess() {
        return success;
    }

    public String getResponseBodySummary() {
        return responseBodySummary;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public Instant getAttemptedAt() {
        return attemptedAt;
    }
}
