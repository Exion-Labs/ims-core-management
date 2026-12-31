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
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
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

/** Balances and prices must not change without a record once goods have shipped or been received. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class OrderValueProtectionIntegrationTest {

    private static final String SO = "/api/v1/sales-orders/";
    private static final String PO = "/api/v1/purchase-orders/";
    private static final String RMA = "/api/v1/return-orders/";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired JdbcTemplate jdbc;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private UUID location;
    private UUID partA;
    private UUID partB;
    private UUID stockA;
    private UUID customer;

    @BeforeEach
    void setUp() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Trader " + suffix, "trader-" + suffix, "trader-" + suffix + "@example.com", "Owner",
                "Password123!", "USD", "UTC", "ENTERPRISE"), true);
        location = id(call(post("/api/v1/stock-locations"), Map.of("name", "Main"), 201));
        partA = id(call(post("/api/v1/parts"), Map.of("ipn", "A-001", "name", "A", "salable", true, "purchaseable", true), 201));
        partB = id(call(post("/api/v1/parts"), Map.of("ipn", "B-001", "name", "B", "salable", true, "purchaseable", true), 201));
        stockA = id(call(post("/api/v1/stock-items"),
                Map.of("partId", partA, "locationId", location, "quantity", 50, "status", "OK"), 201));
        customer = id(call(post("/api/v1/companies"), Map.of("name", "Buyer", "customer", true, "currency", "USD"), 201));
    }

    @Test
    void partlyShippedOrderCannotBeCancelledAndCloseRemainingKeepsTheBalance() throws Exception {
        UUID order = createSalesOrder(200);
        UUID lineA = addSalesLine(order, partA, 10, 100);
        addSalesLine(order, partB, 10, 100);
        ship(order, lineA, 4);
        UUID draft = id(call(post(SO + order + "/shipments"), Map.of("carrier", "Later"), 201));
        call(post(SO + order + "/allocate"),
                Map.of("lineItemId", lineA, "shipmentId", draft, "stockItemId", stockA, "quantity", 3), 201);

        call(post(SO + order + "/cancel"), null, 422);
        JsonNode closed = call(post(SO + order + "/close-remaining"), null, 200);

        assertThat(closed.get("status").asText()).isEqualTo("SHIPPED");
        assertThat(closed.get("lines")).hasSize(1);
        assertThat(closed.get("shipments")).hasSize(1);
        assertMoney(closed, "totalAmount", "360");
        assertMoney(closed, "balanceDue", "360");
        assertThat(closed.get("paymentStatus").asText()).isEqualTo("UNPAID");
        assertThat(call(get("/api/v1/parts/" + partA + "/stock-summary"), null, 200).findValue("allocatedToSales").decimalValue())
                .isEqualByComparingTo("0");
        call(post(SO + order + "/close-remaining"), null, 422);
    }

    @Test
    void closeRemainingIsRejectedWhenPaymentsExceedShippedValueOrNothingHasShipped() throws Exception {
        UUID order = createSalesOrder(0);
        UUID lineA = addSalesLine(order, partA, 10, 100);
        call(post(SO + order + "/close-remaining"), null, 422);
        ship(order, lineA, 4);
        call(post(SO + order + "/payments"), Map.of("amount", 500, "paymentMethod", "CASH"), 200, 201);

        JsonNode error = call(post(SO + order + "/close-remaining"), null, 422);
        assertThat(error.toString()).contains("100.00");
        assertThat(call(get(SO + order), null, 200).get("status").asText()).isEqualTo("IN_PROGRESS");
    }

    @Test
    void unshippedOrderCanStillBeCancelled() throws Exception {
        UUID order = createSalesOrder(0);
        addSalesLine(order, partA, 10, 100);
        assertThat(call(post(SO + order + "/cancel"), null, 200).get("status").asText()).isEqualTo("CANCELLED");
    }

    @Test
    void shippedLineKeepsItsPriceWhenLinesChange() throws Exception {
        UUID order = createSalesOrder(200);
        UUID lineA = addSalesLine(order, partA, 10, 100);
        UUID lineB = addSalesLine(order, partB, 10, 100);
        ship(order, lineA, 4);

        call(put(SO + order + "/lines/" + lineA), Map.of("quantity", 10, "salePrice", 80), 409);
        call(put(SO + order + "/lines/" + lineA), Map.of("quantity", 10, "salePrice", 100, "discountPercent", 5), 409);
        call(put(SO + order + "/lines/" + lineA), Map.of("quantity", 11, "salePrice", 100), 409);
        call(put(SO + order + "/lines/" + lineA), Map.of("quantity", 8, "salePrice", 100), 200);
        assertEffectivePrice(order, lineA, "90");

        addSalesLine(order, partB, 5, 100);
        assertEffectivePrice(order, lineA, "90");
        call(put(SO + order + "/lines/" + lineB), Map.of("quantity", 5, "salePrice", 100), 200);
        assertEffectivePrice(order, lineA, "90");
        call(delete(SO + order + "/lines/" + lineB), null, 200);
        assertEffectivePrice(order, lineA, "90");

        // 8 x 90 for the shipped line and 5 x 100 for the line added after shipment.
        assertMoney(call(get(SO + order), null, 200), "totalAmount", "1220");
        call(patch(SO + order + "/discount"), Map.of("discountType", "NONE"), 409);
    }

    @Test
    void partlyReceivedPurchaseOrderKeepsSupplierBalanceAndReceivedPrices() throws Exception {
        UUID supplier = id(call(post("/api/v1/companies"), Map.of("name", "Seller", "supplier", true, "currency", "USD"), 201));
        UUID spA = supplierPart(supplier, partA);
        UUID spB = supplierPart(supplier, partB);
        UUID order = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "currency", "USD",
                "destinationLocationId", location, "discountType", "FIXED", "discountValue", 200), 201));

        call(post(PO + order + "/lines"), Map.of("supplierPartId", spA, "quantity", 10), 400);
        UUID lineA = purchaseLine(order, spA, 10, 100);
        UUID lineB = purchaseLine(order, spB, 10, 100);
        call(post(PO + order + "/extra-lines"), Map.of("description", "Freight"), 400);
        call(post(PO + order + "/extra-lines"), Map.of("description", "Freight", "unitPrice", 40), 200, 201);
        call(post(PO + order + "/place"), null, 200);
        call(post(PO + order + "/close-remaining"), null, 422);
        call(post(PO + order + "/receive"), Map.of("lines", List.of(Map.of("lineItemId", lineA, "quantityPacks", 4))), 200);

        call(post(PO + order + "/cancel"), null, 422);
        call(delete(PO + order + "/lines/" + lineB), null, 200);
        assertMoney(call(get(PO + order), null, 200), "totalAmount", "940");

        JsonNode closed = call(post(PO + order + "/close-remaining"), null, 200);
        assertThat(closed.get("status").asText()).isEqualTo("COMPLETE");
        assertMoney(closed, "totalAmount", "400");
        assertMoney(closed, "balanceDue", "400");
        assertThat(call(get("/api/v1/parts/" + partA + "/stock-summary"), null, 200).findValue("onOrder").decimalValue())
                .isEqualByComparingTo("0");
    }

    @Test
    void missingSalePriceBlocksIssueAndShipmentButZeroIsAccepted() throws Exception {
        UUID order = createSalesOrder(0);
        UUID line = null;
        JsonNode view = call(post(SO + order + "/lines"), Map.of("partId", partA, "quantity", 2), 201);
        line = id(view.get("lines").get(0));

        assertThat(call(post(SO + order + "/issue"), null, 422).toString()).contains("A-001");
        UUID shipment = id(call(post(SO + order + "/shipments"), Map.of("carrier", "Counter"), 201));
        call(post(SO + order + "/allocate"),
                Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", stockA, "quantity", 2), 201);
        call(post(SO + order + "/shipments/" + shipment + "/complete"), Map.of(), 422);

        call(put(SO + order + "/lines/" + line), Map.of("quantity", 2, "salePrice", 0), 200);
        call(post(SO + order + "/issue"), null, 200);
        call(post(SO + order + "/shipments/" + shipment + "/complete"), Map.of(), 200);
    }

    @Test
    void futureShipmentAndPaymentDatesAreRejected() throws Exception {
        UUID order = createSalesOrder(0);
        UUID line = addSalesLine(order, partA, 2, 100);
        UUID shipment = id(call(post(SO + order + "/shipments"), Map.of("carrier", "Counter"), 201));
        call(post(SO + order + "/allocate"),
                Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", stockA, "quantity", 2), 201);

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        call(post(SO + order + "/shipments/" + shipment + "/complete"), Map.of("shipmentDate", today.plusDays(2)), 400);
        JsonNode shipped = call(post(SO + order + "/shipments/" + shipment + "/complete"),
                Map.of("shipmentDate", today.minusDays(3)), 200);
        assertThat(shipped.get("shipmentDate").asText()).isEqualTo(today.minusDays(3).toString());

        call(post(SO + order + "/payments"), Map.of("amount", 10, "paymentMethod", "CASH",
                "paidAt", Instant.now().plus(2, ChronoUnit.DAYS)), 400);
        call(post(SO + order + "/payments"), Map.of("amount", 10, "paymentMethod", "CASH",
                "paidAt", Instant.now().minus(2, ChronoUnit.DAYS)), 200, 201);
    }

    @Test
    void returnNeedsACreditPriceAndItsFeeIsFixedOnceSettled() throws Exception {
        UUID counterReturn = id(call(post("/api/v1/return-orders"), Map.of("customerId", customer, "resolutionType", "REFUND"), 201));
        call(post(RMA + counterReturn + "/lines"), Map.of("partId", partA, "quantity", 1), 400);
        JsonNode withLine = call(post(RMA + counterReturn + "/lines"),
                Map.of("partId", partA, "quantity", 1, "unitCreditPrice", 100), 200, 201);
        call(patch(RMA + counterReturn), Map.of("restockingFee", 10), 200);

        call(post(RMA + counterReturn + "/lines/" + id(withLine.get("lines").get(0)) + "/receive"),
                Map.of("outcome", "RETURN", "locationId", location, "quarantineLocationId", location), 200);
        call(post(RMA + counterReturn + "/settlements"),
                Map.of("settlementType", "CUSTOMER_REFUND", "amount", 90, "paymentMethod", "CASH"), 200, 201);

        call(patch(RMA + counterReturn), Map.of("restockingFee", 50), 409);
        call(patch(RMA + counterReturn), Map.of("restockingFee", 10, "notes", "Unchanged fee is accepted"), 200);
    }

    @Test
    void shipmentsRecordRevenueAndCostThatAddUpToTheOrderTotal() throws Exception {
        UUID costed = id(call(post("/api/v1/stock-items"),
                Map.of("partId", partB, "locationId", location, "quantity", 3, "purchasePrice", 3.333333), 201));
        UUID order = id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer, "currency", "USD",
                "discountType", "PERCENT", "discountValue", 7.5), 201));
        UUID known = newestLine(call(post(SO + order + "/lines"), Map.of("partId", partB, "quantity", 3, "salePrice", 10.01), 201));
        UUID unknown = newestLine(call(post(SO + order + "/lines"), Map.of("partId", partA, "quantity", 7, "salePrice", 0.333), 201));
        for (int i = 0; i < 3; i++) {
            ship(order, known, costed, 1);
        }
        ship(order, unknown, stockA, 4);
        UUID added = newestLine(call(post(SO + order + "/lines"), Map.of("partId", partA, "quantity", 1, "salePrice", 0.15), 201));
        ship(order, unknown, stockA, 3);
        ship(order, added, stockA, 1);

        JsonNode view = call(get(SO + order), null, 200);
        assertThat(view.get("status").asText()).isEqualTo("SHIPPED");
        BigDecimal total = view.get("totalAmount").decimalValue();
        assertThat(total.scale()).isLessThanOrEqualTo(2);
        String sums = "select coalesce(sum(a.%s), 0) from sales_order_allocations a "
                + "join sales_order_line_items l on l.id = a.line_item_id where l.sales_order_id = ?";
        assertThat(jdbc.queryForObject(sums.formatted("net_revenue"), BigDecimal.class, order)).isEqualByComparingTo(total);
        assertThat(jdbc.queryForObject("select sum(delivered_revenue) from sales_order_line_items where sales_order_id = ?",
                BigDecimal.class, order)).isEqualByComparingTo(total);
        assertThat(jdbc.queryForObject(sums.formatted("cost_amount"), BigDecimal.class, order)).isEqualByComparingTo("10.00");
        assertThat(jdbc.queryForObject("select count(*) from sales_order_allocations a where a.shipped and a.cost_amount is null "
                + "and a.line_item_id in (?, ?)", Long.class, unknown, added)).isEqualTo(3L);

        call(post(SO + order + "/payments"), Map.of("amount", 1.005, "paymentMethod", "CASH"), 400);
        JsonNode paid = call(post(SO + order + "/payments"), Map.of("amount", total, "paymentMethod", "CASH"), 200, 201);
        assertThat(paid.get("paymentStatus").asText()).isEqualTo("PAID");
    }

    @Test
    void onOrderStockFollowsPlacedOrdersOnly() throws Exception {
        UUID supplier = id(call(post("/api/v1/companies"), Map.of("name", "Seller", "supplier", true, "currency", "USD"), 201));
        UUID supplierPart = supplierPart(supplier, partA);

        UUID heldFirst = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "currency", "USD"), 201));
        purchaseLine(heldFirst, supplierPart, 10, 5);
        call(post(PO + heldFirst + "/hold"), null, 200);
        assertOnOrder("0");
        call(post(PO + heldFirst + "/place"), null, 200);
        assertOnOrder("10");

        call(post(PO + heldFirst + "/hold"), null, 200);
        assertOnOrder("0");
        purchaseLine(heldFirst, supplierPart, 5, 5);
        assertOnOrder("0");
        call(post(PO + heldFirst + "/place"), null, 200);
        assertOnOrder("15");

        UUID neverPlaced = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "currency", "USD"), 201));
        purchaseLine(neverPlaced, supplierPart, 7, 5);
        call(post(PO + neverPlaced + "/hold"), null, 200);
        call(post(PO + neverPlaced + "/cancel"), null, 200);
        assertOnOrder("15");

        jdbc.update("update part_stock_summaries set on_order = -7 where part_id = ?", partA);
        jdbc.execute(new ClassPathResource("db/migration/V31__recalculate_on_order_stock.sql")
                .getContentAsString(StandardCharsets.UTF_8));
        assertOnOrder("15");
    }

    private void assertOnOrder(String expected) throws Exception {
        assertThat(call(get("/api/v1/parts/" + partA + "/stock-summary"), null, 200).findValue("onOrder").decimalValue())
                .isEqualByComparingTo(expected);
    }

    private UUID createSalesOrder(int fixedDiscount) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("customerId", customer, "currency", "USD"));
        if (fixedDiscount > 0) {
            body.putAll(Map.of("discountType", "FIXED", "discountValue", fixedDiscount));
        }
        return id(call(post("/api/v1/sales-orders"), body, 201));
    }

    private UUID addSalesLine(UUID order, UUID part, int quantity, int price) throws Exception {
        return newestLine(call(post(SO + order + "/lines"),
                Map.of("partId", part, "quantity", quantity, "salePrice", price), 201));
    }

    private UUID supplierPart(UUID supplier, UUID part) throws Exception {
        return id(call(post("/api/v1/supplier-parts"),
                Map.of("partId", part, "supplierId", supplier, "sku", "S-" + part, "packQuantity", 1, "currency", "USD"), 201));
    }

    private UUID purchaseLine(UUID order, UUID supplierPart, int quantity, int price) throws Exception {
        return newestLine(call(post(PO + order + "/lines"),
                Map.of("supplierPartId", supplierPart, "quantity", quantity, "unitPrice", price), 200, 201));
    }

    private void ship(UUID order, UUID line, int quantity) throws Exception {
        ship(order, line, stockA, quantity);
    }

    private void ship(UUID order, UUID line, UUID stock, int quantity) throws Exception {
        UUID shipment = id(call(post(SO + order + "/shipments"), Map.of("carrier", "Counter"), 201));
        call(post(SO + order + "/allocate"),
                Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", stock, "quantity", quantity), 201);
        call(post(SO + order + "/shipments/" + shipment + "/complete"), Map.of(), 200);
    }

    private void assertEffectivePrice(UUID order, UUID line, String expected) throws Exception {
        for (JsonNode l : call(get(SO + order), null, 200).get("lines")) {
            if (id(l).equals(line)) {
                assertThat(l.get("effectiveUnitPrice").decimalValue()).isEqualByComparingTo(expected);
                return;
            }
        }
        throw new AssertionError("Line not found");
    }

    private static void assertMoney(JsonNode view, String field, String expected) {
        assertThat(view.get(field).decimalValue()).as(field).isEqualByComparingTo(expected);
    }

    private static UUID newestLine(JsonNode view) {
        JsonNode lines = view.get("lines");
        return id(lines.get(lines.size() - 1));
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asText());
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Object body, Integer... expectedStatuses) throws Exception {
        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        var response = mockMvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isIn((Object[]) expectedStatuses);
        return response.getContentAsString().isBlank() ? null : objectMapper.readTree(response.getContentAsString());
    }
}
