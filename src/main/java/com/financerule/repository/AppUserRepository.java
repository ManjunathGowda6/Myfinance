package com.financerule.repository;

import com.financerule.entity.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByUsername(String username);
    Optional<AppUser> findByEmailIgnoreCase(String email);
    Optional<AppUser> findByGoogleSub(String googleSub);

    @Query("SELECT u FROM AppUser u WHERE u.username = :id OR LOWER(u.email) = LOWER(:id)")
    Optional<AppUser> findByUsernameOrEmail(@Param("id") String identifier);

    boolean existsByUsername(String username);
    boolean existsByEmailIgnoreCase(String email);
}
