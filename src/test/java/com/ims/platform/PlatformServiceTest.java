package com.ims.platform;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.outbox.OutboxEventRepository;
import com.ims.config.security.JwtTokenService;
import com.ims.entitlement.spi.EntitlementAdminPort;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.identity.spi.TenantProvisioningPort;
import com.ims.identity.spi.TenantReadPort;
import com.ims.stock.spi.StockReadPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PlatformServiceTest {

    @Mock private PlatformUserRepository platformUserRepository;
    @Mock private TenantUsageSnapshotRepository usageSnapshotRepository;
    @Mock private SupportSessionRepository supportSessionRepository;
    @Mock private PlatformAuditLogRepository platformAuditLogRepository;
    @Mock private PlatformAuditRecorder platformAuditRecorder;
    @Mock private TenantReadPort tenantReadPort;
    @Mock private EntitlementAdminPort entitlementAdminPort;
    @Mock private EntitlementFacade entitlementFacade;
    @Mock private OutboxEventRepository outboxEventRepository;
    @Mock private AuditRecorder auditRecorder;
    @Mock private CatalogReadPort catalogReadPort;
    @Mock private StockReadPort stockReadPort;
    @Mock private JwtTokenService jwtTokenService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private TenantProvisioningPort tenantProvisioningPort;

    private PlatformService service;

    @BeforeEach
    void setUp() {
        service = new PlatformService(
                platformUserRepository,
                usageSnapshotRepository,
                supportSessionRepository,
                platformAuditLogRepository,
                platformAuditRecorder,
                tenantReadPort,
                entitlementAdminPort,
                entitlementFacade,
                outboxEventRepository,
                auditRecorder,
                catalogReadPort,
                stockReadPort,
                jwtTokenService,
                passwordEncoder,
                tenantProvisioningPort,
                "platform@ims.dev",
                "Password123!"
        );
    }

    @Test
    void loginSeedAndListTenantsWork() throws Exception {
        when(platformUserRepository.findByEmailIgnoreCase("platform@ims.dev")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("Password123!")).thenReturn("hash");
        service.run(null);
        verify(platformUserRepository).saveAndFlush(any(PlatformUser.class));

        assertThatThrownBy(() -> service.login("platform@ims.dev", "wrong"))
                .isInstanceOf(ResponseStatusException.class);

        UUID opId = UUID.randomUUID();
        PlatformUser op = new PlatformUser();
        op.setId(opId);
        op.setEmail("platform@ims.dev");
        op.setFullName("Admin");
        op.setRole("PLATFORM_ADMIN");
        op.setActive(true);
        op.setPasswordHash("hash");

        when(platformUserRepository.findByEmailIgnoreCase("platform@ims.dev")).thenReturn(Optional.of(op));
        when(passwordEncoder.matches("Password123!", "hash")).thenReturn(true);
        when(jwtTokenService.createPlatformAccessToken(opId, "platform@ims.dev", "Admin", "PLATFORM_ADMIN"))
                .thenReturn("plat-jwt");

        PlatformService.PlatformLoginResponse resp = service.login("platform@ims.dev", "Password123!");
        assertThat(resp.accessToken()).isEqualTo("plat-jwt");

        UUID tId = UUID.randomUUID();
        var summary = new TenantReadPort.TenantSummary(tId, "Acme", "acme", "ACTIVE", "USD", "UTC", Instant.now());
        when(tenantReadPort.findPage(null, PageRequest.of(0, 10))).thenReturn(new PageImpl<>(List.of(summary)));
        when(entitlementAdminPort.getTenantPlanSummaries(List.of(tId)))
                .thenReturn(Map.of(tId, new EntitlementAdminPort.TenantPlanSummary("PRO", "Professional")));
        when(tenantReadPort.countUsersByTenantIds(List.of(tId))).thenReturn(Map.of(tId, 5L));

        Page<PlatformService.TenantSummaryView> tenants = service.listTenants(null, PageRequest.of(0, 10));
        assertThat(tenants.getContent()).hasSize(1);
        assertThat(tenants.getContent().getFirst().planCode()).isEqualTo("PRO");

        when(tenantReadPort.findById(tId)).thenReturn(Optional.of(summary));
        when(tenantReadPort.countUsersForTenant(tId)).thenReturn(5L);
        when(catalogReadPort.countParts()).thenReturn(2L);
        when(stockReadPort.countLocations()).thenReturn(3L);
        when(stockReadPort.countStockItems()).thenReturn(4L);
        when(usageSnapshotRepository.findByTenantIdAndSnapshotDate(any(), any())).thenReturn(Optional.empty());
        when(usageSnapshotRepository.saveAndFlush(any(TenantUsageSnapshot.class))).thenAnswer(inv -> inv.getArgument(0));

        var actor = new JwtTokenService.PlatformUserPrincipal(opId, "platform@ims.dev", "Admin", "PLATFORM_ADMIN");
        TenantUsageSnapshot snap = service.captureUsageSnapshot(actor, tId);
        assertThat(snap.getPartsCount()).isEqualTo(2L);
        assertThat(snap.getLocationsCount()).isEqualTo(3L);
        verify(platformAuditRecorder, org.mockito.Mockito.times(3)).recordInNewTransaction(any());
    }

    @Test
    void customPlatformAdminRotatesPasswordWhenSecretChanges() {
        PlatformService customService = new PlatformService(
                platformUserRepository,
                usageSnapshotRepository,
                supportSessionRepository,
                platformAuditLogRepository,
                platformAuditRecorder,
                tenantReadPort,
                entitlementAdminPort,
                entitlementFacade,
                outboxEventRepository,
                auditRecorder,
                catalogReadPort,
                stockReadPort,
                jwtTokenService,
                passwordEncoder,
                tenantProvisioningPort,
                "ops@acme.io",
                "NewProdSecret!"
        );

        PlatformUser existing = new PlatformUser();
        existing.setEmail("ops@acme.io");
        existing.setPasswordHash("old-hash");
        existing.setActive(false);

        when(platformUserRepository.findByEmailIgnoreCase("ops@acme.io")).thenReturn(Optional.of(existing));
        when(passwordEncoder.matches("NewProdSecret!", "old-hash")).thenReturn(false);
        when(passwordEncoder.encode("NewProdSecret!")).thenReturn("new-hash");

        customService.run(null);

        assertThat(existing.getPasswordHash()).isEqualTo("new-hash");
        assertThat(existing.isActive()).isTrue();
        verify(platformUserRepository).saveAndFlush(existing);
    }

    @Test
    void createTenantDelegatesToProvisioningAndRecordsAuditInNewTransaction() {
        UUID tId = UUID.randomUUID();
        UUID uId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        var actor = new JwtTokenService.PlatformUserPrincipal(opId, "platform@ims.dev", "Admin", "PLATFORM_ADMIN");
        var cmd = new TenantProvisioningPort.ProvisionTenantCommand(
                "Beta Corp", "beta-corp", "admin@beta.io", "Beta Admin", "Password123!", "USD", "UTC", "PRO"
        );
        var tokens = new TenantProvisioningPort.AuthTokensResponse(
                "at", "rt", 1800L, uId, tId, "Beta Corp", "beta-corp", "admin@beta.io", "Beta Admin", java.util.Set.of("ADMIN:VIEW")
        );
        var summary = new TenantReadPort.TenantSummary(tId, "Beta Corp", "beta-corp", "ACTIVE", "USD", "UTC", Instant.now());

        when(tenantProvisioningPort.registerTenant(cmd, true)).thenReturn(tokens);
        when(tenantReadPort.findById(tId)).thenReturn(Optional.of(summary));
        when(entitlementAdminPort.getTenantPlanSummaries(List.of(tId)))
                .thenReturn(Map.of(tId, new EntitlementAdminPort.TenantPlanSummary("PRO", "Professional")));
        when(tenantReadPort.countUsersForTenant(tId)).thenReturn(1L);

        PlatformService.TenantSummaryView view = service.createTenant(actor, cmd);

        assertThat(view.id()).isEqualTo(tId);
        assertThat(view.slug()).isEqualTo("beta-corp");
        assertThat(view.planCode()).isEqualTo("PRO");
        assertThat(view.userCount()).isEqualTo(1L);
        verify(tenantProvisioningPort).registerTenant(cmd, true);
        verify(platformAuditRecorder).recordInNewTransaction(any());
    }
}
