package com.ims.identity.application;

import com.ims.collaboration.spi.TabularExportPort;
import com.ims.common.audit.AuditEventRepository;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.config.security.TenantUserPrincipal;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.UserAccount;
import com.ims.identity.infrastructure.persistence.ApiTokenRepository;
import com.ims.identity.infrastructure.persistence.RoleRepository;
import com.ims.identity.infrastructure.persistence.TenantRepository;
import com.ims.identity.infrastructure.persistence.TenantSettingRepository;
import com.ims.identity.infrastructure.persistence.UserAccountRepository;
import com.ims.identity.infrastructure.persistence.UserRoleAssignmentRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TenantManagementServiceTest {

    @Mock private TenantRepository tenantRepository;
    @Mock private UserAccountRepository userAccountRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private UserRoleAssignmentRepository userRoleAssignmentRepository;
    @Mock private ApiTokenRepository apiTokenRepository;
    @Mock private TenantSettingRepository tenantSettingRepository;
    @Mock private ReferenceSequenceService referenceSequenceService;
    @Mock private EntitlementFacade entitlementFacade;
    @Mock private AuditRecorder auditRecorder;
    @Mock private AuditEventRepository auditEventRepository;
    @Mock private TabularExportPort tabularExportPort;
    @Mock private PasswordEncoder passwordEncoder;

    @Test
    void getMeAndUpdateOrganizationReturnTenantSummaryAndRecordAudit() {
        TenantManagementService service = new TenantManagementService(
                tenantRepository, userAccountRepository, roleRepository, userRoleAssignmentRepository,
                apiTokenRepository, tenantSettingRepository, referenceSequenceService, entitlementFacade,
                auditRecorder, auditEventRepository, tabularExportPort, passwordEncoder, List.of()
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

            Tenant updated = service.updateOrganization("Acme Robotics", "EUR", "Asia/Colombo", "https://logo");
            assertThat(updated.getName()).isEqualTo("Acme Robotics");
            assertThat(updated.getBaseCurrency()).isEqualTo("EUR");
        });
        verify(auditRecorder).record(any());
    }
}
