package de.makibytes.registerwerk.auth.internal;

import de.makibytes.registerwerk.shared.InvalidCredentialsException;
import de.makibytes.registerwerk.shared.LoginDisabledException;
import de.makibytes.registerwerk.shared.LoginThrottledException;
import de.makibytes.registerwerk.auth.api.JwtMintingService;
import de.makibytes.registerwerk.auth.api.RegisterwerkAuthProperties;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.UserAuthProvider;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class AuthService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AuthService.class);

    /**
     * Constant BCrypt hash of a random value, used to equalize response timing
     * when the email does not exist — otherwise the missing hash comparison
     * makes user enumeration possible via response-time measurement.
     */
    private static final String LEGACY_DUMMY_HASH =
            "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final AppUserRepository users;
    private final PasswordEncoder encoder;
    private final JwtMintingService minter;
    private final RegisterwerkAuthProperties props;
    private final LoginAttemptLimiter attemptLimiter;
    /** Made on first use, in the scheme new hashes use, so an unknown account costs what a known one does. */
    private volatile String dummyHash;
    private final SeededAdminPolicy seededAdminPolicy;

    /** Test/legacy constructor: no seeded-admin login restriction. */
    public AuthService(
            AppUserRepository users,
            PasswordEncoder encoder,
            JwtMintingService minter,
            RegisterwerkAuthProperties props,
            LoginAttemptLimiter attemptLimiter) {
        this(users, encoder, minter, props, attemptLimiter, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    AuthService(
            AppUserRepository users,
            PasswordEncoder encoder,
            JwtMintingService minter,
            RegisterwerkAuthProperties props,
            LoginAttemptLimiter attemptLimiter,
            SeededAdminPolicy seededAdminPolicy) {
        this.seededAdminPolicy = seededAdminPolicy;
        this.users = users;
        this.encoder = encoder;
        this.minter = minter;
        this.props = props;
        this.attemptLimiter = attemptLimiter;
    }

    /**
     * Deliberately not {@code @Transactional}: a transaction would pin a pooled connection through the BCrypt
     * work (~100 ms of CPU) and the second connection {@code recordFailure} needs, so a flood of failing
     * logins larger than the pool starved it (C4). Every database step here - throttle check, user lookup,
     * counter update, last-login stamp - is its own short statement or transaction. The throttle never
     * sleeps: a caller who must wait is answered with 429 and {@code Retry-After}.
     */
    public LoginResult login(String email, String rawPassword, String clientIp) {
        if (props.isEntraEnabled()) {
            throw new LoginDisabledException();
        }
        LoginAttemptLimiter.Decision decision = attemptLimiter.check(email, clientIp);
        if (decision.blocked()) {
            // Keyed on e-mail and client address only, never on whether the account exists, so the same
            // answer covers known and unknown accounts and confirms nothing.
            throw new LoginThrottledException(decision.retryAfterSeconds());
        }
        Optional<AppUser> candidate = users.findByEmailIgnoreCase(email)
            .filter(AppUser::isEnabled)
            .filter(found -> found.getAuthProvider() == UserAuthProvider.LOCAL);

        if (candidate.isEmpty()) {
            // Burn a comparable amount of CPU so unknown emails are not
            // distinguishable from wrong passwords by timing.
            encoder.matches(rawPassword, dummyHash());
            attemptLimiter.recordFailure(email, clientIp);
            throw new InvalidCredentialsException();
        }
        AppUser user = candidate.get();
        if (user.getPasswordHash() == null || !encoder.matches(rawPassword, user.getPasswordHash())) {
            attemptLimiter.recordFailure(email, clientIp);
            throw new InvalidCredentialsException();
        }
        if (seededAdminPolicy != null && seededAdminPolicy.refusesLogin(user)) {
            // 7A-12: the unrotated bootstrap account may not log in while another admin can recover it.
            log.warn("Password login refused for the seeded administrator: default credentials past the grace period");
            attemptLimiter.recordFailure(email, clientIp);
            throw new InvalidCredentialsException();
        }
        attemptLimiter.recordSuccess(email, clientIp);
        upgradeHash(user, rawPassword);
        Instant now = Instant.now();
        users.touchLastLogin(user.getId(), now);
        user.setLastLoginAt(now);
        // must_change_password (seeded/reset accounts, production mode): the login succeeds, but only to a
        // role-less token that the session guard lets reach POST /api/v1/auth/change-password and nothing else.
        boolean mustChange = user.isMustChangePassword();
        String token = mustChange ? minter.mintPasswordChange(user) : minter.mint(user);
        return new LoginResult(
            token,
            user.getId(),
            user.getRoles().stream().map(Enum::name).toList(),
            user.getEmail(),
            user.getFullName(),
            user.getLegalEntityId(),
            mustChange ? Math.min(props.getTokenTtlSeconds(), JwtMintingService.PASSWORD_CHANGE_TTL_SECONDS)
                       : props.getTokenTtlSeconds(),
            mustChange
        );
    }

    private String dummyHash() {
        String hash = dummyHash;
        if (hash == null) {
            String made = encoder.encode(UUID.randomUUID().toString());
            hash = dummyHash = made != null ? made : LEGACY_DUMMY_HASH;
        }
        return hash;
    }

    /**
     * A hash that is not in the scheme new hashes use (an old bcrypt hash after the scheme moved, or one without a
     * prefix) is replaced now that the password is at hand. Compare-and-set, so a password change that lands in
     * between is never overwritten; a failure here never fails the login.
     */
    private void upgradeHash(AppUser user, String rawPassword) {
        try {
            String stored = user.getPasswordHash();
            if (encoder.upgradeEncoding(stored)) {
                String fresh = encoder.encode(rawPassword);
                if (users.replacePasswordHash(user.getId(), stored, fresh) == 1) {
                    user.setPasswordHash(fresh);
                }
            }
        } catch (RuntimeException e) {
            log.warn("Password hash of user {} could not be upgraded: {}", user.getId(), e.toString());
        }
    }

    public record LoginResult(
        String token, UUID userId, List<String> roles,
        String email, String name, UUID entityId, long ttlSeconds, boolean passwordChangeRequired
    ) {
        public LoginResult(String token, UUID userId, List<String> roles, String email, String name, UUID entityId,
                           long ttlSeconds) {
            this(token, userId, roles, email, name, entityId, ttlSeconds, false);
        }
    }
}
