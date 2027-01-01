package com.ims.identity.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ims.common.audit.AuditTrailQueryService;
import com.ims.common.sequence.ReferenceSequence;
import com.ims.config.security.TenantUserPrincipal;
import com.ims.identity.application.TenantManagementService;
import com.ims.identity.domain.model.ApiToken;
import com.ims.identity.domain.model.Role;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.TenantSetting;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.core.MethodParameter;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TenantSettingsControllerTest {

    @Mock
    private TenantManagementService managementService;

    @Mock
    private AuditTrailQueryService auditTrailQueryService;

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;
    private TenantUserPrincipal principal;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        principal = new TenantUserPrincipal(userId, tenantId, "admin@acme.dev", "Admin", Set.of("ADMIN:VIEW"), false, null);

        TenantSettingsController controller = new TenantSettingsController(managementService, auditTrailQueryService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new HandlerMethodArgumentResolver() {
                    @Override
                    public boolean supportsParameter(MethodParameter parameter) {
                        return TenantUserPrincipal.class.isAssignableFrom(parameter.getParameterType());
                    }

                    @Override
                    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                                  NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
                        return principal;
                    }
                })
                .build();
    }

    @Test
    void exercisesAllTenantSettingsAndAuditEndpoints() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        UUID tokenId = UUID.randomUUID();
        UUID auditId = UUID.randomUUID();

        when(managementService.getMe(principal)).thenReturn(null);
        Tenant tenant = new Tenant();
        tenant.setId(principal.tenantId());
        tenant.setName("Acme Corp");
        when(managementService.updateOrganization(any(), any(), any(), any())).thenReturn(tenant);

        TenantManagementService.UserWithRolesView userView = new TenantManagementService.UserWithRolesView(
                userId, "user@acme.dev", "User", "ACTIVE", Instant.now(), Instant.now(), List.of()
        );
        when(managementService.listUsers(any(), any())).thenReturn(new PageImpl<>(List.of(userView), PageRequest.of(0, 25), 1));
        when(managementService.inviteUser(any())).thenReturn(
                new TenantManagementService.InviteUserResult(userView)
        );
        when(managementService.updateUserRoles(eq(principal.userId()), eq(userId), any())).thenReturn(userView);

        Role role = new Role();
        role.setId(roleId);
        role.setName("Buyer");
        when(managementService.listRoles()).thenReturn(List.of(role));
        when(managementService.getAvailablePermissionsForTenant()).thenReturn(List.of("PART:VIEW"));
        when(managementService.createRole(any(), any(), any())).thenReturn(role);
        when(managementService.updateRole(eq(roleId), any(), any(), any())).thenReturn(role);

        ApiToken apiToken = new ApiToken();
        apiToken.setId(tokenId);
        apiToken.setName("CI");
        when(managementService.listApiTokens(any())).thenReturn(new PageImpl<>(List.of(apiToken), PageRequest.of(0, 25), 1));
        when(managementService.createApiToken(eq(principal.userId()), any())).thenReturn(
                new TenantManagementService.CreatedApiTokenResponse(tokenId, "CI", "ims_tok_", "ims_tok_secret", List.of("PART:VIEW"), null, Instant.now())
        );

        TenantSetting setting = new TenantSetting();
        setting.setSettingKey("THEME");
        setting.setSettingValue("dark");
        when(managementService.listSettings()).thenReturn(List.of(setting));
        when(managementService.upsertSetting("THEME", "light", "STRING")).thenReturn(setting);

        ReferenceSequence seq = new ReferenceSequence();
        seq.setSequenceKey("PO");
        seq.setPrefix("PO-");
        when(managementService.listReferenceSequences()).thenReturn(List.of(seq));
        when(managementService.updateReferenceSequence("PO", "PO-", 5, 100L)).thenReturn(seq);

        when(auditTrailQueryService.query(any())).thenReturn(new AuditTrailQueryService.CursorPage<>(List.of(), null, false, 25));
        when(auditTrailQueryService.getDetail(auditId)).thenReturn(null);
        when(auditTrailQueryService.exportCsv(any())).thenReturn("id,action\n1,CREATE\n".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(get("/api/v1/me")).andExpect(status().isOk());
        verify(managementService).getMe(principal);
        mockMvc.perform(patch("/api/v1/settings/organization").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Acme Corp\",\"baseCurrency\":\"USD\",\"timezone\":\"UTC\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/settings/users")).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/settings/users/invite").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invite@acme.dev\",\"fullName\":\"Invite\",\"roleIds\":[]}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/settings/users/{id}/resend-invite", userId)).andExpect(status().isNoContent());
        verify(managementService).resendInvite(userId);
        mockMvc.perform(put("/api/v1/settings/users/{id}/roles", userId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleIds\":[]}"))
                .andExpect(status().isOk());
        verify(managementService).updateUserRoles(principal.userId(), userId, List.of());
        mockMvc.perform(get("/api/v1/settings/roles")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/settings/permissions")).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/settings/roles").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Buyer\",\"description\":\"Buy\",\"permissions\":[\"PART:VIEW\"]}"))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/v1/settings/roles/{id}", roleId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Buyer\",\"description\":\"Buy\",\"permissions\":[\"PART:VIEW\"]}"))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/settings/roles/{id}", roleId)).andExpect(status().isNoContent());
        verify(managementService).deleteRole(roleId);

        mockMvc.perform(get("/api/v1/settings/api-tokens")).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/settings/api-tokens").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TenantSettingsController.ApiTokenCreateDto("CI", List.of("PART:VIEW"), null))))
                .andExpect(status().isCreated());
        mockMvc.perform(delete("/api/v1/settings/api-tokens/{id}", tokenId)).andExpect(status().isNoContent());
        verify(managementService).revokeApiToken(tokenId);

        mockMvc.perform(get("/api/v1/settings/kv")).andExpect(status().isOk());
        mockMvc.perform(put("/api/v1/settings/kv").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"settingKey\":\"THEME\",\"settingValue\":\"light\",\"valueType\":\"STRING\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/settings/sequences")).andExpect(status().isOk());
        mockMvc.perform(put("/api/v1/settings/sequences/PO").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"prefix\":\"PO-\",\"padding\":5,\"nextValue\":100}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/settings/audit-events/query")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/settings/audit-events/{id}", auditId)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/settings/audit-events/export").param("category", "IDENTITY"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"audit-events.csv\""))
                .andExpect(content().contentType("text/csv"));
    }
}
