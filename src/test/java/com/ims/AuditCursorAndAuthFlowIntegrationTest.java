package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.AuditTrailQueryService;
import com.ims.common.audit.IdentityAuditEntry;
import com.ims.common.audit.snapshot.IdentitySnapshots.TenantSettingSnapshot;
import com.ims.config.security.JwtTokenService;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.application.TenantManagementService;
import com.ims.identity.spi.TenantProvisioningPort;
import com.ims.platform.PlatformAuditQueryService;
import com.ims.platform.PlatformService;
import com.ims.platform.PlatformUser;
import com.ims.platform.PlatformUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.IllegalTransactionStateException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AuditCursorAndAuthFlowIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TenantProvisioningPort tenantProvisioningPort;

    @Autowired
    private TenantManagementService tenantManagementService;

    @Autowired
    private AuditRecorder auditRecorder;

    @Autowired
    private AuditTrailQueryService auditTrailQueryService;

    @Autowired
    private PlatformAuditQueryService platformAuditQueryService;

    @Autowired
    private PlatformService platformService;

    @Autowired
    private PlatformUserRepository platformUserRepository;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private String adminJwt;

    @BeforeEach
    void setupTenant() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Audit Corp " + suffix,
                "audit-" + suffix,
                "admin-" + suffix + "@auditcorp.test",
                "Audit Admin",
                "AuditPass123!",
                "USD",
                "UTC",
                "ENTERPRISE"
        ), true);
        adminJwt = tenant.accessToken();
    }

    @Test
    void recordWithoutActiveTransactionThrowsMandatoryException() {
        TenantSettingSnapshot snap = new TenantSettingSnapshot(UUID.randomUUID(), "k", "v", "STRING");
        assertThatThrownBy(() ->
                TenantContext.callUncheckedAs(tenant.tenantId(), () ->
                        auditRecorder.record(IdentityAuditEntry.upsertSetting(null, snap))
                )
        ).isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void unknownEmailLoginFailureRoutesToPlatformAuditLog() throws Exception {
        String bogusEmail = "nobody-" + UUID.randomUUID().toString().substring(0, 8) + "@unknown.test";
        mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Proxy-Secret", proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", bogusEmail,
                                "password", "Wrong123!"
                        ))))
                .andExpect(status().isUnauthorized());

        var page = platformAuditQueryService.query(new PlatformAuditQueryService.PlatformAuditQueryRequest(
                null, 20, "TENANT_LOGIN_UNKNOWN_USER", "REJECTED", null, null, null, null, null, bogusEmail
        ));
        assertThat(page.content()).isNotEmpty();
        assertThat(page.content().getFirst().reason()).isEqualTo("UNKNOWN_EMAIL");
    }

    @Test
    void cursorPaginationReturnsAllEntriesWithoutDuplicatesAndDetailShowsProperties() throws Exception {
        TenantContext.runAs(tenant.tenantId(), () -> {
            for (int i = 1; i <= 5; i++) {
                tenantManagementService.upsertSetting("audit.cursor.key", "val-" + i, "STRING");
            }
        });

        List<String> seenIds = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            MvcResult res = mockMvc.perform(post("/api/v1/settings/audit-events/query")
                            .header("X-Proxy-Secret", proxySecret)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "size", 2,
                                    "entityType", "TENANT_SETTING",
                                    "cursor", cursor != null ? cursor : ""
                            ))))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode root = objectMapper.readTree(res.getResponse().getContentAsString());
            for (JsonNode item : root.get("content")) {
                seenIds.add(item.get("id").asText());
            }
            boolean hasMore = root.get("hasMore").asBoolean();
            cursor = hasMore ? root.get("nextCursor").asText() : null;
            pages++;
        } while (cursor != null && pages < 10);

        Set<String> uniqueIds = new HashSet<>(seenIds);
        assertThat(seenIds.size()).isGreaterThanOrEqualTo(5);
        assertThat(uniqueIds).hasSameSizeAs(seenIds);

        mockMvc.perform(get("/api/v1/settings/audit-events/" + seenIds.getFirst())
                        .header("X-Proxy-Secret", proxySecret)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(seenIds.getFirst()))
                .andExpect(jsonPath("$.properties").isArray())
                .andExpect(jsonPath("$.changedFields").isArray());
    }

    @Test
    void invalidFilterOrMalformedCursorReturns400() throws Exception {
        mockMvc.perform(post("/api/v1/settings/audit-events/query")
                        .header("X-Proxy-Secret", proxySecret)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"BOGUS_OUTCOME\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/settings/audit-events/query")
                        .header("X-Proxy-Secret", proxySecret)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cursor\":\"not-valid-base64\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void supportSessionTokenStampsPlatformSupportActorAndSessionId() throws Exception {
        PlatformUser ops = platformUserRepository.findAll().stream().findFirst().orElseThrow();
        JwtTokenService.PlatformUserPrincipal operator =
                new JwtTokenService.PlatformUserPrincipal(ops.getId(), ops.getEmail(), ops.getFullName(), ops.getRole());
        var started = platformService.startSupportSession(operator, tenant.tenantId(), "Investigating ticket #42");

        // Support tokens are read-only (*:VIEW)
        mockMvc.perform(put("/api/v1/settings/kv")
                        .header("X-Proxy-Secret", proxySecret)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + started.impersonationToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"settingKey\":\"support.test\",\"settingValue\":\"enabled\",\"valueType\":\"STRING\"}"))
                .andExpect(status().isForbidden());

        // Read/export endpoint under ADMIN:VIEW succeeds and stamps PLATFORM_SUPPORT + supportSessionId
        mockMvc.perform(get("/api/v1/settings/audit-events/export")
                        .header("X-Proxy-Secret", proxySecret)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + started.impersonationToken()))
                .andExpect(status().isOk());

        TenantContext.runAs(tenant.tenantId(), () -> {
            var page = auditTrailQueryService.query(new AuditTrailQueryService.AuditQueryRequest(
                    null, 10, null, "DATA_EXPORT", null, "EXPORT", null, "PLATFORM_SUPPORT", null, null, null, null, null
            ));
            assertThat(page.content()).isNotEmpty();
            assertThat(page.content().getFirst().supportSessionId()).isEqualTo(started.sessionId());
            assertThat(page.content().getFirst().actorType()).isEqualTo("PLATFORM_SUPPORT");
        });
    }
}
