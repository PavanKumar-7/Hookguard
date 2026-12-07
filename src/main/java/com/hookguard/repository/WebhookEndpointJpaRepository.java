package com.hookguard.repository;

import com.hookguard.entity.WebhookEndpoint;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface WebhookEndpointJpaRepository extends JpaRepository<WebhookEndpoint, Long> {

    List<WebhookEndpoint> findAllByOrganization_IdAndActiveTrueOrderByIdAsc(Long organizationId);

    Optional<WebhookEndpoint> findByIdAndOrganization_Id(Long id, Long organizationId);

    boolean existsByIdAndOrganization_Id(Long id, Long organizationId);

    boolean existsByOrganization_Id(Long organizationId);
}
