package com.ims.identity.application;

import com.ims.common.audit.AuditRecorder;
import com.ims.config.security.JwtTokenService;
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
import com.ims.platform.PlatformAuditRecorder;
import com.ims.shared.exception.ForbiddenException;
import com.ims.shared.exception.UnauthorizedException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuthenticationServiceTest {

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private UserAccountRepository userAccountRepository;

    @Mock
    private RoleRepository roleRepository;

    @Mock
    private UserRoleAssignmentRepository userRoleAssignmentRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private AuditRecorder auditRecorder;

    @Mock
    private PlatformAuditRecorder platformAuditRecorder;

    @Mock
    private JwtTokenService jwtTokenService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private TransactionTemplate transactionTemplate;

    @InjectMocks
    private AuthenticationService service;

    @Test
    void loginRejectsUnknownUserAndSuspendedTenant() {
        when(userAccountRepository.findByEmailIgnoreCase("nobody@ims.dev")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.login("nobody@ims.dev", "pass"))
                .isInstanceOf(UnauthorizedException.class);
        verify(platformAuditRecorder).recordInNewTransaction(any());

        UUID tenantId = UUID.randomUUID();
        UserAccount user = new UserAccount();
        user.setId(UUID.randomUUID());
        user.setTenantId(tenantId);
        user.setEmail("alice@ims.dev");
        Tenant suspended = new Tenant();
        suspended.setId(tenantId);
        suspended.setStatus("SUSPENDED");

        when(userAccountRepository.findByEmailIgnoreCase("alice@ims.dev")).thenReturn(Optional.of(user));
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(suspended));

        assertThatThrownBy(() -> service.login("alice@ims.dev", "pass"))
                .isInstanceOf(ForbiddenException.class);
        verify(auditRecorder).recordInNewTransactionForTenant(eq(tenantId), any());
    }

    @Test
    void loginSuccessRefreshLogoutAndPasswordResetFlowsWork() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();

        Tenant activeTenant = new Tenant();
        activeTenant.setId(tenantId);
        activeTenant.setSlug("acme");
        activeTenant.setName("Acme");
        activeTenant.setStatus("ACTIVE");

        UserAccount activeUser = new UserAccount();
        activeUser.setId(userId);
        activeUser.setTenantId(tenantId);
        activeUser.setEmail("bob@ims.dev");
        activeUser.setFullName("Bob");
        activeUser.setPasswordHash("hashed");
        activeUser.setStatus("ACTIVE");

        Role role = new Role();
        role.setId(roleId);
        role.setName("ADMIN");
        role.setPermissions(List.of("PART:VIEW"));
        UserRoleAssignment ura = new UserRoleAssignment();
        ura.setUserId(userId);
        ura.setRoleId(roleId);

        PlatformTransactionManager txMgr = mock(PlatformTransactionManager.class);
        when(txMgr.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(transactionTemplate.getTransactionManager()).thenReturn(txMgr);

        when(userAccountRepository.findByEmailIgnoreCase("bob@ims.dev")).thenReturn(Optional.of(activeUser));
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(activeTenant));
        when(passwordEncoder.matches("wrong", "hashed")).thenReturn(false);
        when(passwordEncoder.matches("secret", "hashed")).thenReturn(true);
        when(passwordEncoder.encode(anyString())).thenReturn("new-hash");
        when(userRoleAssignmentRepository.findByUserId(userId)).thenReturn(List.of(ura));
        when(roleRepository.findById(roleId)).thenReturn(Optional.of(role));
        when(jwtTokenService.createTenantAccessToken(any(), any(), any(), any(), any())).thenReturn("jwt-access");
        when(jwtTokenService.getAccessTokenTtlSeconds()).thenReturn(900L);
        when(userAccountRepository.save(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        when(refreshTokenRepository.save(any(RefreshToken.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> service.login("bob@ims.dev", "wrong"))
                .isInstanceOf(UnauthorizedException.class);

        var loginResp = service.login("bob@ims.dev", "secret");
        assertThat(loginResp.accessToken()).isEqualTo("jwt-access");
        assertThat(loginResp.email()).isEqualTo("bob@ims.dev");

        RefreshToken storedRefresh = new RefreshToken();
        storedRefresh.setUserId(userId);
        storedRefresh.setTenantId(tenantId);
        storedRefresh.setTokenHash(JwtTokenService.sha256Hex("raw-rt"));
        storedRefresh.setExpiresAt(Instant.now().plusSeconds(3600));
        when(refreshTokenRepository.findByTokenHashForUpdate(JwtTokenService.sha256Hex("raw-rt")))
                .thenReturn(Optional.of(storedRefresh));
        when(refreshTokenRepository.findByTokenHash(JwtTokenService.sha256Hex("raw-rt")))
                .thenReturn(Optional.of(storedRefresh));
        when(userAccountRepository.findById(userId)).thenReturn(Optional.of(activeUser));

        var refreshed = service.refresh("raw-rt");
        assertThat(refreshed.accessToken()).isEqualTo("jwt-access");
        assertThat(storedRefresh.isRevoked()).isTrue();
        assertThat(storedRefresh.getRotatedAt()).isNotNull();

        // Concurrent/retried refresh within the 60s rotation grace window succeeds without revoking other tokens
        var concurrentRefreshed = service.refresh("raw-rt");
        assertThat(concurrentRefreshed.accessToken()).isEqualTo("jwt-access");

        // Refresh after grace window or explicit logout fails and revokes active tokens
        storedRefresh.setRotatedAt(Instant.now().minusSeconds(120));
        assertThatThrownBy(() -> service.refresh("raw-rt"))
                .isInstanceOf(UnauthorizedException.class);

        storedRefresh.setRevoked(false);
        storedRefresh.setRotatedAt(null);
        service.logout("raw-rt");
        assertThat(storedRefresh.isRevoked()).isTrue();

        assertThat(service.requestPasswordReset("missing@ims.dev")).isNull();
        String resetTok = service.requestPasswordReset("bob@ims.dev");
        assertThat(resetTok).isNotBlank();
        when(userAccountRepository.findByResetToken(resetTok)).thenReturn(Optional.of(activeUser));
        service.resetPassword(resetTok, "NewPass123!");
        assertThat(activeUser.getResetToken()).isNull();

        when(userAccountRepository.findByResetToken("bad-tok")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.resetPassword("bad-tok", "NewPass123!"))
                .isInstanceOf(ValidationException.class);
    }
}
