package com.hookguard.repository;

import com.hookguard.entity.OrganizationInvitation;
import com.hookguard.entity.OrganizationInvitationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface OrganizationInvitationJpaRepository extends JpaRepository<OrganizationInvitation, Long> {

    @EntityGraph(attributePaths = {"organization", "invitedByUser"})
    List<OrganizationInvitation> findAllByOrganization_IdOrderByCreatedAtDescIdDesc(Long organizationId);

    @EntityGraph(attributePaths = {"organization", "invitedByUser"})
    List<OrganizationInvitation> findAllByInvitedEmailAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
            String invitedEmail,
            OrganizationInvitationStatus status,
            Instant now
    );

    Optional<OrganizationInvitation> findByIdAndOrganization_Id(Long id, Long organizationId);

    Optional<OrganizationInvitation> findByIdAndInvitedEmail(Long id, String invitedEmail);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM OrganizationInvitation i WHERE i.tokenHash = :tokenHash")
    Optional<OrganizationInvitation> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    boolean existsByOrganization_IdAndInvitedEmailAndStatusAndExpiresAtAfter(
            Long organizationId,
            String invitedEmail,
            OrganizationInvitationStatus status,
            Instant now
    );

    void deleteAllByOrganization_Id(Long organizationId);
}
