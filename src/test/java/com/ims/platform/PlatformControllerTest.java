package com.ims.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.audit.AuditTrailQueryService;
import com.ims.common.outbox.OutboxEvent;
import com.ims.config.security.JwtTokenService;
import com.ims.entitlement.spi.EntitlementAdminPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlatformControllerTest {

    @Mock
    private PlatformService platformService;

    @Mock
    private PlatformAuditQueryService platformAuditQueryService;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private UsernamePasswordAuthenticationToken auth;

    @BeforeEach
    void setUp() {
        PlatformController controller = new PlatformController(platformService, platformAuditQueryService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        auth = new UsernamePasswordAuthenticationToken(
                new JwtTokenService.PlatformUserPrincipal(UUID.randomUUID(), "ops@ims.dev", "Ops", "PLATFORM_ADMIN"),
                null,
                List.of()
        );
    }

    @Test
    void exercisesAllPlatformControllerEndpoints() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID auditId = UUID.randomUUID();

        PlatformService.TenantSummaryView tenantSummary = new PlatformService.TenantSummaryView(
                tenantId, "Acme", "acme", "ACTIVE", "USD", "PRO", "Professional", 5L, Instant.now()
        );

        when(platformService.login("ops@ims.dev", "secret")).thenReturn(
                new PlatformService.PlatformLoginResponse("tok",
                        new PlatformService.PlatformUserView(UUID.randomUUID(), "ops@ims.dev", "Ops", "PLATFORM_ADMIN", true))
        );
        when(platformService.listTenants(any(), any())).thenReturn(new PageImpl<>(List.of(tenantSummary), PageRequest.of(0, 25), 1));
        when(platformService.createTenant(any(), any())).thenReturn(tenantSummary);
        when(platformService.updateTenantStatus(any(), eq(tenantId), eq("SUSPENDED"))).thenReturn(tenantSummary);
        when(platformService.changeTenantPlan(any(), eq(tenantId), eq("ENTERPRISE"))).thenReturn(tenantSummary);
        when(platformService.listPlans()).thenReturn(List.of(
                new EntitlementAdminPort.PlanView(planId, "PRO", "Professional", "Desc", List.of())
        ));
        when(platformService.updatePlanFeature(any(), eq(planId), eq("WEBHOOKS"), eq(true), eq(10L)))
                .thenReturn(new EntitlementAdminPort.PlanView(planId, "PRO", "Professional", "Desc", List.of()));

        TenantUsageSnapshot snapshot = new TenantUsageSnapshot();
        snapshot.setTenantId(tenantId);
        snapshot.setSnapshotDate(LocalDate.now());
        when(platformService.captureUsageSnapshot(any(), eq(tenantId))).thenReturn(snapshot);
        when(platformService.listUsageSnapshots(eq(tenantId), any())).thenReturn(new PageImpl<>(List.of(snapshot), PageRequest.of(0, 25), 1));

        when(platformService.startSupportSession(any(), eq(tenantId), eq("Debug")))
                .thenReturn(new PlatformService.SupportSessionResponse(
                        UUID.randomUUID(), tenantId, "acme", "sup-tok", Instant.now().plusSeconds(900), "Debug"
                ));

        OutboxEvent event = new OutboxEvent();
        event.setId(eventId);
        event.setEventType("PART_CREATED");
        when(platformService.listDeadLetterOutbox(any())).thenReturn(new PageImpl<>(List.of(event), PageRequest.of(0, 25), 1));
        when(platformService.retryOutboxEvent(any(), eq(eventId))).thenReturn(event);

        when(platformAuditQueryService.query(any())).thenReturn(
                new AuditTrailQueryService.CursorPage<>(List.of(), null, false, 25)
        );
        when(platformAuditQueryService.getDetail(auditId)).thenReturn(null);

        mockMvc.perform(post("/api/platform/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"ops@ims.dev\",\"password\":\"secret\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("tok"));

        mockMvc.perform(get("/api/platform/v1/tenants").param("q", "acme"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].slug").value("acme"));

        mockMvc.perform(post("/api/platform/v1/tenants")
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new PlatformController.CreateTenantPayload(
                                "Acme", "acme", "admin@acme.dev", "Admin", "Password123!", "USD", "UTC", "PRO"
                        ))))
                .andExpect(status().isCreated());

        mockMvc.perform(patch("/api/platform/v1/tenants/{id}/status", tenantId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SUSPENDED\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/platform/v1/tenants/{id}/plan", tenantId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planCode\":\"ENTERPRISE\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/platform/v1/tenants/{id}/features/WEBHOOKS", tenantId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"limitValue\":10,\"reason\":\"VIP\"}"))
                .andExpect(status().isNoContent());
        verify(platformService).setFeatureOverride(any(), eq(tenantId), eq("WEBHOOKS"), eq(true), eq(10L), eq("VIP"));

        mockMvc.perform(get("/api/platform/v1/plans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("PRO"));

        mockMvc.perform(put("/api/platform/v1/plans/{id}/features/WEBHOOKS", planId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"limitValue\":10}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/platform/v1/tenants/{id}/usage-snapshots", tenantId).principal(auth))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/platform/v1/tenants/{id}/usage-snapshots", tenantId))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/platform/v1/tenants/{id}/support-sessions", tenantId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Debug\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.impersonationToken").value("sup-tok"));

        mockMvc.perform(get("/api/platform/v1/outbox"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/platform/v1/outbox/{id}/retry", eventId).principal(auth))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/platform/v1/audit-logs/query"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/platform/v1/audit-logs/{id}", auditId))
                .andExpect(status().isOk());
        verify(platformAuditQueryService).getDetail(auditId);
    }
}
