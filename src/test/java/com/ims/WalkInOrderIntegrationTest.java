package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.entitlement.spi.EntitlementAdminPort;
import com.ims.identity.spi.TenantProvisioningPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Story 18: orders for people without a registered record, behind one switch. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class WalkInOrderIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired EntitlementAdminPort entitlementAdminPort;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private UUID haircut;
    private UUID shampoo;
    private UUID shelf;

    @BeforeEach
    void setUp() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Salon " + suffix, "salon-" + suffix, "salon-" + suffix + "@example.com", "Owner",
                "Password123!", "LKR", "UTC", "ENTERPRISE", "SALON"), true);
        haircut = id(call(post("/api/v1/parts"), Map.of("ipn", "HC-001", "name", "Haircut", "itemType", "SERVICE",
                "salable", true, "metadata", Map.of("sellingPrice", 3500)), 201));
        shampoo = id(call(post("/api/v1/parts"), Map.of("ipn", "SH-001", "name", "Shampoo",
                "salable", true, "purchaseable", true), 201));
        shelf = id(call(post("/api/v1/stock-locations"), Map.of("name", "Shelf"), 201));
        call(post("/api/v1/stock-items"),
                Map.of("partId", shampoo, "locationId", shelf, "quantity", 10, "status", "OK"), 201);
    }

    // PHASE2

    // PHASE3

    @Test
    void theSharedCustomerIsASystemRecord() throws Exception {
        String shared = checkOutGuest("Sanduni").get("customerId").asText();
        String company = "/api/v1/companies/" + shared;

        assertThat(call(get(company), null, 200).get("walkIn").asBoolean()).isTrue();
        assertThat(code(call(put(company), Map.of("name", "Renamed", "creditLimit", 500), 422)))
                .isEqualTo("WALK_IN_RECORD_PROTECTED");
        call(delete(company), null, 422);
        call(post(company + "/contacts"), Map.of("name", "Someone"), 422);
        assertThat(call(get("/api/v1/companies?customer=true"), null, 200).get("content")).hasSize(1);
        assertThat(call(get("/api/v1/companies?customer=true&walkIn=false"), null, 200).get("content")).isEmpty();

        assertThat(code(call(get("/api/v1/sales-orders/customer-statement/" + shared), null, 422)))
                .isEqualTo("WALK_IN_STATEMENT");
        assertThat(code(call(post("/api/v1/sales-orders/customer-receipts"),
                Map.of("customerId", shared, "amount", 100, "paymentMethod", "CASH"), 422))).isEqualTo("WALK_IN_RECEIPT");
        call(post("/api/v1/appointments"), Map.of("customerId", shared, "serviceTitle", "Haircut",
                "scheduledAt", "2027-01-05T04:30:00Z"), 400);
    }

    /** Bills a fully paid haircut to a walk-in guest and returns the order. */
    private JsonNode checkOutGuest(String name) throws Exception {
        UUID appointment = id(call(post("/api/v1/appointments"), Map.of("guestName", name, "guestPhone", "077-555-0142",
                "scheduledAt", "2027-01-05T04:30:00Z", "services", List.of(Map.of("partId", haircut))), 201));
        return call(post("/api/v1/appointments/" + appointment + "/checkout"), Map.of(
                "services", List.of(Map.of("partId", haircut, "quantity", 1, "unitPrice", 3500)),
                "payments", List.of(Map.of("method", "CASH", "amount", 3500))), 200).get("order");
    }

    private void setFeature(String feature, boolean enabled) {
        entitlementAdminPort.setFeatureOverride(tenant.tenantId(), feature, enabled, null, "test");
    }

    private static String code(JsonNode error) {
        return error.get("code").asText();
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asText());
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, Object body) throws Exception {
        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        MockHttpServletResponse response = send(request, body);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
        return response.getContentAsString().isBlank() ? null : objectMapper.readTree(response.getContentAsString());
    }
}
