package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.ims.config.security.JwtTokenService;
import com.ims.config.security.TenantAuthAndContextFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CreditOrderIntegrationTest extends LedgerTestBase {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);

    @Autowired JwtTokenService jwtTokenService;

    // ---- Credit days ----

    @Test
    void creditDaysCountFromTheLatestDelivery() throws Exception {
        UUID stock = lot("10", "5");
        UUID order = draft(customer, "NET_30", "10", "100");
        assertDates(order, null, null);
        call(post(SO + order + "/issue"), null, 200);
        assertDates(order, null, null);

        ship(order, stock, "4", TODAY.minusDays(5));
        assertDates(order, TODAY.minusDays(5), TODAY.plusDays(25));
        ship(order, stock, "3", TODAY.minusDays(2));
        assertDates(order, TODAY.minusDays(2), TODAY.plusDays(28));
        // A shipment that is entered late does not move the date back.
        ship(order, stock, "3", TODAY.minusDays(9));
        assertDates(order, TODAY.minusDays(2), TODAY.plusDays(28));

        call(patch(SO + order + "/payment-terms"), Map.of("paymentTerms", "NET_15"), 200);
        assertDates(order, TODAY.minusDays(2), TODAY.plusDays(13));
    }

    @Test
    void enteredDatesAndPayNowDoNotFollowTheDelivery() throws Exception {
        UUID stock = lot("10", "5");
        LocalDate chosen = TODAY.plusDays(45);
        UUID custom = id(call(post("/api/v1/sales-orders"),
                Map.of("customerId", customer, "paymentTerms", "CUSTOM", "dueDate", chosen), 201));
        UUID fixed = id(call(post("/api/v1/sales-orders"),
                Map.of("customerId", customer, "paymentTerms", "NET_30", "dueDate", chosen), 201));
        UUID payNow = id(call(post("/api/v1/sales-orders"),
                Map.of("customerId", customer, "paymentTerms", "DUE_ON_RECEIPT"), 201));
        for (UUID order : List.of(custom, fixed, payNow)) {
            call(post(SO + order + "/lines"), line(part, "1", "100"), 201);
            ship(order, stock, "1", TODAY.minusDays(3));
        }
        assertDates(custom, TODAY.minusDays(3), chosen);
        assertDates(fixed, TODAY.minusDays(3), chosen);
        assertDates(payNow, TODAY.minusDays(3), TODAY);
    }

    @Test
    void undoingServicesRestoresTheDateOfTheLatestShipment() throws Exception {
        UUID stock = lot("10", "5");
        UUID order = draft(customer, "NET_30", "1", "100");
        call(post(SO + order + "/lines"), line(service, "1", "50"), 201);
        ship(order, stock, "1", TODAY.minusDays(4));
        call(post(SO + order + "/deliver-services"), null, 200);
        assertDates(order, TODAY, TODAY.plusDays(30));
        call(post(SO + order + "/undo-service-delivery"), Map.of("reason", "Wrong visit"), 200);
        assertDates(order, TODAY.minusDays(4), TODAY.plusDays(26));

        UUID servicesOnly = id(call(post("/api/v1/sales-orders"),
                Map.of("customerId", customer, "paymentTerms", "NET_30"), 201));
        call(post(SO + servicesOnly + "/lines"), line(service, "1", "50"), 201);
        call(post(SO + servicesOnly + "/issue"), null, 200);
        call(post(SO + servicesOnly + "/deliver-services"), null, 200);
        call(post(SO + servicesOnly + "/undo-service-delivery"), Map.of("reason", "Wrong visit"), 200);
        assertDates(servicesOnly, null, null);
    }

    @Test
    void purchaseOrderCreditDaysCountFromTheReceivingDate() throws Exception {
        startBooks();
        UUID order = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "paymentTerms", "NET_30"), 201));
        call(post(PO + order + "/lines"), purchaseLine("4", "10"), 201);
        JsonNode placed = call(post(PO + order + "/place"), null, 200);
        assertThat(placed.get("dueDate").isNull()).isTrue();
        assertThat(perform(get(PO + order + "/document"), null).getContentAsString()).contains("30 days after delivery");

        receiveOn(order, "1", TODAY.plusDays(1), 400);
        receiveOn(order, "1", TODAY.minusDays(6), 200);
        JsonNode partly = call(get(PO + order), null, 200);
        assertThat(partly.get("lastDeliveryDate").asText()).isEqualTo(TODAY.minusDays(6).toString());
        assertThat(partly.get("dueDate").asText()).isEqualTo(TODAY.plusDays(24).toString());

        receiveOn(order, "3", null, 200);
        JsonNode complete = call(get(PO + order), null, 200);
        assertThat(complete.get("completeDate").asText()).isEqualTo(TODAY.toString());
        assertThat(complete.get("dueDate").asText()).isEqualTo(TODAY.plusDays(30).toString());
        assertThat(jdbc.queryForList("select accounting_date from gl_journals where source_id = ? and event_type = 'GOODS_RECEIVED' "
                + "order by accounting_date", LocalDate.class, order)).containsExactly(TODAY.minusDays(6), TODAY);
    }

    // ---- Credit limit ----

    @Test
    void anOrderAboveTheLimitNeedsAPaymentOrAnApproval() throws Exception {
        UUID buyer = customerWithLimit("1000");
        issue(draft(buyer, "NET_30", "6", "100"), 200);
        issue(draft(buyer, "NET_30", "4", "100"), 200);

        UUID over = draft(buyer, "NET_30", "3", "100");
        JsonNode error = issue(over, 422);
        assertThat(error.get("code").asText()).isEqualTo("CREDIT_LIMIT_EXCEEDED");
        JsonNode details = error.get("details");
        assertThat(amount(details, "creditLimit")).isEqualByComparingTo("1000");
        assertThat(amount(details, "creditUsed")).isEqualByComparingTo("1000");
        assertThat(amount(details, "orderBalance")).isEqualByComparingTo("300");
        assertThat(amount(details, "exceededBy")).isEqualByComparingTo("300");
        assertThat(call(get(SO + over), null, 200).get("status").asText()).isEqualTo("PENDING");

        call(post(SO + over + "/credit-approval"), Map.of("reason", " "), 400);
        call(post(SO + over + "/credit-approval"), Map.of("reason", "Too low", "amount", 299), 200);
        issue(over, 422);
        assertThat(asClerk(SO + over + "/credit-approval", Map.of("reason", "Please"))).isEqualTo(403);
        JsonNode approved = call(post(SO + over + "/credit-approval"), Map.of("reason", "Long-standing customer"), 200);
        assertThat(amount(approved.get("creditApproval"), "amount")).isEqualByComparingTo("300");
        assertThat(approved.get("creditApproval").get("reason").asText()).isEqualTo("Long-standing customer");
        assertThat(jdbc.queryForObject("select count(*) from audit_event where entity_id = ? and action = 'APPROVE_CREDIT'",
                Long.class, over)).isEqualTo(2);
        issue(over, 200);

        // The approval covers 300 only, so a larger order needs another one.
        JsonNode larger = call(post(SO + over + "/lines"), line(part, "1", "50"), 422);
        assertThat(amount(larger.get("details"), "approvalAmount")).isEqualByComparingTo("350");
        call(post(SO + over + "/credit-approval"), Map.of("reason", "Extra item", "amount", 350), 200);
        call(post(SO + over + "/lines"), line(part, "1", "50"), 201);
    }

    @Test
    void paymentsAndCustomerCreditReduceTheCreditUsed() throws Exception {
        UUID buyer = customerWithLimit("0");
        call(post("/api/v1/sales-orders/customer-receipts"), Map.of("customerId", buyer, "amount", 200,
                "paymentMethod", "CASH"), 201);
        JsonNode summary = call(get("/api/v1/sales-orders/customer-summary/" + buyer), null, 200);
        assertThat(amount(summary.get("creditPosition"), "availableCredit")).isEqualByComparingTo("200");

        UUID order = draft(buyer, "NET_30", "3", "100");
        issue(order, 422);
        call(post(SO + order + "/payments"), Map.of("amount", 100, "paymentMethod", "CASH"), 201);
        issue(order, 200);
    }

    @Test
    void draftsDoNotUseCreditButIssuedOrdersAreCheckedAgainBeforeDelivery() throws Exception {
        UUID buyer = customerWithLimit("500");
        UUID stock = lot("20", "5");
        draft(buyer, "NET_30", "9", "100");
        UUID order = draft(buyer, "NET_30", "5", "100");
        issue(order, 200);
        JsonNode summary = call(get("/api/v1/sales-orders/customer-summary/" + buyer), null, 200);
        assertThat(amount(summary.get("creditPosition"), "issuedReceivable")).isEqualByComparingTo("500");
        assertThat(amount(summary.get("creditPosition"), "availableCredit")).isEqualByComparingTo("0");
        assertThat(amount(summary, "openReceivableInCustomerCurrency")).isEqualByComparingTo("1400");

        // Changes that do not raise the total stay possible after the limit is lowered.
        jdbc.update("update companies set credit_limit = 100 where id = ?", buyer);
        UUID lineId = UUID.fromString(call(get(SO + order), null, 200).get("lines").get(0).get("id").asText());
        call(put(SO + order + "/lines/" + lineId), Map.of("quantity", 4, "salePrice", 100), 200);
        call(put(SO + order + "/lines/" + lineId), Map.of("quantity", 5, "salePrice", 100), 422);

        UUID shipment = allocate(order, stock, "4");
        assertThat(call(post(SO + order + "/shipments/" + shipment + "/complete"), null, 422).get("code").asText())
                .isEqualTo("CREDIT_LIMIT_EXCEEDED");
        call(post(SO + order + "/credit-approval"), Map.of("reason", "Agreed by telephone"), 200);
        call(post(SO + order + "/shipments/" + shipment + "/complete"), null, 200);

        UUID work = id(call(post("/api/v1/sales-orders"), Map.of("customerId", buyer), 201));
        call(post(SO + work + "/lines"), line(service, "1", "10"), 201);
        issue(work, 422);
        jdbc.update("update companies set credit_limit = null where id = ?", buyer);
        issue(work, 200);
        jdbc.update("update companies set credit_limit = 100 where id = ?", buyer);
        call(post(SO + work + "/deliver-services"), null, 422);
    }

    @Test
    void aCreditHoldCannotBeApproved() throws Exception {
        UUID buyer = customerWithLimit("100");
        UUID order = draft(buyer, "NET_30", "3", "100");
        jdbc.update("update companies set credit_hold = true where id = ?", buyer);
        assertThat(call(post(SO + order + "/credit-approval"), Map.of("reason", "Please"), 422).get("message").asText())
                .contains("Credit Hold");
        assertThat(issue(order, 422).get("message").asText()).contains("Credit Hold");
    }

    @Test
    void twoOrdersCannotUseTheSameRemainingCredit() throws Exception {
        UUID buyer = customerWithLimit("100");
        List<UUID> orders = List.of(draft(buyer, "NET_30", "1", "100"), draft(buyer, "NET_30", "1", "100"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> results = new ArrayList<>();
            for (UUID order : orders) {
                results.add(pool.submit(() -> {
                    start.await();
                    return perform(post(SO + order + "/issue"), null).getStatus();
                }));
            }
            start.countDown();
            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(200, 422);
        }
    }

    // ---- Helpers ----

    private UUID customerWithLimit(String limit) throws Exception {
        return id(call(post("/api/v1/companies"), Map.of("name", "Buyer " + UUID.randomUUID(), "customer", true,
                "currency", "LKR", "creditLimit", limit), 201));
    }

    private UUID draft(UUID buyer, String terms, String quantity, String price) throws Exception {
        UUID order = id(call(post("/api/v1/sales-orders"), Map.of("customerId", buyer, "paymentTerms", terms), 201));
        call(post(SO + order + "/lines"), line(part, quantity, price), 201);
        return order;
    }

    private JsonNode issue(UUID order, int expected) throws Exception {
        return call(post(SO + order + "/issue"), null, expected);
    }

    private void ship(UUID order, UUID stock, String quantity, LocalDate date) throws Exception {
        call(post(SO + order + "/shipments/" + allocate(order, stock, quantity) + "/complete"), Map.of("shipmentDate", date), 200);
    }

    private void receiveOn(UUID order, String packs, LocalDate date, int expected) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("lines", List.of(
                Map.of("lineItemId", lineId(order, 0), "quantityPacks", packs, "locationId", location))));
        if (date != null) {
            body.put("receivedDate", date);
        }
        call(post(PO + order + "/receive"), body, expected);
    }

    private void assertDates(UUID order, LocalDate lastDelivery, LocalDate due) throws Exception {
        JsonNode view = call(get(SO + order), null, 200);
        assertThat(date(view, "lastDeliveryDate")).as("latest delivery").isEqualTo(lastDelivery);
        assertThat(date(view, "dueDate")).as("due date").isEqualTo(due);
    }

    private static LocalDate date(JsonNode node, String field) {
        return node.get(field).isNull() ? null : LocalDate.parse(node.get(field).asText());
    }

    private int asClerk(String url, Object body) throws Exception {
        String token = jwtTokenService.createTenantAccessToken(tenant.userId(), tenant.tenantId(), tenant.email(), "Clerk",
                Set.of("ORDER:VIEW", "ORDER:CREATE", "ORDER:UPDATE"));
        return mockMvc.perform(post(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))).andReturn().getResponse().getStatus();
    }
}
