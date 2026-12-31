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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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

    @Test
    void aWalkInSalesOrderIsHandedOverOnlyWhenItIsPaid() throws Exception {
        JsonNode created = call(post("/api/v1/sales-orders"), Map.of("guestName", " Sanduni ", "guestPhone", "077-555-0142",
                "paymentTerms", "NET_30"), 201);
        String order = "/api/v1/sales-orders/" + id(created);
        assertThat(created.get("guestName").asText()).isEqualTo("Sanduni");
        assertThat(created.get("paymentTerms").asText()).isEqualTo("DUE_ON_RECEIPT");
        assertThat(code(call(patch(order + "/payment-terms"), Map.of("paymentTerms", "NET_30"), 422)))
                .isEqualTo("WALK_IN_TERMS");

        UUID goods = id(call(post(order + "/lines"), Map.of("partId", shampoo, "quantity", 2, "salePrice", 2200), 201)
                .get("lines").get(0));
        call(post(order + "/lines"), Map.of("partId", haircut, "quantity", 1, "salePrice", 3500), 201);
        call(post(order + "/issue"), null, 200);
        assertThat(code(call(post(order + "/deliver-services"), null, 422))).isEqualTo("WALK_IN_MUST_PAY_IN_FULL");
        assertThat(code(pay(order, "AUTO_CREDIT", 7900, 422))).isEqualTo("WALK_IN_PAYMENT_METHOD");
        pay(order, "CASH", 7900, 201);
        call(post(order + "/deliver-services"), null, 200);

        // A higher price after the payment leaves a difference, which is due before the next delivery.
        call(put(order + "/lines/" + goods), Map.of("quantity", 2, "salePrice", 2500), 200);
        UUID shipment = allocate(order, goods, 2);
        String complete = order + "/shipments/" + shipment + "/complete";
        assertThat(code(call(post(complete), null, 422))).isEqualTo("WALK_IN_MUST_PAY_IN_FULL");
        pay(order, "CARD", 600, 201);
        JsonNode shipped = call(post(complete), null, 200);
        assertThat(shipped.get("status").asText()).isEqualTo("SHIPPED");

        // Correcting a payment after the delivery shows the order as unpaid.
        JsonNode corrected = call(post(order + "/payments/" + shipped.get("payments").get(1).get("id").asText() + "/void"),
                Map.of("reason", "Wrong amount"), 200);
        assertThat(corrected.get("balanceDue").decimalValue()).isEqualByComparingTo("600");
    }

    @Test
    void aSalesOrderNamesEitherACustomerOrAGuest() throws Exception {
        UUID customer = id(call(post("/api/v1/companies"), Map.of("name", "Nadeesha", "customer", true), 201));
        String orders = "/api/v1/sales-orders";
        call(post(orders), Map.of(), 400);
        call(post(orders), Map.of("guestName", "  ", "guestPhone", "077"), 400);
        call(post(orders), Map.of("customerId", customer, "guestName", "Sanduni"), 400);
        assertThat(call(post(orders), Map.of("customerId", customer), 201).get("guestName").isNull()).isTrue();

        JsonNode first = call(post(orders), Map.of("guestName", "Sanduni", "guestPhone", "077-111"), 201);
        JsonNode second = call(post(orders), Map.of("guestName", "Kasun", "guestPhone", "077-222"), 201);
        assertThat(first.get("customerId")).isEqualTo(second.get("customerId"));
        call(post(orders), Map.of("customerId", first.get("customerId").asText()), 400);
        assertThat(call(get(orders + "?q=kasun"), null, 200).get("content")).hasSize(1);
        assertThat(call(get(orders + "?q=077-111"), null, 200).get("content").get(0).get("id")).isEqualTo(first.get("id"));
        assertThat(send(get(orders + "/" + id(second) + "/document"), null).getContentAsString())
                .contains("Kasun").doesNotContain("Walk-in Customer");
    }

    @Test
    void aGuestCanBeSavedAsACustomerWithTheOrder() throws Exception {
        String orders = "/api/v1/sales-orders";
        Map<String, Object> request = Map.of("guestName", "Ruwan", "guestPhone", "077-333", "saveAsCustomer", true);
        call(post(orders), Map.of("guestName", "Amal", "saveAsCustomer", true, "discountType", "BAD", "discountValue", 1), 400);
        JsonNode order = call(post(orders), request, 201);
        assertThat(order.get("customerName").asText()).isEqualTo("Ruwan");
        assertThat(order.get("guestName").isNull()).isTrue();
        assertThat(call(get("/api/v1/companies?customer=true"), null, 200).get("content")).hasSize(1);
    }

    @Test
    void theSwitchControlsNewOrdersAndDoesNotNeedAppointments() throws Exception {
        String orders = "/api/v1/sales-orders";
        setFeature("APPOINTMENTS", false);
        String open = orders + "/" + id(call(post(orders), Map.of("guestName", "Sanduni"), 201));
        setFeature("WALK_IN", false);
        call(post(orders), Map.of("guestName", "Kasun"), 403);

        call(post(open + "/lines"), Map.of("partId", haircut, "quantity", 1, "salePrice", 3500), 201);
        call(post(open + "/issue"), null, 200);
        pay(open, "CASH", 3500, 201);
        assertThat(call(post(open + "/deliver-services"), null, 200).get("status").asText()).isEqualTo("SHIPPED");
    }

    @Test
    void aReturnBelongsToTheOrderOfTheGuest() throws Exception {
        JsonNode first = shippedGuestOrder("Sanduni");
        JsonNode second = shippedGuestOrder("Kasun");
        String shared = first.get("customerId").asText();
        String returns = "/api/v1/return-orders";
        assertThat(code(call(post(returns), Map.of("customerId", shared), 422))).isEqualTo("WALK_IN_RETURN_ORDER_REQUIRED");

        JsonNode rma = call(post(returns), Map.of("customerId", shared, "salesOrderId", id(first)), 201);
        assertThat(rma.get("guestName").asText()).isEqualTo("Sanduni");
        String path = returns + "/" + id(rma);
        assertThat(code(call(post(path + "/lines"), Map.of("partId", shampoo, "quantity", 1,
                "salesOrderLineItemId", id(second.get("lines").get(0))), 422))).isEqualTo("WALK_IN_RETURN_LINE");
        call(post(path + "/lines"), Map.of("partId", shampoo, "quantity", 1,
                "salesOrderLineItemId", id(first.get("lines").get(0))), 201);
        call(post(path + "/replacement-order"), Map.of("existingSalesOrderId", id(second)), 422);
        UUID replacement = UUID.fromString(call(post(path + "/replacement-order"), Map.of(), 201)
                .get("replacementSalesOrderId").asText());
        JsonNode order = call(get("/api/v1/sales-orders/" + replacement), null, 200);
        assertThat(order.get("guestName").asText()).isEqualTo("Sanduni");
        assertThat(order.get("guestPhone").asText()).isEqualTo("077-111");
    }

    private JsonNode shippedGuestOrder(String name) throws Exception {
        String order = "/api/v1/sales-orders/" + id(call(post("/api/v1/sales-orders"),
                Map.of("guestName", name, "guestPhone", "077-111"), 201));
        UUID line = id(call(post(order + "/lines"), Map.of("partId", shampoo, "quantity", 1, "salePrice", 2200), 201)
                .get("lines").get(0));
        call(post(order + "/issue"), null, 200);
        pay(order, "CASH", 2200, 201);
        return call(post(order + "/shipments/" + allocate(order, line, 1) + "/complete"), null, 200);
    }

    private UUID allocate(String order, UUID line, int quantity) throws Exception {
        UUID shipment = id(call(post(order + "/shipments"), Map.of(), 201));
        UUID stock = id(call(get("/api/v1/stock-items?partId=" + shampoo + "&locationId=" + shelf), null, 200).get("content").get(0));
        call(post(order + "/allocate"),
                Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", stock, "quantity", quantity), 201);
        return shipment;
    }

    private JsonNode pay(String order, String method, int amount, int expectedStatus) throws Exception {
        return call(post(order + "/payments"), Map.of("paymentMethod", method, "amount", amount), expectedStatus);
    }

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
