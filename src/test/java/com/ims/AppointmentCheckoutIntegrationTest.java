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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Story 12, Phase 3: checkout turns a visit into a paid, fulfilled bill in one transaction. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AppointmentCheckoutIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private UUID customer;
    private UUID haircut;
    private UUID shampoo;

    @BeforeEach
    void setUp() throws Exception {
        registerTenant();
        customer = id(call(post("/api/v1/companies"), Map.of("name", "Nadeesha", "customer", true), 201));
        haircut = id(call(post("/api/v1/parts"), Map.of("ipn", "HC-001", "name", "Haircut", "itemType", "SERVICE",
                "salable", true, "serviceDurationMins", 45, "metadata", Map.of("sellingPrice", 3500)), 201));
        shampoo = id(call(post("/api/v1/parts"), Map.of("ipn", "SH-001", "name", "Shampoo", "salable", true), 201));
        UUID shelf = id(call(post("/api/v1/stock-locations"), Map.of("name", "Shelf"), 201));
        // Two batches, so a bill for four units has to take from both.
        addStock(shelf, 3);
        addStock(shelf, 2);
    }

    @Test
    void visitWithServiceAndGoodsIsBilledPaidAndFulfilledInOneStep() throws Exception {
        UUID apt = bookClient();
        JsonNode result = checkout(apt, bill(4, 3200, "PERCENT", 10, pay("CASH", 5000), pay("CARD", 5800)), 200);

        JsonNode order = result.get("order");
        assertThat(order.get("status").asText()).isEqualTo("SHIPPED");
        assertThat(order.get("paymentStatus").asText()).isEqualTo("PAID");
        assertThat(order.get("totalAmount").decimalValue()).isEqualByComparingTo("10800");
        assertThat(order.get("payments")).hasSize(2);
        assertThat(order.get("shipments")).hasSize(1);

        JsonNode done = result.get("appointment");
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("billed").asBoolean()).isTrue();
        assertThat(done.get("salesOrderId").asText()).isEqualTo(order.get("id").asText());
        assertThat(availableShampoo()).isEqualTo(1);

        checkout(apt, bill(0, 3500, null, 0, pay("CASH", 3500)), 409);
        call(post("/api/v1/appointments/" + apt + "/reopen"), Map.of("reason", "Mistake"), 409);
    }

    @Test
    void failedCheckoutLeavesNothingBehind() throws Exception {
        UUID apt = bookClient();
        JsonNode error = checkout(apt, bill(6, 3500, null, 0), 422);
        assertThat(error.get("message").asText()).contains("Shampoo").contains("Available: 5");
        checkout(apt, bill(1, 3500, null, 0, pay("CASH", 999999)), 422);

        assertThat(orders()).isEmpty();
        assertThat(availableShampoo()).isEqualTo(5);
        JsonNode after = call(get("/api/v1/appointments/" + apt), null, 200);
        assertThat(after.get("status").asText()).isEqualTo("SCHEDULED");
        assertThat(after.get("salesOrderId").isNull()).isTrue();
    }

    @Test
    void stockReservedForAnotherOrderIsNotSold() throws Exception {
        UUID order = id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer), 201));
        UUID line = id(call(post("/api/v1/sales-orders/" + order + "/lines"),
                Map.of("partId", shampoo, "quantity", 3, "salePrice", 10), 201).get("lines").get(0));
        UUID batch = id(call(get("/api/v1/stock-items?partId=" + shampoo + "&sort=quantity,desc"), null, 200)
                .get("content").get(0));
        call(post("/api/v1/sales-orders/" + order + "/allocate"),
                Map.of("lineItemId", line, "stockItemId", batch, "quantity", 2), 201);

        checkout(bookClient(), bill(4, 3500, null, 0), 422);
        checkout(bookClient(), bill(3, 3500, null, 0), 200);
        assertThat(availableShampoo()).isZero();
    }

    @Test
    void simultaneousCheckoutsProduceOneBill() throws Exception {
        UUID apt = bookClient();
        Map<String, Object> bill = bill(1, 3500, null, 0);
        var pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return send(post("/api/v1/appointments/" + apt + "/checkout"), bill).getStatus();
                }));
            }
            start.countDown();
            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(orders()).hasSize(1);
        assertThat(availableShampoo()).isEqualTo(4);
    }

    @Test
    void walkInMustPayInFullOnTheSharedRecordAndClientsMayOwe() throws Exception {
        UUID guest = bookGuest("Sanduni");
        checkout(guest, bill(0, 3500, null, 0, pay("CASH", 3000)), 422);
        checkout(guest, bill(0, 3500, null, 0, pay("AUTO_CREDIT", 3500)), 400);
        JsonNode paid = checkout(guest, bill(0, 3500, null, 0, pay("CASH", 3500)), 200);
        assertThat(paid.get("order").get("customerName").asText()).isEqualTo("Walk-in Customer");
        assertThat(paid.get("order").get("guestName").asText()).isEqualTo("Sanduni");
        assertThat(paid.get("order").get("guestPhone").asText()).isEqualTo("077-555-0142");
        // The guest pays before the goods leave, so a bill with goods works as well.
        assertThat(checkout(bookGuest("Ruwan"), bill(1, 3500, null, 0, pay("CASH", 5700)), 200)
                .get("order").get("status").asText()).isEqualTo("SHIPPED");
        assertThat(paid.get("appointment").get("guestName").asText()).isEqualTo("Sanduni");

        JsonNode second = checkout(bookGuest("Kasun"), bill(0, 3500, null, 0, pay("CARD", 3500)), 200);
        assertThat(second.get("order").get("customerId")).isEqualTo(paid.get("order").get("customerId"));

        JsonNode owing = checkout(bookClient(), bill(0, 3500, null, 0, pay("CASH", 1000)), 200);
        assertThat(owing.get("order").get("balanceDue").decimalValue()).isEqualByComparingTo("2500");
    }

    @Test
    void theCreditLimitAppliesToTheBalanceLeftAfterThePayments() throws Exception {
        customer = id(call(post("/api/v1/companies"), Map.of("name", "Limited", "customer", true, "creditLimit", 1000), 201));
        checkout(bookClient(), bill(0, 3500, null, 0, pay("CASH", 2500)), 200);

        UUID apt = bookClient();
        JsonNode error = checkout(apt, bill(1, 3500, null, 0, pay("CASH", 5000)), 422);
        assertThat(error.get("code").asText()).isEqualTo("CREDIT_LIMIT_EXCEEDED");
        assertThat(error.get("details").get("exceededBy").decimalValue()).isEqualByComparingTo("700");
        assertThat(orders()).hasSize(1);
        assertThat(availableShampoo()).isEqualTo(5);

        Map<String, Object> approved = bill(1, 3500, null, 0, pay("CASH", 5000));
        approved.put("creditApprovalReason", "Regular client");
        assertThat(checkout(apt, approved, 200).get("order").get("creditApproval").get("amount").decimalValue())
                .isEqualByComparingTo("700");
        checkout(bookClient(), bill(0, 3500, null, 0, pay("CASH", 3500)), 200);
    }

    @Test
    void guestCanBeSavedAsAClientOrBilledToAnExistingOne() throws Exception {
        Map<String, Object> save = bill(0, 3500, null, 0);
        save.put("saveAsClient", true);
        JsonNode saved = checkout(bookGuest("Ishara"), save, 200);
        assertThat(saved.get("order").get("customerName").asText()).isEqualTo("Ishara");
        assertThat(saved.get("appointment").get("customerName").asText()).isEqualTo("Ishara");
        assertThat(saved.get("appointment").get("guestName").isNull()).isTrue();
        checkout(bookGuest("Ishara"), save, 409);
        checkout(bookClient(), save, 400);

        Map<String, Object> existing = bill(0, 3500, null, 0);
        existing.put("customerId", customer);
        assertThat(checkout(bookGuest("Nadee"), existing, 200).get("order").get("customerName").asText())
                .isEqualTo("Nadeesha");
    }

    @Test
    void itemsAreCheckedButABookedServiceStaysBillable() throws Exception {
        UUID apt = bookClient();
        UUID other = id(call(post("/api/v1/parts"),
                Map.of("ipn", "IN-001", "name", "Internal", "itemType", "SERVICE", "salable", false), 201));
        checkout(apt, Map.of("services", List.of(line(shampoo, 1, 10))), 400);
        checkout(apt, Map.of("goods", List.of(line(haircut, 1, 10))), 400);
        checkout(apt, Map.of("services", List.of(line(other, 1, 10))), 422);
        checkout(apt, Map.of(), 400);

        call(put("/api/v1/parts/" + haircut), Map.of("active", false, "salable", false), 200);
        checkout(apt, bill(0, 3500, null, 0), 200);
    }

    @Test
    void correctedVisitCanBeReopenedAndBilledAgain() throws Exception {
        UUID apt = bookClient();
        String order = "/api/v1/sales-orders/" + checkout(apt, bill(0, 3500, null, 0), 200).get("order").get("id").asText();
        call(post(order + "/undo-service-delivery"), Map.of("reason", "Wrong price"), 200);
        call(post(order + "/cancel"), null, 200);

        JsonNode reopened = call(post("/api/v1/appointments/" + apt + "/reopen"), Map.of("reason", "Wrong price"), 200);
        assertThat(reopened.get("billed").asBoolean()).isFalse();
        checkout(apt, bill(0, 3000, null, 0, pay("CASH", 3000)), 200);
    }

    @Test
    void walkInReturnsAreRefundedNotKeptAsStoreCredit() throws Exception {
        JsonNode order = checkout(bookGuest("Sanduni"), bill(1, 3500, null, 0, pay("CASH", 5700)), 200).get("order");
        JsonNode goods = null;
        for (JsonNode l : order.get("lines")) {
            if ("GOODS".equals(l.get("itemType").asText())) goods = l;
        }
        UUID rma = id(call(post("/api/v1/return-orders"), Map.of(
                "customerId", order.get("customerId").asText(), "salesOrderId", order.get("id").asText()), 201));
        JsonNode error = call(post("/api/v1/return-orders/" + rma + "/settlements"),
                Map.of("settlementType", "STORE_CREDIT", "amount", 2200), 422);
        assertThat(error.get("code").asText()).isEqualTo("WALK_IN_STORE_CREDIT");
        assertThat(goods).isNotNull();
    }

    @Test
    void anotherTenantCannotCheckOutTheAppointment() throws Exception {
        UUID apt = bookClient();
        Map<String, Object> bill = bill(0, 3500, null, 0);
        registerTenant();
        checkout(apt, bill, 404);
    }

    private void registerTenant() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Salon " + suffix, "salon-" + suffix, "salon-" + suffix + "@example.com", "Owner",
                "Password123!", "LKR", "UTC", "ENTERPRISE", "SALON"), true);
    }

    private void addStock(UUID location, int quantity) throws Exception {
        call(post("/api/v1/stock-items"),
                Map.of("partId", shampoo, "locationId", location, "quantity", quantity, "status", "OK"), 201);
    }

    private UUID bookClient() throws Exception {
        return id(call(post("/api/v1/appointments"), Map.of("customerId", customer,
                "scheduledAt", "2027-01-05T04:30:00Z", "services", List.of(Map.of("partId", haircut))), 201));
    }

    private UUID bookGuest(String name) throws Exception {
        return id(call(post("/api/v1/appointments"), Map.of("guestName", name, "guestPhone", "077-555-0142",
                "scheduledAt", "2027-01-05T04:30:00Z", "services", List.of(Map.of("partId", haircut))), 201));
    }

    /** One haircut and, optionally, shampoo at 2,200 each. */
    @SafeVarargs
    private Map<String, Object> bill(
            int shampoos, int haircutPrice, String discountType, int discount, Map<String, Object>... payments
    ) {
        Map<String, Object> bill = new HashMap<>();
        bill.put("services", List.of(line(haircut, 1, haircutPrice)));
        if (shampoos > 0) bill.put("goods", List.of(line(shampoo, shampoos, 2200)));
        if (discountType != null) {
            bill.put("discountType", discountType);
            bill.put("discountValue", discount);
        }
        bill.put("payments", List.of(payments));
        return bill;
    }

    private static Map<String, Object> line(UUID part, int quantity, int price) {
        return Map.of("partId", part, "quantity", quantity, "unitPrice", price);
    }

    private static Map<String, Object> pay(String method, int amount) {
        return Map.of("method", method, "amount", amount);
    }

    private JsonNode checkout(UUID appointment, Map<String, Object> bill, int expectedStatus) throws Exception {
        return call(post("/api/v1/appointments/" + appointment + "/checkout"), bill, expectedStatus);
    }

    private JsonNode orders() throws Exception {
        return call(get("/api/v1/sales-orders"), null, 200).get("content");
    }

    private int availableShampoo() throws Exception {
        return call(post("/api/v1/stock/summaries"), Map.of("partIds", List.of(shampoo)), 200)
                .get(shampoo.toString()).get("availableStock").asInt();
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
