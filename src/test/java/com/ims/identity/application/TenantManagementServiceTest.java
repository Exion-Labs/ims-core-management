package com.ims.identity.application;

import com.ims.collaboration.spi.TabularExportPort;
import com.ims.common.audit.AuditEventRepository;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.email.EmailQueue;
import com.ims.common.ratelimit.RequestRateLimiter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.config.security.TenantUserPrincipal;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.identity.domain.model.ApiToken;
import com.ims.identity.domain.model.Role;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.TenantSetting;
import com.ims.identity.domain.model.UserAccount;
import com.ims.identity.domain.model.UserRoleAssignment;
import com.ims.identity.infrastructure.persistence.ApiTokenRepository;
import com.ims.identity.infrastructure.persistence.RoleRepository;
import com.ims.identity.infrastructure.persistence.TenantRepository;
import com.ims.identity.infrastructure.persistence.TenantSettingRepository;
import com.ims.identity.infrastructure.persistence.UserAccountRepository;
import com.ims.identity.infrastructure.persistence.UserRoleAssignmentRepository;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ForbiddenException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TenantManagementServiceTest {

    @Mock private TenantRepository tenantRepository;
    @Mock private UserAccountRepository userAccountRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private UserRoleAssignmentRepository userRoleAssignmentRepository;
    @Mock private ApiTokenRepository apiTokenRepository;
    @Mock private TenantSettingRepository tenantSettingRepository;
    @Mock private ReferenceSequenceService referenceSequenceService;
    @Mock private EntitlementFacade entitlementFacade;
    @Mock private DashboardService dashboardService;
    @Mock private AuditRecorder auditRecorder;
    @Mock private AuditEventRepository auditEventRepository;
    @Mock private TabularExportPort tabularExportPort;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private EmailQueue emailQueue;
    @Mock private RequestRateLimiter rateLimiter;

    @Test
    void getMeAndUpdateOrganizationReturnTenantSummaryAndRecordAudit() {
        TenantManagementService service = new TenantManagementService(
                tenantRepository, userAccountRepository, roleRepository, userRoleAssignmentRepository,
                apiTokenRepository, tenantSettingRepository, referenceSequenceService, entitlementFacade,
                dashboardService, auditRecorder, auditEventRepository, tabularExportPort, passwordEncoder, List.of(),
                emailQueue, rateLimiter
        );

        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        Tenant tenant = new Tenant();
        tenant.setId(tenantId);
        tenant.setName("Acme");
        tenant.setSlug("acme");
        tenant.setBaseCurrency("USD");
        tenant.setTimezone("UTC");

        UserAccount user = new UserAccount();
        user.setId(userId);
        user.setEmail("admin@acme.dev");
        user.setFullName("Admin");

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(userAccountRepository.findByTenantIdAndId(tenantId, userId)).thenReturn(Optional.of(user));
        when(entitlementFacade.getEffectiveForCurrentTenant()).thenReturn(
                new EntitlementFacade.EffectiveEntitlements(
                        tenantId, "PRO", "Professional", "ACTIVE", null,
                        Map.of(Feature.MAX_USERS, new EntitlementFacade.EffectiveFeature(
                                "MAX_USERS", Feature.FeatureType.LIMIT, true, 25L, "PLAN", null, null, ""
                        ))
                )
        );
        when(userAccountRepository.countByTenantIdAndStatusNot(tenantId, "DISABLED")).thenReturn(3L);
        when(apiTokenRepository.findByTenantIdOrderByCreatedAtDesc(tenantId)).thenReturn(List.of());
        when(tenantRepository.save(any(Tenant.class))).thenAnswer(inv -> inv.getArgument(0));
        when(tenantSettingRepository.findBySettingKey(any())).thenReturn(Optional.empty());

        TenantUserPrincipal principal = new TenantUserPrincipal(
                userId, tenantId, "admin@acme.dev", "Admin", Set.of("PART:VIEW"), false, null
        );

        TenantContext.runAs(tenantId, () -> {
            var me = service.getMe(principal);
            assertThat(me.tenantSlug()).isEqualTo("acme");
            assertThat(me.usage().get("MAX_USERS")).isEqualTo(3L);

            Tenant updated = service.updateOrganization("Acme Robotics", "USD", "Asia/Colombo", "https://logo");
            assertThat(updated.getName()).isEqualTo("Acme Robotics");
            assertThat(updated.getBaseCurrency()).isEqualTo("USD");

            assertThatThrownBy(() -> service.updateOrganization("Acme Robotics", "EUR", "Asia/Colombo", null))
                    .isInstanceOf(BusinessRuleException.class)
                    .hasMessageContaining("locked");

            assertThatThrownBy(() -> service.updateOrganization(null, null, null, null, "SALON", true, TenantManagementService.BillDetails.UNCHANGED))
                    .isInstanceOf(BusinessRuleException.class)
                    .hasMessageContaining("Business type is locked");
            assertThat(tenant.getBusinessVertical()).isEqualTo("TRADE_SPAREPARTS");
        });
        verify(auditRecorder).record(any());
    }

    @Test
    void rolesApiTokensAndSettingsLifecycleWorksAndRecordsAudits() {
        TenantManagementService service = new TenantManagementService(
                tenantRepository, userAccountRepository, roleRepository, userRoleAssignmentRepository,
                apiTokenRepository, tenantSettingRepository, referenceSequenceService, entitlementFacade,
                dashboardService, auditRecorder, auditEventRepository, tabularExportPort, passwordEncoder, List.of(),
                emailQueue, rateLimiter
        );

        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        UUID tokenId = UUID.randomUUID();

        when(entitlementFacade.getEffectiveForCurrentTenant()).thenReturn(
                new EntitlementFacade.EffectiveEntitlements(
                        tenantId, "PRO", "Professional", "ACTIVE", null,
                        Map.of(
                                Feature.MANUFACTURING, new EntitlementFacade.EffectiveFeature("MANUFACTURING", Feature.FeatureType.BOOLEAN, true, null, "PLAN", null, null, ""),
                                Feature.PURCHASING, new EntitlementFacade.EffectiveFeature("PURCHASING", Feature.FeatureType.BOOLEAN, true, null, "PLAN", null, null, "")
                        )
                )
        );

        Role existingRole = new Role();
        existingRole.setId(roleId);
        existingRole.setName("Operator");
        existingRole.setSystemRole(false);
        existingRole.setPermissions(List.of("PART:VIEW"));

        Role sysRole = new Role();
        sysRole.setId(UUID.randomUUID());
        sysRole.setName("ADMIN");
        sysRole.setSystemRole(true);

        when(roleRepository.findByName("Operator")).thenReturn(Optional.of(existingRole));
        when(roleRepository.findByName("Buyer")).thenReturn(Optional.empty());
        when(roleRepository.save(any(Role.class))).thenAnswer(inv -> {
            Role r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        when(roleRepository.findById(roleId)).thenReturn(Optional.of(existingRole));
        when(roleRepository.findById(sysRole.getId())).thenReturn(Optional.of(sysRole));
        when(roleRepository.findAllByOrderByNameAsc()).thenReturn(List.of(sysRole, existingRole));

        ApiToken savedToken = new ApiToken();
        savedToken.setId(tokenId);
        savedToken.setTenantId(tenantId);
        savedToken.setUserId(userId);
        savedToken.setName("CI Token");
        savedToken.setTokenPrefix("ims_tok_1234");
        savedToken.setScopes("PART:VIEW");
        when(apiTokenRepository.save(any(ApiToken.class))).thenAnswer(inv -> {
            ApiToken t = inv.getArgument(0);
            if (t.getId() == null) t.setId(tokenId);
            return t;
        });
        when(apiTokenRepository.findByTenantIdAndId(tenantId, tokenId)).thenReturn(Optional.of(savedToken));
        when(apiTokenRepository.findByTenantIdOrderByCreatedAtDesc(tenantId, PageRequest.of(0, 10)))
                .thenReturn(new PageImpl<>(List.of(savedToken)));

        TenantSetting setting = new TenantSetting();
        setting.setId(UUID.randomUUID());
        setting.setSettingKey("LOCALE");
        setting.setSettingValue("en-US");
        setting.setValueType("STRING");
        when(tenantSettingRepository.findAllByOrderBySettingKeyAsc()).thenReturn(List.of(setting));
        when(tenantSettingRepository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        when(tenantSettingRepository.save(any(TenantSetting.class))).thenAnswer(inv -> inv.getArgument(0));

        UserAccount listedUser = new UserAccount();
        listedUser.setId(userId);
        listedUser.setTenantId(tenantId);
        listedUser.setEmail("op@acme.dev");
        listedUser.setFullName("Op User");
        listedUser.setStatus("ACTIVE");
        when(userAccountRepository.searchByTenantId(tenantId, null, PageRequest.of(0, 10)))
                .thenReturn(new PageImpl<>(List.of(listedUser)));
        UserRoleAssignment ura = new UserRoleAssignment();
        ura.setUserId(userId);
        ura.setRoleId(roleId);
        when(userRoleAssignmentRepository.findByUserId(userId)).thenReturn(List.of(ura));
        when(userAccountRepository.findByTenantIdAndId(tenantId, userId)).thenReturn(Optional.of(listedUser));

        TenantContext.runAs(tenantId, () -> {
            assertThat(service.listRoles()).hasSize(2);
            assertThat(service.getAvailablePermissionsForTenant()).contains("PART:VIEW");

            assertThatThrownBy(() -> service.createRole("Operator", "dup", List.of("PART:VIEW")))
                    .isInstanceOf(ConflictException.class);
            Role created = service.createRole("Buyer", "Purchasing", List.of("PART:VIEW", "INVALID:PERM"));
            assertThat(created.getName()).isEqualTo("Buyer");
            assertThat(created.getPermissions()).containsExactly("PART:VIEW");

            Role updated = service.updateRole(roleId, "Senior Operator", "Updated", List.of("PART:VIEW"));
            assertThat(updated.getName()).isEqualTo("Senior Operator");

            assertThatThrownBy(() -> service.deleteRole(sysRole.getId())).isInstanceOf(ValidationException.class);
            service.deleteRole(roleId);

            var tokenResp = service.createApiToken(userId, new TenantManagementService.CreateApiTokenCommand(
                    "CI Token", List.of("PART:VIEW"), Instant.now().plusSeconds(3600)
            ));
            assertThat(tokenResp.rawToken()).startsWith("ims_");
            assertThat(service.listApiTokens(PageRequest.of(0, 10)).getContent()).hasSize(1);
            service.revokeApiToken(tokenId);

            assertThat(service.listSettings()).hasSize(1);
            TenantSetting upserted = service.upsertSetting("DATE_FORMAT", "yyyy-MM-dd", "STRING");
            assertThat(upserted.getSettingValue()).isEqualTo("yyyy-MM-dd");

            assertThat(service.listUsers(null, PageRequest.of(0, 10)).getContent()).hasSize(1);
            assertThatThrownBy(() -> service.updateUserRoles(userId, userId, List.of(roleId)))
                    .isInstanceOf(ForbiddenException.class);
            verify(userRoleAssignmentRepository, never()).deleteByUserId(userId);
            var updatedUser = service.updateUserRoles(UUID.randomUUID(), userId, List.of(roleId));
            assertThat(updatedUser.id()).isEqualTo(userId);
        });

        verify(auditRecorder, atLeastOnce()).record(any());
    }
}
