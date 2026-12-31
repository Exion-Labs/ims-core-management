package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.maintenance.MaintenanceState;
import com.ims.common.maintenance.MaintenanceWindowRepository;
import com.ims.common.outbox.OutboxDispatcher;
import com.ims.common.outbox.OutboxEventRepository;
import com.ims.common.outbox.OutboxWriter;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantProvisioningPort;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class MaintenanceModeIntegrationTest {

    private static final String BASE = "/api/platform/v1/maintenance";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort provisioning;
    @Autowired MaintenanceWindowRepository windows;
    @Autowired MaintenanceState state;
    @Autowired OutboxDispatcher outboxDispatcher;
    @Autowired OutboxWriter outboxWriter;
    @Autowired OutboxEventRepository outboxEvents;
    @Autowired TransactionTemplate transaction;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private String platformToken;
    private TenantProvisioningPort.AuthTokensResponse customer;
    private TenantProvisioningPort.AuthTokensResponse tester;

    @BeforeEach
    void setUp() throws Exception {
        customer = register("cust");
        tester = register("test");
        JsonNode login = read(mockMvc.perform(post("/api/platform/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("email", "platform@ims.dev", "password", "Password123!"))))
                .andExpect(status().isOk()));
        platformToken = login.get("accessToken").asText();
    }

    @AfterEach
    void clear() {
        windows.deleteAll();
        state.refresh();
    }

    @Test
    void scheduledWindowOnlyAnnounces() throws Exception {
        Instant past = Instant.now().minus(1, ChronoUnit.MINUTES);
        // The planned start has passed, but only the operator can lock the system.
        schedule(past, Instant.now().plus(30, ChronoUnit.MINUTES), false);

        tenant(get("/api/v1/me"), customer).andExpect(status().isOk());
        tenant(createCategory("During announcement"), customer).andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/system/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phase").value("ANNOUNCED"))
                .andExpect(jsonPath("$.testTenantId").doesNotExist());
    }

    @Test
    void activeMaintenanceLocksTenantsExceptTheTestTenant() throws Exception {
        JsonNode overview = schedule(Instant.now(), Instant.now().plus(30, ChronoUnit.MINUTES), true);
        assertThat(overview.at("/current/status").asText()).isEqualTo("ACTIVE");

        tenant(get("/api/v1/me"), customer)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("MAINTENANCE_MODE"))
                .andExpect(header().exists("Retry-After"));
        tenant(createCategory("Blocked"), customer).andExpect(status().isServiceUnavailable());
        mockMvc.perform(post("/api/v1/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("email", "nobody@example.com"))))
                .andExpect(status().isServiceUnavailable());

        tenant(get("/api/v1/me"), tester).andExpect(status().isOk());
        tenant(createCategory("Verification"), tester).andExpect(status().isCreated());

        // Sessions survive: refresh and sign-in stay available.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("refreshToken", customer.refreshToken()))))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/system/status"))
                .andExpect(jsonPath("$.phase").value("ACTIVE"));
        assertThat(state.writesInProgress()).isZero();
    }

    @Test
    void rejectedWriteCanBeRepeatedWithTheSameIdempotencyKeyAfterMaintenance() throws Exception {
        String key = UUID.randomUUID().toString();
        JsonNode overview = schedule(Instant.now(), Instant.now().plus(30, ChronoUnit.MINUTES), true);
        tenant(createCategory("Retried").header("Idempotency-Key", key), customer)
                .andExpect(status().isServiceUnavailable());

        platform(post(BASE + "/" + overview.at("/current/id").asText() + "/end"),
                Map.of("version", overview.at("/current/version").asLong()))
                .andExpect(status().isOk());

        tenant(createCategory("Retried").header("Idempotency-Key", key), customer)
                .andExpect(status().isCreated());
    }

    @Test
    void outboxIsPausedWhileMaintenanceIsActive() throws Exception {
        JsonNode overview = schedule(Instant.now(), Instant.now().plus(30, ChronoUnit.MINUTES), true);
        UUID eventId = transaction.execute(tx -> TenantContext.callUncheckedAs(customer.tenantId(),
                () -> outboxWriter.enqueue("maintenance.test", "Test", UUID.randomUUID(), Map.of()).getId()));

        outboxDispatcher.pollAndDispatch();
        assertThat(outboxEvents.findById(eventId).orElseThrow().getStatus()).isEqualTo("PENDING");

        platform(post(BASE + "/" + overview.at("/current/id").asText() + "/end"),
                Map.of("version", overview.at("/current/version").asLong()))
                .andExpect(status().isOk());
        outboxDispatcher.pollAndDispatch();
        assertThat(outboxEvents.findById(eventId).orElseThrow().getStatus()).isEqualTo("PUBLISHED");
    }

    @Test
    void operatorActionsAreValidated() throws Exception {
        Instant start = Instant.now().plus(1, ChronoUnit.DAYS);
        JsonNode overview = schedule(start, start.plus(30, ChronoUnit.MINUTES), false);
        String id = overview.at("/current/id").asText();
        long version = overview.at("/current/version").asLong();

        platform(post(BASE), body(start, start.plus(1, ChronoUnit.HOURS), false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MAINTENANCE_WINDOW_OPEN"));
        platform(post(BASE + "/" + id + "/start"), Map.of("version", version + 5))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MAINTENANCE_WINDOW_CHANGED"));
        platform(post(BASE + "/" + id + "/end"), Map.of("version", version))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MAINTENANCE_WINDOW_STATUS"));
        Map<String, Object> update = body(start, start.minus(1, ChronoUnit.MINUTES), false);
        update.put("version", version);
        platform(patch(BASE + "/" + id), update).andExpect(status().isBadRequest());
        platform(post(BASE + "/" + id + "/cancel"), Map.of("version", version))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current").doesNotExist())
                .andExpect(jsonPath("$.history[0].status").value("CANCELED"));
    }

    @Test
    void tenantTokensCannotOperateMaintenance() throws Exception {
        tenant(get(BASE), customer).andExpect(status().isUnauthorized());
    }

    private TenantProvisioningPort.AuthTokensResponse register(String prefix) {
        String suffix = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        return provisioning.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Maintenance " + suffix, suffix, suffix + "@example.com", "Owner",
                "Password123!", "USD", "UTC", "ENTERPRISE"), true);
    }

    private JsonNode schedule(Instant start, Instant end, boolean startNow) throws Exception {
        return read(platform(post(BASE), body(start, end, startNow)).andExpect(status().isCreated()));
    }

    private Map<String, Object> body(Instant start, Instant end, boolean startNow) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", "Installing an update.");
        body.put("announceFrom", start.minus(1, ChronoUnit.DAYS).toString());
        body.put("plannedStartAt", start.toString());
        body.put("plannedEndAt", end.toString());
        body.put("testTenantId", tester.tenantId().toString());
        body.put("startNow", startNow);
        return body;
    }

    private MockHttpServletRequestBuilder createCategory(String name) throws Exception {
        return post("/api/v1/part-categories")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("name", name)));
    }

    private ResultActions tenant(
            MockHttpServletRequestBuilder request, TenantProvisioningPort.AuthTokensResponse session) throws Exception {
        return mockMvc.perform(request
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken())
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret));
    }

    private ResultActions platform(MockHttpServletRequestBuilder request, Object body) throws Exception {
        return mockMvc.perform(request
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + platformToken)
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(body)));
    }

    private JsonNode read(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }
}
