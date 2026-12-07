package com.hookguard.repository;

import com.hookguard.entity.DeliveryAttempt;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface DeliveryAttemptJpaRepository extends JpaRepository<DeliveryAttempt, Long> {

    List<DeliveryAttempt> findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(Long eventId);

    List<DeliveryAttempt> findByEvent_IdAndEvent_Endpoint_Organization_IdOrderByAttemptedAtAscAttemptNumberAsc(
            Long eventId,
            Long organizationId
    );

    @Query("""
            SELECT a.success, COUNT(a)
              FROM DeliveryAttempt a
             WHERE a.event.endpoint.organization.id = :organizationId
             GROUP BY a.success
            """)
    List<Object[]> countAttemptsBySuccessAndOrganizationId(@Param("organizationId") Long organizationId);
}
