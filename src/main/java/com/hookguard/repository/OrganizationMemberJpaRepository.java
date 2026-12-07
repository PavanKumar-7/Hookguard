package com.hookguard.repository;

import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OrganizationMemberJpaRepository extends JpaRepository<OrganizationMember, Long> {

    @EntityGraph(attributePaths = {"organization", "user"})
    Optional<OrganizationMember> findByOrganization_IdAndUser_Id(Long organizationId, Long userId);

    @EntityGraph(attributePaths = {"organization", "user"})
    Optional<OrganizationMember> findByIdAndOrganization_Id(Long id, Long organizationId);

    @EntityGraph(attributePaths = "organization")
    List<OrganizationMember> findAllByUser_IdOrderByOrganization_IdAsc(Long userId);

    @EntityGraph(attributePaths = "user")
    List<OrganizationMember> findAllByOrganization_IdOrderByIdAsc(Long organizationId);

    long countByOrganization_IdAndRole(Long organizationId, OrganizationRole role);

    boolean existsByOrganization_IdAndUser_Email(Long organizationId, String email);

    void deleteAllByOrganization_Id(Long organizationId);
}
