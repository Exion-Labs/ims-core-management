package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.config.security.TenantAuthAndContextFilter;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Story 12, Phase 2: an appointment holds a list of booked services. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AppointmentServicesIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired JdbcTemplate jdbcTemplate;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private UUID customer;
    private UUID haircut;
    private UUID facial;

    @BeforeEach
    void setUp() throws Exception {
        registerTenant();
        customer = id(call(post("/api/v1/companies"), Map.of("name", "Nadeesha", "customer", true), 201));
        haircut = createService("HC-001", "Haircut", 45, 10, 3500);
        facial = createService("FC-001", "Facial", 60, 0, 6000);
    }

    @Test
    void twoServicesGiveGeneratedTitleTotalDurationAndSnapshots() throws Exception {
        JsonNode apt = book(List.of(Map.of("partId", haircut), Map.of("partId", facial, "unitPrice", 5500)), 201);

        assertThat(apt.get("serviceTitle").asText()).isEqualTo("Haircut + Facial");
        assertThat(apt.get("durationMins").asInt()).isEqualTo(115);
        assertThat(apt.get("services")).hasSize(2);
        assertThat(apt.get("services").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("3500");
        assertThat(apt.get("services").get(1).get("unitPrice").decimalValue()).isEqualByComparingTo("5500");

        JsonNode listed = call(get("/api/v1/appointments?q=facial"), null, 200).get("content").get(0);
        assertThat(listed.get("services").findValuesAsText("serviceName")).containsExactly("Haircut", "Facial");

        call(put("/api/v1/parts/" + facial), Map.of("metadata", Map.of("sellingPrice", 50, "currency", "USD")), 200);
        assertThat(book(List.of(Map.of("partId", facial)), 201).get("services").get(0).get("unitPrice").isNull()).isTrue();
    }

    @Test
    void goodsInactiveAndUnsalableItemsAreRejected() throws Exception {
        UUID shampoo = id(call(post("/api/v1/parts"), Map.of("ipn", "SH-001", "name", "Shampoo", "salable", true), 201));
        UUID internal = id(call(post("/api/v1/parts"),
                Map.of("ipn", "IN-001", "name", "Internal", "itemType", "SERVICE", "salable", false), 201));

        book(List.of(Map.of("partId", shampoo)), 422);
        book(List.of(Map.of("partId", internal)), 422);
        call(put("/api/v1/parts/" + facial), Map.of("active", false), 200);
        book(List.of(Map.of("partId", facial)), 422);
        book(List.of(Map.of("partId", UUID.randomUUID())), 404);
        book(List.of(Map.of("partId", haircut, "unitPrice", -1)), 400);
        book(List.of(), 400);

        JsonNode apt = book(List.of(Map.of("partId", haircut)), 201);
        call(patch("/api/v1/appointments/" + id(apt)), Map.of("services", List.of(Map.of("partId", shampoo))), 422);
    }

    @Test
    void catalogChangesDoNotAlterAnExistingBooking() throws Exception {
        UUID apt = id(book(List.of(Map.of("partId", haircut)), 201));
        call(put("/api/v1/parts/" + haircut), Map.of("name", "Deluxe Cut", "active", false,
                "serviceDurationMins", 90, "metadata", Map.of("sellingPrice", 9999)), 200);

        // Adding a facial keeps the booked haircut, although it is now inactive and repriced.
        JsonNode updated = call(patch("/api/v1/appointments/" + apt),
                Map.of("services", List.of(Map.of("partId", haircut), Map.of("partId", facial))), 200);
        assertThat(updated.get("serviceTitle").asText()).isEqualTo("Haircut + Facial");
        assertThat(updated.get("durationMins").asInt()).isEqualTo(115);
        assertThat(updated.get("services").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("3500");
    }

    @Test
    void updateKeepsReplacesOrClearsTheList() throws Exception {
        UUID apt = id(book(List.of(Map.of("partId", haircut), Map.of("partId", facial)), 201));
        String path = "/api/v1/appointments/" + apt;

        JsonNode kept = call(patch(path), Map.of("notes", "Allergic to dye", "durationMins", 150), 200);
        assertThat(kept.get("services")).hasSize(2);
        assertThat(kept.get("durationMins").asInt()).isEqualTo(150);
        call(patch(path), Map.of("serviceTitle", "Something else"), 400);

        JsonNode replaced = call(patch(path), Map.of("services", List.of(Map.of("partId", facial))), 200);
        assertThat(replaced.get("serviceTitle").asText()).isEqualTo("Facial");
        assertThat(replaced.get("durationMins").asInt()).isEqualTo(60);
        assertThat(replaced.get("services")).hasSize(1);

        call(patch(path), Map.of("services", List.of()), 400);
        JsonNode cleared = call(patch(path), Map.of("services", List.of(), "serviceTitle", "Consultation"), 200);
        assertThat(cleared.get("services")).isEmpty();
        assertThat(cleared.get("serviceTitle").asText()).isEqualTo("Consultation");
    }

    @Test
    void freeTextAppointmentsStillWorkAndABookedServiceCannotBeDeleted() throws Exception {
        Map<String, Object> body = body(null);
        body.put("serviceTitle", "Equipment inspection");
        JsonNode apt = call(post("/api/v1/appointments"), body, 201);
        assertThat(apt.get("durationMins").asInt()).isEqualTo(60);
        assertThat(apt.get("services")).isEmpty();

        JsonNode booked = book(List.of(Map.of("partId", haircut)), 201);
        call(delete("/api/v1/parts/" + haircut), null, 409);
        assertThat(call(patch("/api/v1/appointments/" + id(booked) + "/status"), Map.of("status", "COMPLETED"), 200)
                .get("services")).hasSize(1);
    }

    @Test
    void servicesAreIsolatedBetweenTenants() throws Exception {
        UUID apt = id(book(List.of(Map.of("partId", haircut)), 201));
        UUID foreignService = haircut;

        registerTenant();
        customer = id(call(post("/api/v1/companies"), Map.of("name", "Other", "customer", true), 201));
        call(get("/api/v1/appointments/" + apt), null, 404);
        book(List.of(Map.of("partId", foreignService)), 404);
    }

    @Test
    void sampleSalonIsSeededWithBookedServices() {
        assertThat(jdbcTemplate.queryForObject("""
                select count(*) from appointment_services s
                join tenants t on t.id = s.tenant_id
                where t.slug = 'luxe-salon' and s.unit_price > 0
                """, Integer.class)).isGreaterThanOrEqualTo(8);
    }

    private void registerTenant() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Salon " + suffix, "salon-" + suffix, "salon-" + suffix + "@example.com", "Owner",
                "Password123!", "LKR", "UTC", "ENTERPRISE", "SALON"), true);
    }

    private UUID createService(String ipn, String name, int duration, int buffer, int price) throws Exception {
        return id(call(post("/api/v1/parts"), Map.of("ipn", ipn, "name", name, "itemType", "SERVICE", "salable", true,
                "serviceDurationMins", duration, "serviceBufferMins", buffer,
                "metadata", Map.of("sellingPrice", price)), 201));
    }

    private Map<String, Object> body(List<Map<String, Object>> services) {
        Map<String, Object> body = new HashMap<>();
        body.put("customerId", customer);
        body.put("scheduledAt", "2027-01-05T04:30:00Z");
        body.put("services", services);
        return body;
    }

    private JsonNode book(List<Map<String, Object>> services, int expectedStatus) throws Exception {
        return call(post("/api/v1/appointments"), body(services), expectedStatus);
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asText());
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        var response = mockMvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
        return response.getContentAsString().isBlank() ? null : objectMapper.readTree(response.getContentAsString());
    }
}
