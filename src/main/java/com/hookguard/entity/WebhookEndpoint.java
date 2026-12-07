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

@Entity
@Table(
        name = "webhook_endpoints",
        indexes = @Index(
                name = "idx_webhook_endpoints_organization_id",
                columnList = "organization_id"
        )
)
public class WebhookEndpoint {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "target_url", nullable = false, length = 255)
    private String targetUrl;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "signing_secret", nullable = false, length = 100)
    private String signingSecret;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "organization_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_webhook_endpoints_organization")
    )
    private Organization organization;

    protected WebhookEndpoint() {
    }

    public WebhookEndpoint(String name, String targetUrl, boolean active, String signingSecret) {
        this(name, targetUrl, active, signingSecret, null);
    }

    public WebhookEndpoint(
            String name,
            String targetUrl,
            boolean active,
            String signingSecret,
            Organization organization
    ) {
        this.name = name;
        this.targetUrl = targetUrl;
        this.active = active;
        this.signingSecret = signingSecret;
        this.organization = organization;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getTargetUrl() {
        return targetUrl;
    }

    public void setTargetUrl(String targetUrl) {
        this.targetUrl = targetUrl;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public String getSigningSecret() {
        return signingSecret;
    }

    public void setSigningSecret(String signingSecret) {
        this.signingSecret = signingSecret;
    }

    public Organization getOrganization() {
        return organization;
    }

    public void setOrganization(Organization organization) {
        this.organization = organization;
    }
}
