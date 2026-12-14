package com.bankati.user.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.bankati.user.domain.Role;
import com.bankati.user.domain.User;

public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByPhoneNumber(String phoneNumber);

    boolean existsByPhoneNumber(String phoneNumber);

    boolean existsByNationalId(String nationalId);

    boolean existsByRole(Role role);

    /**
     * Incrément atomique : la base sérialise les connexions concurrentes sur la ligne
     * (verrou de ligne), aucun échec n'est perdu. Un schéma lire → +1 → écrire en perdrait,
     * et @Version transformerait les tentatives concurrentes en OptimisticLockException.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.failedLoginAttempts = u.failedLoginAttempts + 1 where u.id = :id")
    int incrementFailedAttempts(@Param("id") UUID id);

    /**
     * Bloque le compte si le seuil est atteint. La condition sur le statut fait qu'une seule
     * transaction (celle qui franchit le seuil) obtient 1 ligne modifiée.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update User u set u.status = com.bankati.user.domain.UserStatus.BLOCKED
            where u.id = :id and u.failedLoginAttempts >= :max
              and u.status = com.bankati.user.domain.UserStatus.ACTIVE""")
    int blockIfTooManyFailedAttempts(@Param("id") UUID id, @Param("max") int max);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.failedLoginAttempts = 0 where u.id = :id and u.failedLoginAttempts > 0")
    int resetFailedAttempts(@Param("id") UUID id);
}
