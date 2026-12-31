package com.ims.identity.application;

import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.IdentityAuditEntry;
import com.ims.common.audit.snapshot.IdentitySnapshots.UserSnapshot;
import com.ims.common.email.EmailQueue;
import com.ims.common.email.EmailTemplate;
import com.ims.common.ratelimit.RequestRateLimiter;
import com.ims.config.security.JwtTokenService;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.domain.model.RefreshToken;
import com.ims.identity.domain.model.Role;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.UserAccount;
import com.ims.identity.domain.model.UserRoleAssignment;
import com.ims.identity.infrastructure.persistence.RefreshTokenRepository;
import com.ims.identity.infrastructure.persistence.RoleRepository;
import com.ims.identity.infrastructure.persistence.TenantRepository;
import com.ims.identity.infrastructure.persistence.UserAccountRepository;
import com.ims.identity.infrastructure.persistence.UserRoleAssignmentRepository;
import com.ims.identity.spi.TenantProvisioningPort;
import com.ims.platform.PlatformAuditEntry;
import com.ims.platform.PlatformAuditRecorder;
import com.ims.shared.exception.ForbiddenException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.UnauthorizedException;
import com.ims.shared.exception.ValidationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class AuthenticationService {

    private static final Duration REFRESH_TOKEN_TTL = Duration.ofDays(14);
    private static final Duration ROTATION_GRACE_WINDOW = Duration.ofSeconds(60);
    private static final RequestRateLimiter.Limit RESET_PER_MINUTE = new RequestRateLimiter.Limit(1, Duration.ofMinutes(1));
    private static final RequestRateLimiter.Limit RESET_PER_HOUR = new RequestRateLimiter.Limit(5, Duration.ofHours(1));

    private final TenantRepository tenantRepository;
    private final UserAccountRepository userAccountRepository;
    private final RoleRepository roleRepository;
    private final UserRoleAssignmentRepository userRoleAssignmentRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuditRecorder auditRecorder;
    private final PlatformAuditRecorder platformAuditRecorder;
    private final JwtTokenService jwtTokenService;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transactionTemplate;
    private final EmailQueue emailQueue;
    private final RequestRateLimiter rateLimiter;

    public AuthenticationService(
            TenantRepository tenantRepository,
            UserAccountRepository userAccountRepository,
            RoleRepository roleRepository,
            UserRoleAssignmentRepository userRoleAssignmentRepository,
            RefreshTokenRepository refreshTokenRepository,
            AuditRecorder auditRecorder,
            PlatformAuditRecorder platformAuditRecorder,
            JwtTokenService jwtTokenService,
            PasswordEncoder passwordEncoder,
            TransactionTemplate transactionTemplate,
            EmailQueue emailQueue,
            RequestRateLimiter rateLimiter
    ) {
        this.tenantRepository = tenantRepository;
        this.userAccountRepository = userAccountRepository;
        this.roleRepository = roleRepository;
        this.userRoleAssignmentRepository = userRoleAssignmentRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.auditRecorder = auditRecorder;
        this.platformAuditRecorder = platformAuditRecorder;
        this.jwtTokenService = jwtTokenService;
        this.passwordEncoder = passwordEncoder;
        this.transactionTemplate = transactionTemplate;
        this.emailQueue = emailQueue;
        this.rateLimiter = rateLimiter;
    }

    public TenantProvisioningPort.AuthTokensResponse login(String email, String password) {
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        UserAccount user = userAccountRepository.findByEmailIgnoreCase(normalizedEmail).orElse(null);
        if (user == null) {
            platformAuditRecorder.recordInNewTransaction(PlatformAuditEntry.unknownTenantLogin(normalizedEmail));
            throw new UnauthorizedException("Invalid email or password.");
        }
        Tenant tenant = tenantRepository.findById(user.getTenantId())
                .orElseThrow(() -> new UnauthorizedException("Tenant not found."));

        if (!Tenant.Status.ACTIVE.name().equals(tenant.getStatus())) {
            auditRecorder.recordInNewTransactionForTenant(
                    tenant.getId(),
                    IdentityAuditEntry.loginRejected(user.getId(), user.getEmail(), "TENANT_SUSPENDED")
            );
            throw new ForbiddenException("TENANT_SUSPENDED", "TENANT_SUSPENDED");
        }
        if (!UserAccount.Status.ACTIVE.name().equals(user.getStatus())) {
            auditRecorder.recordInNewTransactionForTenant(
                    tenant.getId(),
                    IdentityAuditEntry.loginRejected(user.getId(), user.getEmail(), "USER_INACTIVE")
            );
            throw new ForbiddenException("User account is not active.");
        }

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            auditRecorder.recordInNewTransactionForTenant(
                    tenant.getId(),
                    IdentityAuditEntry.loginRejected(user.getId(), user.getEmail(), "INVALID_PASSWORD")
            );
            throw new UnauthorizedException("Invalid email or password.");
        }

        user.setLastLoginAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        userAccountRepository.save(user);

        UserSnapshot snap = toUserSnapshot(user, tenant.getId());
        auditRecorder.recordInNewTransactionForTenant(
                tenant.getId(),
                IdentityAuditEntry.loginSuccess(snap)
        );

        return issueTokensForUser(user, tenant);
    }

    public TenantProvisioningPort.AuthTokensResponse refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new UnauthorizedException("Refresh token is required.");
        }
        String hash = JwtTokenService.sha256Hex(rawRefreshToken);

        record VerifiedRefresh(UserAccount user, Tenant tenant, UUID familyId, UnauthorizedException unauthorized) {}

        TransactionTemplate lockTx = new TransactionTemplate(transactionTemplate.getTransactionManager());
        VerifiedRefresh verified = lockTx.execute(status -> {
            RefreshToken existing = refreshTokenRepository.findByTokenHashForUpdate(hash).orElse(null);
            if (existing == null) {
                return new VerifiedRefresh(null, null, null, new UnauthorizedException("Invalid refresh token."));
            }

            Instant now = Instant.now();
            if (existing.getExpiresAt().isBefore(now)) {
                revokeAllActiveTokensForUser(existing.getUserId());
                return new VerifiedRefresh(null, null, null, new UnauthorizedException("Refresh token is expired or already used."));
            }

            if (existing.isExplicitlyRevoked()) {
                revokeAllActiveTokensForUser(existing.getUserId());
                return new VerifiedRefresh(null, null, null, new UnauthorizedException("Refresh token is expired or already used."));
            }

            UUID familyId = existing.getFamilyId() != null ? existing.getFamilyId() : existing.getId();
            if (existing.isRevoked()) {
                boolean withinGraceWindow = existing.getRotatedAt() != null
                        && existing.getRotatedAt().plus(ROTATION_GRACE_WINDOW).isAfter(now);
                if (!withinGraceWindow) {
                    revokeAllActiveTokensForUser(existing.getUserId());
                    return new VerifiedRefresh(null, null, null, new UnauthorizedException("Refresh token is expired or already used."));
                }
            } else {
                existing.setFamilyId(familyId);
                existing.setRevoked(true);
                existing.setRotatedAt(now);
                refreshTokenRepository.save(existing);
            }

            UserAccount user = userAccountRepository.findById(existing.getUserId()).orElse(null);
            if (user == null) {
                return new VerifiedRefresh(null, null, null, new UnauthorizedException("User not found."));
            }
            Tenant tenant = tenantRepository.findById(user.getTenantId()).orElse(null);
            if (tenant == null) {
                return new VerifiedRefresh(null, null, null, new UnauthorizedException("Tenant not found."));
            }

            if (!Tenant.Status.ACTIVE.name().equals(tenant.getStatus())) {
                throw new ForbiddenException("TENANT_SUSPENDED", "TENANT_SUSPENDED");
            }
            return new VerifiedRefresh(user, tenant, familyId, null);
        });

        if (verified == null) {
            throw new UnauthorizedException("Invalid refresh token.");
        }
        if (verified.unauthorized() != null) {
            throw verified.unauthorized();
        }
        return issueTokensForUser(verified.user(), verified.tenant(), verified.familyId());
    }

    private void revokeAllActiveTokensForUser(UUID userId) {
        for (RefreshToken token : refreshTokenRepository.findByUserIdAndExplicitlyRevokedFalse(userId)) {
            token.setRevoked(true);
            token.setExplicitlyRevoked(true);
            token.setRotatedAt(null);
            refreshTokenRepository.save(token);
        }
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        String hash = JwtTokenService.sha256Hex(rawRefreshToken);
        refreshTokenRepository.findByTokenHash(hash).ifPresent(rt -> {
            rt.setRevoked(true);
            rt.setExplicitlyRevoked(true);
            refreshTokenRepository.save(rt);
            if (rt.getFamilyId() != null) {
                for (RefreshToken familyMember : refreshTokenRepository.findByFamilyId(rt.getFamilyId())) {
                    if (!familyMember.getId().equals(rt.getId())) {
                        familyMember.setRevoked(true);
                        familyMember.setExplicitlyRevoked(true);
                        refreshTokenRepository.save(familyMember);
                    }
                }
            }
            String actorEmail = userAccountRepository.findById(rt.getUserId())
                    .map(UserAccount::getEmail)
                    .orElse(null);
            auditRecorder.recordInNewTransactionForTenant(
                    rt.getTenantId(),
                    IdentityAuditEntry.logout(rt.getUserId(), actorEmail)
            );
        });
    }

    public TenantProvisioningPort.AuthTokensResponse acceptInvite(String inviteToken, String fullName, String password) {
        UserAccount user = userAccountRepository.findByInviteTokenHash(JwtTokenService.sha256Hex(inviteToken.trim()))
                .filter(u -> UserAccount.Status.INVITED.name().equals(u.getStatus()))
                .filter(u -> u.getInviteExpiresAt() != null && u.getInviteExpiresAt().isAfter(Instant.now()))
                .orElseThrow(() -> new ResourceNotFoundException("Invalid or expired invitation token."));
        Tenant tenant = tenantRepository.findById(user.getTenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found."));

        UserSnapshot beforeSnap = toUserSnapshot(user, tenant.getId());
        user.setFullName(fullName.trim());
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setStatus(UserAccount.Status.ACTIVE.name());
        user.setInviteTokenHash(null);
        user.setInviteExpiresAt(null);
        user.setLastLoginAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        userAccountRepository.save(user);

        UserSnapshot afterSnap = toUserSnapshot(user, tenant.getId());
        auditRecorder.recordInNewTransactionForTenant(
                tenant.getId(),
                IdentityAuditEntry.acceptInvite(beforeSnap, afterSnap)
        );

        return issueTokensForUser(user, tenant);
    }

    /**
     * Queues a reset email when the address belongs to an active account. Callers must respond identically in
     * every case, so an unknown address or a repeated request is silently ignored.
     */
    @Transactional
    public void requestPasswordReset(String email) {
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        if (!rateLimiter.tryAcquire("password-reset:" + normalizedEmail, RESET_PER_MINUTE, RESET_PER_HOUR)) {
            return;
        }
        Optional<UserAccount> userOpt = userAccountRepository.findByEmailIgnoreCase(normalizedEmail);
        if (userOpt.isEmpty()) {
            return;
        }
        UserAccount user = userOpt.get();
        if (UserAccount.Status.ACTIVE.name().equals(user.getStatus())) {
            emailQueue.enqueue(EmailTemplate.PASSWORD_RESET, user.getTenantId(), user.getId());
        }
        auditRecorder.recordInNewTransactionForTenant(
                user.getTenantId(),
                IdentityAuditEntry.requestPasswordReset(user.getId(), user.getEmail())
        );
    }

    @Transactional
    public void resetPassword(String resetToken, String newPassword) {
        UserAccount user = userAccountRepository.findByResetTokenHash(JwtTokenService.sha256Hex(resetToken.trim()))
                .orElseThrow(() -> new ValidationException("Invalid password reset token."));
        if (user.getResetExpiresAt() == null || user.getResetExpiresAt().isBefore(Instant.now())) {
            throw new ValidationException("Password reset token has expired.");
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setResetTokenHash(null);
        user.setResetExpiresAt(null);
        user.setUpdatedAt(Instant.now());
        userAccountRepository.save(user);
        revokeAllActiveTokensForUser(user.getId());
        emailQueue.enqueue(EmailTemplate.PASSWORD_CHANGED, user.getTenantId(), user.getId());

        UserSnapshot snap = toUserSnapshot(user, user.getTenantId());
        auditRecorder.recordInNewTransactionForTenant(
                user.getTenantId(),
                IdentityAuditEntry.resetPassword(snap)
        );
    }

    private UserSnapshot toUserSnapshot(UserAccount user, UUID tenantId) {
        List<String> roleNames = TenantContext.callUncheckedAs(tenantId, () -> {
            List<UserRoleAssignment> assignments = userRoleAssignmentRepository.findByUserId(user.getId());
            return assignments.stream()
                    .map(a -> roleRepository.findById(a.getRoleId()).map(Role::getName).orElse(null))
                    .filter(java.util.Objects::nonNull)
                    .sorted()
                    .toList();
        });
        return new UserSnapshot(user.getId(), user.getEmail(), user.getFullName(), user.getStatus(), roleNames);
    }

    public Set<String> resolveEffectivePermissions(UUID tenantId, UUID userId) {
        TransactionTemplate newTx = new TransactionTemplate(transactionTemplate.getTransactionManager());
        newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        newTx.setReadOnly(true);
        return TenantContext.callUncheckedAs(tenantId, () ->
                newTx.execute(status -> {
                    List<UserRoleAssignment> assignments = userRoleAssignmentRepository.findByUserId(userId);
                    Set<String> perms = new LinkedHashSet<>();
                    for (UserRoleAssignment a : assignments) {
                        roleRepository.findById(a.getRoleId()).ifPresent(role -> perms.addAll(role.getPermissions()));
                    }
                    return perms;
                })
        );
    }

    public TenantProvisioningPort.AuthTokensResponse issueTokensForUser(UserAccount user, Tenant tenant) {
        return issueTokensForUser(user, tenant, null);
    }

    private TenantProvisioningPort.AuthTokensResponse issueTokensForUser(UserAccount user, Tenant tenant, UUID familyId) {
        Set<String> permissions = resolveEffectivePermissions(tenant.getId(), user.getId());
        String accessToken = jwtTokenService.createTenantAccessToken(
                user.getId(),
                tenant.getId(),
                user.getEmail(),
                user.getFullName(),
                permissions
        );

        String rawRefreshToken = JwtTokenService.generateRandomToken(32);
        RefreshToken rt = new RefreshToken();
        rt.setUserId(user.getId());
        rt.setTenantId(tenant.getId());
        rt.setFamilyId(familyId != null ? familyId : rt.getId());
        rt.setTokenHash(JwtTokenService.sha256Hex(rawRefreshToken));
        rt.setExpiresAt(Instant.now().plus(REFRESH_TOKEN_TTL));
        refreshTokenRepository.save(rt);

        return new TenantProvisioningPort.AuthTokensResponse(
                accessToken,
                rawRefreshToken,
                jwtTokenService.getAccessTokenTtlSeconds(),
                user.getId(),
                tenant.getId(),
                tenant.getName(),
                tenant.getSlug(),
                user.getEmail(),
                user.getFullName(),
                permissions
        );
    }
}
