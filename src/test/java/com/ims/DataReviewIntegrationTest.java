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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Records saved by earlier versions are listed by migration V33, and change only when a user decides. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class DataReviewIntegrationTest {

    private static final String SO = "/api/v1/sales-orders/";
    private static final String PO = "/api/v1/purchase-orders/";
    private static final String REVIEW = "/api/v1/data-review";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transaction;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private UUID location;
    private UUID part;

    @BeforeEach
    void setUp() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Trader " + suffix, "trader-" + suffix, "trader-" + suffix + "@example.com", "Owner",
                "Password123!", "USD", "UTC", "ENTERPRISE"), true);
        location = id(call(post("/api/v1/stock-locations"), Map.of("name", "Main"), 201));
        part = id(call(post("/api/v1/parts"), Map.of("ipn", "A-001", "name", "Bolt", "salable", true, "purchaseable", true), 201));
    }

    @Test
    void cancelledOrderWithShippedGoodsIsRestoredOnlyWhenTheUserDecides() throws Exception {
        UUID restored = cancelledAfterShipping();
        UUID kept = cancelledAfterShipping();
        listOldRecords();

        JsonNode item = item("CANCELLED_SALES_ORDER", restored);
        assertThat(item.get("amount").decimalValue()).isEqualByComparingTo("400");
        assertThat(item.get("description").asText()).startsWith("Buyer");
        assertThat(call(get(SO + restored), null, 200).get("status").asText()).isEqualTo("CANCELLED");

        resolve("CANCELLED_SALES_ORDER", restored, "CORRECT", null, 204);
        JsonNode order = call(get(SO + restored), null, 200);
        assertThat(order.get("status").asText()).isEqualTo("SHIPPED");
        assertThat(order.get("paymentStatus").asText()).isEqualTo("UNPAID");
        assertThat(order.get("balanceDue").decimalValue()).isEqualByComparingTo("400");
        assertThat(call(get("/api/v1/parts/" + part + "/stock-summary"), null, 200).findValue("allocatedToSales").decimalValue())
                .isEqualByComparingTo("0");

        resolve("CANCELLED_SALES_ORDER", kept, "KEEP", null, 204);
        assertThat(call(get(SO + kept), null, 200).get("status").asText()).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("select count(*) from audit_event where entity_id = ? and action = 'CONFIRM_AS_IS'",
                Integer.class, kept)).isEqualTo(1);
        assertThat(review()).isEmpty();
        resolve("CANCELLED_SALES_ORDER", kept, "CORRECT", null, 409);
    }

    @Test
    void missingPurchasePriceIsEnteredAfterReceiptAndTheFreeStockIsListedSeparately() throws Exception {
        UUID supplier = id(call(post("/api/v1/companies"), Map.of("name", "Vendor", "supplier", true, "currency", "USD"), 201));
        UUID supplierPart = id(call(post("/api/v1/supplier-parts"),
                Map.of("supplierId", supplier, "partId", part, "sku", "V-1", "packQuantity", 1), 201));
        UUID order = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "currency", "USD"), 201));
        JsonNode view = call(post(PO + order + "/lines"),
                Map.of("supplierPartId", supplierPart, "quantity", 10, "unitPrice", 0), 200, 201);
        UUID line = UUID.fromString(view.get("lines").get(0).get("id").asText());
        call(post(PO + order + "/place"), null, 200);
        call(post(PO + order + "/receive"), Map.of("lines", List.of(Map.of(
                "lineItemId", line, "quantityPacks", 10, "locationId", location))), 200);
        jdbc.update("update purchase_orders set status = 'CANCELLED', payment_status = 'UNPAID' where id = ?", order);
        listOldRecords();

        assertThat(types()).containsExactlyInAnyOrder("CANCELLED_PURCHASE_ORDER", "LOT_ZERO_COST");
        resolve("CANCELLED_PURCHASE_ORDER", order, "CORRECT", null, 204);
        assertThat(types()).containsExactlyInAnyOrder("PURCHASE_LINE_PRICE", "LOT_ZERO_COST");

        resolve("PURCHASE_LINE_PRICE", line, "CORRECT", null, 422, 400);
        resolve("PURCHASE_LINE_PRICE", line, "CORRECT", "7.5", 204);
        JsonNode priced = call(get(PO + order), null, 200);
        assertThat(priced.get("balanceDue").decimalValue()).isEqualByComparingTo("75");
        assertThat(priced.get("paymentStatus").asText()).isEqualTo("UNPAID");

        UUID lot = UUID.fromString(review().get(0).get("entityId").asText());
        resolve("LOT_ZERO_COST", lot, "CORRECT", "7.5", 204);
        assertThat(call(get("/api/v1/stock/valuation"), null, 200).get("totalValue").decimalValue()).isEqualByComparingTo("75");
        assertThat(review()).isEmpty();
    }

    @Test
    void salesLineWithoutAPriceIsConfirmedAsFreeWithAPriceOfZero() throws Exception {
        UUID order = salesOrder();
        UUID line = salesLine(order, 2);
        jdbc.update("update sales_order_line_items set sale_price = null where id = ?", line);
        listOldRecords();

        resolve("SALES_LINE_PRICE", line, "KEEP", null, 204);
        assertThat(call(get(SO + order), null, 200).get("lines").get(0).get("salePrice").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    void lotsMergedByEarlierVersionsAreListedWithTheWeightedAverage() throws Exception {
        UUID primary = lot(5, "10");
        UUID donor = lot(15, "20");
        oldMerge(primary, donor, 5, 15);
        UUID split = id(call(post("/api/v1/stock-items/" + primary + "/split"), Map.of("splitQuantity", 8), 200, 201));
        UUID secondDonor = lot(12, "30");
        oldMerge(primary, secondDonor, 12, 12);
        UUID sameCost = lot(1, "40");
        oldMerge(sameCost, lot(1, "40"), 1, 1);
        listOldRecords();

        assertThat(review()).hasSize(2);
        // (5 x 10 + 15 x 20) / 20 = 17.50, then (12 x 17.50 + 12 x 30) / 24 = 23.75
        assertThat(item("LOT_MERGED_COST", split).get("suggestedPrice").decimalValue()).isEqualByComparingTo("17.5");
        assertThat(item("LOT_MERGED_COST", primary).get("suggestedPrice").decimalValue()).isEqualByComparingTo("23.75");
        assertThat(item("LOT_MERGED_COST", primary).get("currentPrice").decimalValue()).isEqualByComparingTo("10");

        resolve("LOT_MERGED_COST", primary, "CORRECT", "23.75", 204);
        assertThat(call(get("/api/v1/stock-items/" + primary), null, 200).get("purchasePrice").decimalValue())
                .isEqualByComparingTo("23.75");
        resolve("LOT_MERGED_COST", split, "KEEP", null, 204);
        assertThat(review()).isEmpty();
    }

    @Test
    void differentPaymentStatusIsListedAndRecalculated() throws Exception {
        UUID order = salesOrder();
        salesLine(order, 2);
        jdbc.update("update sales_orders set payment_status = 'PAID' where id = ?", order);

        assertThat(types()).containsExactly("SALES_PAYMENT_STATUS");
        resolve("SALES_PAYMENT_STATUS", order, "KEEP", null, 400, 422);
        resolve("SALES_PAYMENT_STATUS", order, "CORRECT", null, 204);
        assertThat(call(get(SO + order), null, 200).get("paymentStatus").asText()).isEqualTo("UNPAID");
        assertThat(review()).isEmpty();
    }

    /** Runs V33 again, so that it finds the records prepared by the test. */
    private void listOldRecords() throws Exception {
        String sql = new ClassPathResource("db/migration/V33__data_review_items.sql").getContentAsString(StandardCharsets.UTF_8);
        transaction.executeWithoutResult(s -> {
            jdbc.execute("drop table data_review_items");
            jdbc.execute(sql);
        });
    }

    private UUID cancelledAfterShipping() throws Exception {
        UUID stock = lot(10, "50");
        UUID order = salesOrder();
        UUID line = salesLine(order, 10);
        UUID shipment = id(call(post(SO + order + "/shipments"), Map.of("carrier", "Van"), 201));
        call(post(SO + order + "/allocate"),
                Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", stock, "quantity", 4), 201);
        call(post(SO + order + "/shipments/" + shipment + "/complete"), Map.of(), 200);
        jdbc.update("update sales_orders set status = 'CANCELLED', payment_status = 'UNPAID' where id = ?", order);
        return order;
    }

    private UUID salesOrder() throws Exception {
        UUID customer = id(call(post("/api/v1/companies"), Map.of("name", "Buyer " + UUID.randomUUID(), "customer", true, "currency", "USD"), 201));
        return id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer, "currency", "USD"), 201));
    }

    private UUID salesLine(UUID order, int quantity) throws Exception {
        JsonNode view = call(post(SO + order + "/lines"), Map.of("partId", part, "quantity", quantity, "salePrice", 100), 200, 201);
        return UUID.fromString(view.get("lines").get(0).get("id").asText());
    }

    private UUID lot(int quantity, String cost) throws Exception {
        return id(call(post("/api/v1/stock-items"), Map.of("partId", part, "locationId", location,
                "quantity", quantity, "purchasePrice", new BigDecimal(cost), "status", "OK"), 201));
    }

    /** Writes the rows of a merge as earlier versions did: the first lot kept its own cost. */
    private void oldMerge(UUID primary, UUID donor, int primaryQuantity, int donorQuantity) {
        jdbc.update("update stock_items set quantity = 0, book_value = 0 where id = ?", donor);
        jdbc.update("update stock_items set quantity = quantity + ?, book_value = round((quantity + ?) * purchase_price, 2) where id = ?",
                donorQuantity, donorQuantity, primary);
        track(donor, -donorQuantity, 0, "Merged into stock item " + primary);
        track(primary, donorQuantity, primaryQuantity + donorQuantity, null);
    }

    private void track(UUID lot, int delta, int after, String notes) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                insert into stock_item_tracking (id, tenant_id, stock_item_id, part_id, tracking_type, quantity_delta,
                    quantity_after, notes, created_at, updated_at)
                select gen_random_uuid(), tenant_id, id, part_id, 'MERGED', ?, ?, ?, ?, ? from stock_items where id = ?
                """, delta, after, notes, now, now, lot);
    }

    private JsonNode review() throws Exception {
        return call(get(REVIEW), null, 200);
    }

    private List<String> types() throws Exception {
        return StreamSupport.stream(review().spliterator(), false).map(i -> i.get("type").asText()).toList();
    }

    private JsonNode item(String type, UUID entityId) throws Exception {
        return StreamSupport.stream(review().spliterator(), false)
                .filter(i -> type.equals(i.get("type").asText()) && entityId.toString().equals(i.get("entityId").asText()))
                .findFirst().orElseThrow();
    }

    private void resolve(String type, UUID entityId, String resolution, String price, Integer... expected) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of(
                "type", type, "entityId", entityId, "resolution", resolution, "reason", "Checked against the invoice"));
        if (price != null) {
            body.put("price", new BigDecimal(price));
        }
        call(post(REVIEW + "/resolve"), body, expected);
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
