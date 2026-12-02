package com.ims.identity.application;

import com.ims.common.audit.AuditRecorder;
import com.ims.config.security.JwtTokenService;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.UserAccount;
import com.ims.identity.infrastructure.persistence.RefreshTokenRepository;
import com.ims.identity.infrastructure.persistence.RoleRepository;
import com.ims.identity.infrastructure.persistence.TenantRepository;
import com.ims.identity.infrastructure.persistence.UserAccountRepository;
import com.ims.identity.infrastructure.persistence.UserRoleAssignmentRepository;
import com.ims.platform.PlatformAuditRecorder;
import com.ims.shared.exception.ForbiddenException;
import com.ims.shared.exception.UnauthorizedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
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
}
