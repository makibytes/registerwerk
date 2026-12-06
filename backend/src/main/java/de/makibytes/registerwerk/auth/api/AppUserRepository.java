package de.makibytes.registerwerk.auth.api;

import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AppUserRepository extends JpaRepository<AppUser, UUID>, JpaSpecificationExecutor<AppUser> {

    @Query("select u from AppUser u where lower(u.email) = lower(:email)")
    Optional<AppUser> findByEmailIgnoreCase(@Param("email") String email);

    /**
     * Records the login time without writing the rest of the row: the login holds no transaction, so a
     * detached entity written back after the BCrypt work would overwrite a role change, a disable or a
     * session revocation made in the meantime.
     */
    @Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("update AppUser u set u.lastLoginAt = :at where u.id = :id")
    int touchLastLogin(@Param("id") UUID id, @Param("at") Instant at);

    /**
     * Replaces a password hash in another scheme with a fresh one for the same password. Only while the stored hash is
     * still {@code expected}, so a concurrent password change wins; returns the rows changed.
     */
    @Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("update AppUser u set u.passwordHash = :fresh where u.id = :id and u.passwordHash = :expected")
    int replacePasswordHash(@Param("id") UUID id, @Param("expected") String expected, @Param("fresh") String fresh);

    /** Primary lookup for an Entra principal: the token's {@code oid} is stable, its email is not. */
    Optional<AppUser> findByEntraObjectId(UUID entraObjectId);

    /** Primary lookup for a non-Entra OIDC principal: the token's {@code sub} is stable. */
    Optional<AppUser> findByExternalSubject(String externalSubject);

    List<AppUser> findByLegalEntityIdOrderByFullNameAscEmailAsc(UUID legalEntityId);

    /** Every account with any real access, for an access-review campaign snapshot — a disabled
     *  account has nothing to recertify. */
    List<AppUser> findByEnabledTrueOrderByEmailAsc();

    Optional<AppUser> findByIdAndLegalEntityId(UUID id, UUID legalEntityId);

    @Query("""
        select count(u) from AppUser u
        where u.legalEntityId = :legalEntityId
          and u.enabled = true
          and :role member of u.roles
          and (:excludeUserId is null or u.id <> :excludeUserId)
        """)
    long countEnabledUsersByLegalEntityIdAndRole(
            @Param("legalEntityId") UUID legalEntityId,
            @Param("role") AppUserRole role,
            @Param("excludeUserId") UUID excludeUserId);

    @Query("""
        select count(u) from AppUser u
        where u.enabled = true
          and :role member of u.roles
          and (:excludeUserId is null or u.id <> :excludeUserId)
        """)
    long countEnabledUsersWithRole(
            @Param("role") AppUserRole role,
            @Param("excludeUserId") UUID excludeUserId);

    /** Enabled holders of {@code role} other than {@code excludeUserId} that have set their own password (7A-12). */
    @Query("""
        select count(u) from AppUser u
        where u.enabled = true
          and u.mustChangePassword = false
          and :role member of u.roles
          and u.id <> :excludeUserId
        """)
    long countEnabledWithOwnPasswordExcluding(
            @Param("role") AppUserRole role,
            @Param("excludeUserId") UUID excludeUserId);

    /**
     * Counts enabled, TOTP-enrolled users with {@code role} — i.e. how many people could
     * actually act as the SECOND approver on a {@code requireSecondApprover} 4-eyes action
     * (which mints its step-up token only for TOTP-enrolled REGISTRY_ADMINs). Used by
     * {@code ProductionReadinessCheck} to detect the single-admin 4-eyes deadlock: with
     * fewer than 2, every dual-control endpoint (wallet export/delete, force-burn,
     * forced-transfer, org suspension, dApp approval, Sperrvermerk) is permanently
     * unreachable.
     */
    @Query("""
        select count(u) from AppUser u
        where u.enabled = true
          and u.totpEnabled = true
          and :role member of u.roles
        """)
    long countEnabledTotpEnrolledUsersWithRole(@Param("role") AppUserRole role);

    /**
     * Enabled accounts created or role-changed after {@code since} — the access-review close check
     * uses it to find accounts a campaign started at {@code since} could not have covered.
     */
    @Query("""
        select u from AppUser u
        where u.enabled = true
          and (u.createdAt > :since or u.rolesChangedAt > :since)
        order by u.email
        """)
    List<AppUser> findEnabledCreatedOrRoleChangedSince(@Param("since") java.time.Instant since);

    /** True when at least one account holds {@code role}, enabled or not (bootstrap decision of the default admin seeder). */
    @Query("select count(u) from AppUser u where :role member of u.roles")
    long countWithRole(@Param("role") AppUserRole role);

    @Query("select u from AppUser u where u.enabled = true and :role member of u.roles order by u.email")
    List<AppUser> findEnabledWithRole(@Param("role") AppUserRole role);
}
