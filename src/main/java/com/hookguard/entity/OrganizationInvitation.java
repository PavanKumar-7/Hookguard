package com.hookguard.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
        name = "organization_invitations",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_organization_invitations_token_hash",
                columnNames = "token_hash"
        ),
        indexes = {
                @Index(name = "idx_organization_invitations_org_status", columnList = "organization_id, status"),
                @Index(name = "idx_organization_invitations_email_status", columnList = "invited_email, status")
        }
)
public class OrganizationInvitation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "organization_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_organization_invitations_organization")
    )
    private Organization organization;

    @Column(name = "invited_email", nullable = false, length = 255)
    private String invitedEmail;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrganizationRole role;

    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrganizationInvitationStatus status;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "invited_by_user_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_organization_invitations_invited_by")
    )
    private AppUser invitedByUser;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "accepted_by_user_id",
            foreignKey = @ForeignKey(name = "fk_organization_invitations_accepted_by")
    )
    private AppUser acceptedByUser;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    protected OrganizationInvitation() {
    }

    public OrganizationInvitation(
            Organization organization,
            String invitedEmail,
            OrganizationRole role,
            String tokenHash,
            AppUser invitedByUser,
            Instant expiresAt,
            Instant createdAt
    ) {
        this.organization = organization;
        this.invitedEmail = invitedEmail;
        this.role = role;
        this.tokenHash = tokenHash;
        this.status = OrganizationInvitationStatus.PENDING;
        this.invitedByUser = invitedByUser;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public Organization getOrganization() {
        return organization;
    }

    public String getInvitedEmail() {
        return invitedEmail;
    }

    public OrganizationRole getRole() {
        return role;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public OrganizationInvitationStatus getStatus() {
        return status;
    }

    public void setStatus(OrganizationInvitationStatus status) {
        this.status = status;
    }

    public AppUser getInvitedByUser() {
        return invitedByUser;
    }

    public AppUser getAcceptedByUser() {
        return acceptedByUser;
    }

    public void setAcceptedByUser(AppUser acceptedByUser) {
        this.acceptedByUser = acceptedByUser;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getAcceptedAt() {
        return acceptedAt;
    }

    public void setAcceptedAt(Instant acceptedAt) {
        this.acceptedAt = acceptedAt;
    }
}
