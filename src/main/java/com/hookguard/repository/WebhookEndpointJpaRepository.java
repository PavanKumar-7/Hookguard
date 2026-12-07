package com.hookguard.repository;

import com.hookguard.entity.WebhookEndpoint;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WebhookEndpointJpaRepository extends JpaRepository<WebhookEndpoint, Long> {

    @EntityGraph(attributePaths = "organization")
    Optional<WebhookEndpoint> findWithOrganizationById(Long id);

    List<WebhookEndpoint> findAllByOrganization_IdAndActiveTrueOrderByIdAsc(Long organizationId);

    List<WebhookEndpoint> findAllByOrganization_IdOrderByIdAsc(Long organizationId);

    Optional<WebhookEndpoint> findByIdAndOrganization_Id(Long id, Long organizationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT ep FROM WebhookEndpoint ep WHERE ep.id = :id AND ep.organization.id = :organizationId")
    Optional<WebhookEndpoint> findByIdAndOrganizationIdForUpdate(
            @Param("id") Long id,
            @Param("organizationId") Long organizationId
    );

    @Query("SELECT ep.id FROM WebhookEndpoint ep WHERE ep.signingSecret NOT LIKE 'enc:%' ORDER BY ep.id ASC")
    List<Long> findUnencryptedEndpointIds();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT ep FROM WebhookEndpoint ep JOIN FETCH ep.organization WHERE ep.id = :id")
    Optional<WebhookEndpoint> findWithOrganizationByIdForUpdate(@Param("id") Long id);

    boolean existsByIdAndOrganization_Id(Long id, Long organizationId);

    boolean existsByOrganization_Id(Long organizationId);
}
