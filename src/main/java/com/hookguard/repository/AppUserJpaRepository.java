package com.hookguard.repository;

import com.hookguard.entity.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AppUserJpaRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByEmail(String email);
}
