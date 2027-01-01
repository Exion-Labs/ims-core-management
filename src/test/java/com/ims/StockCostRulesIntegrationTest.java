package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.config.security.JwtTokenService;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** A stock cost is entered by a user, taken from a real transaction, or left unknown. It is never estimated. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class StockCostRulesIntegrationTest {

    private static final String STOCK = "/api/v1/stock-items";
    private static final String SO = "/api/v1/sales-orders/";
    private static final String PO = "/api/v1/purchase-orders/";
    private static final String RMA = "/api/v1/return-orders/";
    private static final Set<String> CLERK = Set.of("STOCK:VIEW", "STOCK:CREATE", "STOCK:UPDATE", "PART:VIEW", "ORDER:VIEW", "ORDER:UPDATE");

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired JwtTokenService jwtTokenService;
    @Autowired JdbcTemplate jdbc;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private String owner;
    private String clerk;
    private UUID location;
    private UUID part;
    private UUID customer;

    @BeforeEach
    void setUp() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Trader " + suffix, "trader-" + suffix, "trader-" + suffix + "@example.com", "Owner",
                "Password123!", "USD", "UTC", "ENTERPRISE"), true);
        assertThat(tenant.permissions()).contains("STOCK:COST");
        owner = tenant.accessToken();
        clerk = jwtTokenService.createTenantAccessToken(tenant.userId(), tenant.tenantId(), tenant.email(), "Clerk", CLERK);
        location = id(call(post("/api/v1/stock-locations"), Map.of("name", "Main"), 201));
        part = id(call(post("/api/v1/parts"), Map.of("ipn", "A-001", "name", "A", "salable", true, "purchaseable", true), 201));
        customer = id(call(post("/api/v1/companies"), Map.of("name", "Buyer", "customer", true, "currency", "USD"), 201));
    }

    @Test
    void mergeUsesTheWeightedAverageAndIgnoresAnyCostInTheRequest() throws Exception {
        UUID a = lot(10, "100");
        UUID b = lot(10, "200");
        JsonNode merged = call(post(STOCK + "/merge"),
                Map.of("stockItemIds", List.of(a, b), "purchasePrice", 1, "unitCost", 1), 200);
        assertThat(merged.get("quantity").decimalValue()).isEqualByComparingTo("20");
        assertCost(merged, "150");

        UUID c = lot(3, "1");
        JsonNode again = call(post(STOCK + "/merge"), Map.of("stockItemIds", List.of(id(merged), c)), 200);
        assertThat(again.get("purchasePrice").decimalValue()).isEqualByComparingTo("130.565217");
        BigDecimal value = again.get("purchasePrice").decimalValue().multiply(new BigDecimal(23));
        assertThat(value.subtract(new BigDecimal("3003")).abs()).isLessThan(new BigDecimal("0.0001"));

        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'MERGE_COST' and entity_id in (?, ?)",
                Long.class, id(merged), id(again))).isEqualTo(2L);
    }

    @Test
    void mergeRejectsUnknownCostsAndLotsThatAreNotFreeStock() throws Exception {
        UUID known = lot(10, "100");
        merge(known, lot(10, null), "unit cost");
        call(post(STOCK + "/merge"), Map.of("stockItemIds", List.of(known, known)), 400);

        UUID quarantined = lot(10, "100");
        call(post(STOCK + "/" + quarantined + "/status"), Map.of("status", "QUARANTINED"), 200);
        merge(known, quarantined, "different statuses");

        UUID empty = lot(1, "100");
        call(post(STOCK + "/" + empty + "/remove"), Map.of("quantity", 1), 200);
        merge(known, empty, "empty");

        UUID order = salesOrder();
        UUID line = salesLine(order, 5);
        UUID allocated = lot(5, "100");
        UUID shipment = allocate(order, line, allocated, 5);
        merge(known, allocated, "allocated");
        call(post(SO + order + "/shipments/" + shipment + "/complete"), Map.of(), 200);
        merge(known, allocated, "customer");

        UUID other = id(call(post("/api/v1/stock-locations"), Map.of("name", "Second"), 201));
        UUID transferred = lot(5, "100");
        UUID transfer = id(call(post("/api/v1/transfer-orders"),
                Map.of("sourceLocationId", location, "destinationLocationId", other), 201));
        call(post("/api/v1/transfer-orders/" + transfer + "/lines"), Map.of("stockItemId", transferred, "quantity", 5), 200, 201);
        merge(known, transferred, "transfer");

        UUID supplier = id(call(post("/api/v1/companies"), Map.of("name", "Seller", "supplier", true, "currency", "USD"), 201));
        UUID returned = lot(5, "100");
        UUID rtv = id(call(post("/api/v1/purchase-return-orders"), Map.of("supplierId", supplier, "currency", "USD"), 201));
        call(post("/api/v1/purchase-return-orders/" + rtv + "/lines"), Map.of("stockItemId", returned, "quantity", 5, "unitPrice", 100), 200, 201);
        merge(known, returned, "supplier return");
    }

    @Test
    void correctCostAndWriteDownNeedPermissionAndReasonAndAreAudited() throws Exception {
        UUID lot = lot(10, null);
        String correct = STOCK + "/" + lot + "/correct-cost";
        String writeDown = STOCK + "/" + lot + "/write-down";

        callAs(clerk, post(correct), Map.of("unitCost", 5, "reason", "Bill"), 403);
        callAs(clerk, post(writeDown), Map.of("unitCost", 5, "reason", "Damaged"), 403);
        call(post(correct), Map.of("unitCost", 5), 400);
        call(post(correct), Map.of("unitCost", 5, "reason", "  "), 400);
        call(post(correct), Map.of("reason", "Bill"), 400);
        call(post(correct), Map.of("unitCost", -1, "reason", "Bill"), 400);
        call(post(writeDown), Map.of("unitCost", 5, "reason", "Damaged"), 422);

        assertCost(call(post(correct), Map.of("unitCost", 80, "reason", "Supplier bill 14"), 200), "80");
        call(post(correct), Map.of("unitCost", 80, "reason", "Same"), 422);
        call(post(writeDown), Map.of("unitCost", 60), 400);
        call(post(writeDown), Map.of("unitCost", 80, "reason", "Equal"), 422);
        call(post(writeDown), Map.of("unitCost", 90, "reason", "Higher"), 422);
        assertCost(call(post(writeDown), Map.of("unitCost", 60, "reason", "Water damage"), 200), "60");

        var events = jdbc.queryForList("select action, reason, actor_id, occurred_at, before_state->>'unitCost' as old_cost, "
                + "after_state->>'unitCost' as new_cost from audit_event where entity_id = ? order by occurred_at", lot);
        assertThat(events).hasSize(2);
        assertThat(events.get(0)).containsEntry("action", "CORRECT_COST").containsEntry("reason", "Supplier bill 14")
                .containsEntry("old_cost", null);
        assertThat(events.get(1)).containsEntry("action", "WRITE_DOWN").containsEntry("reason", "Water damage");
        assertThat(new BigDecimal((String) events.get(1).get("old_cost"))).isEqualByComparingTo("80");
        assertThat(new BigDecimal((String) events.get(1).get("new_cost"))).isEqualByComparingTo("60");
        assertThat(events).allSatisfy(e -> assertThat(e.get("actor_id")).isNotNull());
    }

    @Test
    void missingCostsAreEnteredForManyLotsAtOnce() throws Exception {
        String url = "/api/v1/stock/missing-costs";
        UUID first = lot(10, null);
        UUID second = lot(5, null);
        UUID sold = lot(5, null);
        shippedOrder(sold);
        UUID known = lot(3, "7");
        UUID lost = lot(1, null);
        call(post(STOCK + "/" + lost + "/status"), Map.of("status", "LOST"), 200);
        UUID priced = id(call(post("/api/v1/parts"), Map.of("ipn", "B-001", "name", "B",
                "metadata", Map.of("costPrice", 12.5, "sellingPrice", 20, "currency", "USD")), 201));
        UUID pricedLot = id(call(post(STOCK), Map.of("partId", priced, "locationId", location, "quantity", 2), 201));

        callAs(clerk, get(url), null, 403);
        JsonNode list = call(get(url), null, 200);
        assertThat(list).hasSize(2);
        JsonNode a = list.get(0);
        assertThat(a.get("partIpn").asText()).isEqualTo("A-001");
        assertThat(a.get("costPrice").isNull()).isTrue();
        assertThat(a.get("priceCurrency").asText()).isEqualTo("USD");
        assertThat(a.get("unitsInStock").decimalValue()).isEqualByComparingTo("15");
        assertThat(a.get("unitsSold").decimalValue()).isEqualByComparingTo("5");
        assertThat(a.get("stockItemIds")).hasSize(3);
        assertThat(list.get(1).get("costPrice").decimalValue()).isEqualByComparingTo("12.5");
        assertThat(list.get(1).get("sellingPrice").decimalValue()).isEqualByComparingTo("20");

        Map<String, Object> costA = Map.of("partId", part, "unitCost", 40, "stockItemIds", List.of(first, second, sold, known, lost));
        Map<String, Object> costB = Map.of("partId", priced, "unitCost", 13, "stockItemIds", List.of(pricedLot));
        Map<String, Object> wrongPart = Map.of("partId", part, "unitCost", 13, "stockItemIds", List.of(pricedLot));
        Map<String, Object> negative = Map.of("partId", priced, "unitCost", -1, "stockItemIds", List.of(pricedLot));
        callAs(clerk, post(url), Map.of("costs", List.of(costA), "reason", "Starting stock"), 403);
        call(post(url), Map.of("costs", List.of(costA), "reason", " "), 400);
        call(post(url), Map.of("costs", List.of(costA, negative), "reason", "Starting stock"), 400);
        call(post(url), Map.of("costs", List.of(costA, wrongPart), "reason", "Starting stock"), 400);
        call(post(url), Map.of("costs", List.of(costA, costA), "reason", "Starting stock"), 400);
        assertThat(call(get(url), null, 200)).hasSize(2);

        JsonNode result = call(post(url), Map.of("costs", List.of(costA, costB), "reason", "Starting stock"), 200);
        assertThat(result.get("saved").asInt()).isEqualTo(4);
        assertThat(result.get("skipped").asInt()).isEqualTo(2);
        assertThat(result.get("partPricesSaved").asInt()).isEqualTo(1);
        for (UUID lot : List.of(first, second, sold)) {
            assertCost(call(get(STOCK + "/" + lot), null, 200), "40");
        }
        assertCost(call(get(STOCK + "/" + known), null, 200), "7");
        assertCost(call(get(STOCK + "/" + pricedLot), null, 200), "13");
        assertThat(call(get(url), null, 200)).isEmpty();
        assertThat(costPrice(part)).isEqualByComparingTo("40");
        assertThat(costPrice(priced)).isEqualByComparingTo("12.5");
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'CORRECT_COST' and reason = 'Starting stock' "
                + "and entity_id in (?, ?, ?, ?)", Long.class, first, second, sold, pricedLot)).isEqualTo(4L);
    }

    @Test
    void missingCostsLeaveThePartPriceAloneWhenItShouldNotChange() throws Exception {
        String url = "/api/v1/stock/missing-costs";
        UUID lot = lot(1, null);
        Map<String, Object> free = Map.of("costs", List.of(Map.of("partId", part, "unitCost", 0, "stockItemIds", List.of(lot))), "reason", "Free");
        assertThat(call(post(url), free, 200).get("partPricesSaved").asInt()).isZero();
        assertCost(call(get(STOCK + "/" + lot), null, 200), "0");

        UUID next = lot(1, null);
        Map<String, Object> paid = Map.of("costs", List.of(Map.of("partId", part, "unitCost", 9, "stockItemIds", List.of(next))), "reason", "Bill");
        JsonNode result = callAs(tokenWith("STOCK:VIEW", "STOCK:COST"), post(url), paid, 200);
        assertThat(result.get("saved").asInt()).isEqualTo(1);
        assertThat(result.get("partPricesSaved").asInt()).isZero();
        assertThat(call(get("/api/v1/parts/" + part), null, 200).get("metadata").has("costPrice")).isFalse();

        UUID foreign = id(call(post("/api/v1/parts"), Map.of("ipn", "C-001", "name", "C", "metadata", Map.of("currency", "EUR")), 201));
        UUID foreignLot = id(call(post(STOCK), Map.of("partId", foreign, "locationId", location, "quantity", 1), 201));
        assertThat(call(get(url), null, 200).get(0).get("priceCurrency").asText()).isEqualTo("EUR");
        assertThat(call(post(url), Map.of("costs", List.of(Map.of("partId", foreign, "unitCost", 9, "stockItemIds", List.of(foreignLot))),
                "reason", "Bill"), 200).get("partPricesSaved").asInt()).isZero();
    }

    @Test
    void costFiguresShowTheAverageAndTheLastReceivedPurchase() throws Exception {
        String url = "/api/v1/parts/" + part + "/cost-figures";
        callAs(clerk, get(url), null, 403);
        call(get("/api/v1/parts/" + UUID.randomUUID() + "/cost-figures"), null, 404);
        JsonNode none = call(get(url), null, 200);
        assertThat(none.get("averageCost").isNull()).isTrue();
        assertThat(none.get("lastPurchase").isNull()).isTrue();

        lot(2, "100");
        lot(3, "200");
        lot(4, null);
        UUID lost = lot(1, "900");
        call(post(STOCK + "/" + lost + "/status"), Map.of("status", "LOST"), 200);
        shippedOrder(lot(5, "900"));
        JsonNode mixed = call(get(url), null, 200);
        assertThat(mixed.get("currency").asText()).isEqualTo("USD");
        assertThat(mixed.get("averageCost").decimalValue()).isEqualByComparingTo("160");
        assertThat(mixed.get("unitsWithCost").decimalValue()).isEqualByComparingTo("5");
        assertThat(mixed.get("unitsWithoutCost").decimalValue()).isEqualByComparingTo("4");
        assertThat(mixed.get("lastPurchase").isNull()).isTrue();

        lot(5, "0");
        assertThat(call(get(url), null, 200).get("averageCost").decimalValue()).isEqualByComparingTo("80");

        // 90 per pack after the line discount and 81 after the order discount, for 3 units.
        UUID supplier = id(call(post("/api/v1/companies"), Map.of("name", "Seller", "supplier", true, "currency", "USD"), 201));
        UUID supplierPart = id(call(post("/api/v1/supplier-parts"),
                Map.of("partId", part, "supplierId", supplier, "sku", "SKU-1", "packQuantity", 3), 201));
        UUID received = purchaseOrder(supplier, supplierPart, "100");
        assertThat(call(get(url), null, 200).get("lastPurchase").isNull()).isTrue();
        UUID line = UUID.fromString(call(get(PO + received), null, 200).get("lines").get(0).get("id").asText());
        call(post(PO + received + "/receive"), Map.of("lines",
                List.of(Map.of("lineItemId", line, "quantityPacks", 1, "locationId", location))), 200, 201);
        purchaseOrder(supplier, supplierPart, "500");

        JsonNode last = call(get(url), null, 200).get("lastPurchase");
        assertThat(last.get("unitCost").decimalValue()).isEqualByComparingTo("27");
        assertThat(last.get("unitCost").decimalValue()).isEqualByComparingTo(jdbc.queryForObject(
                "select purchase_price from stock_items where part_id = ? order by created_at desc limit 1", BigDecimal.class, part));
        assertThat(last.get("purchaseOrderId").asText()).isEqualTo(received.toString());
        assertThat(last.get("receivedOn").isNull()).isFalse();

        JsonNode withoutOrders = callAs(tokenWith("STOCK:VIEW", "STOCK:COST"), get(url), null, 200).get("lastPurchase");
        assertThat(withoutOrders.get("unitCost").decimalValue()).isEqualByComparingTo("27");
        assertThat(withoutOrders.get("purchaseOrderId").isNull()).isTrue();
        assertThat(withoutOrders.get("poReference").isNull()).isTrue();

        // An order received before the received value was recorded.
        jdbc.update("update purchase_order_line_items set received_value = null where id = ?", line);
        assertThat(call(get(url), null, 200).get("lastPurchase").get("unitCost").decimalValue()).isEqualByComparingTo("27");
    }

    /** A placed order of 2 packs with a line discount and an order discount of 10% each. */
    private UUID purchaseOrder(UUID supplier, UUID supplierPart, String price) throws Exception {
        UUID order = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "currency", "USD"), 201));
        call(post(PO + order + "/lines"), Map.of("supplierPartId", supplierPart, "quantity", 2, "unitPrice", price,
                "discountPercent", 10, "destinationLocationId", location), 200, 201);
        call(patch(PO + order + "/discount"), Map.of("discountType", "PERCENT", "discountValue", 10), 200);
        call(post(PO + order + "/place"), null, 200);
        return order;
    }

    private BigDecimal costPrice(UUID partId) throws Exception {
        return call(get("/api/v1/parts/" + partId), null, 200).get("metadata").get("costPrice").decimalValue();
    }

    @Test
    void usersWithoutCostPermissionCanSaveStockButNeverSeeOrEnterACost() throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("partId", part, "locationId", location, "quantity", 5));
        UUID unknown = id(callAs(clerk, post(STOCK), body, 201));
        body.put("purchasePrice", 9);
        callAs(clerk, post(STOCK), body, 403);

        UUID known = lot(5, "123.45");
        for (JsonNode response : List.of(
                callAs(clerk, get(STOCK), null, 200),
                callAs(clerk, get(STOCK + "/" + known), null, 200),
                callAs(clerk, post(STOCK + "/" + known + "/count"), Map.of("quantity", 6), 200),
                callAs(clerk, post(STOCK + "/" + known + "/split"), Map.of("splitQuantity", 1), 200),
                callAs(clerk, get(STOCK + "/" + known + "/tracking"), null, 200),
                callAs(clerk, get("/api/v1/parts/" + part + "/quick-summary").param("stockItemId", known.toString()), null, 200),
                callAs(clerk, post("/api/v1/barcode/scan"), Map.of("barcode", known.toString()), 200))) {
            assertThat(response.toString()).doesNotContain("123.45");
        }
        assertCost(call(get(STOCK + "/" + known), null, 200), "123.45");

        callAs(clerk, get(STOCK).param("costMissing", "true"), null, 403);
        JsonNode missing = call(get(STOCK).param("costMissing", "true"), null, 200).get("content");
        assertThat(missing).hasSize(1);
        assertThat(id(missing.get(0))).isEqualTo(unknown);
    }

    @Test
    void importAcceptsAnOptionalUnitCost() throws Exception {
        List<String> required = List.of("ipn", "quantity");
        Map<String, String> mapping = Map.of("ipn", "sku", "quantity", "qty", "unitCost", "cost");
        Map<String, Object> request = Map.of("columnMapping", mapping, "requiredFields", required);

        String bad = importSession("sku,qty,cost\nA-001,1,-5\nA-001,1,abc\nA-001,1,2\n");
        assertThat(call(post(bad + "/dry-run"), request, 200).get("invalidRows").asInt()).isEqualTo(2);

        String good = importSession("sku,qty,cost\nA-001,1,12.5\nA-001,2,\nA-001,3,0\n");
        assertThat(callAs(clerk, post(good + "/dry-run"), request, 200).get("invalidRows").asInt()).isEqualTo(2);
        call(post(good + "/commit"), request, 200);

        for (JsonNode lot : call(get(STOCK), null, 200).get("content")) {
            switch (lot.get("quantity").decimalValue().intValueExact()) {
                case 1 -> assertCost(lot, "12.5");
                case 2 -> assertThat(lot.get("purchasePrice").isNull()).isTrue();
                default -> assertCost(lot, "0");
            }
        }
    }

    @Test
    void counterReturnUsesTheOriginalCostOrTheCostTheUserEnters() throws Exception {
        assertThat(receiveCounterReturn(null, null).get("purchasePrice").isNull()).isTrue();
        assertCost(receiveCounterReturn(null, 7), "7");

        UUID sold = shippedOrder(lot(5, "40"));
        assertCost(receiveCounterReturn(sold, null), "40");

        UUID soldAtUnknownCost = shippedOrder(lot(5, null));
        assertThat(receiveCounterReturn(soldAtUnknownCost, null).get("purchasePrice").isNull()).isTrue();

        UUID mixed = shippedOrder(lot(5, "40"), lot(5, "60"));
        assertThat(receiveCounterReturn(mixed, null).get("purchasePrice").isNull()).isTrue();

        UUID rma = counterReturn(sold);
        UUID line = id(call(get(RMA + rma), null, 200).get("lines").get(0));
        Map<String, Object> withCost = Map.of("outcome", "RESTOCK", "quarantineLocationId", location, "unitCost", 9);
        call(post(RMA + rma + "/lines/" + line + "/receive"), withCost, 422);
        callAs(clerk, post(RMA + rma + "/lines/" + line + "/receive"), withCost, 403);
    }

    @Test
    void addedUnitsKeepTheLotCostUnlessTheUserEntersAnotherOne() throws Exception {
        UUID lot = lot(10, "100");
        String count = STOCK + "/" + lot + "/count";
        String add = STOCK + "/" + lot + "/add";
        assertCost(call(post(count), Map.of("quantity", 12), 200), "100");
        assertCost(call(post(add), Map.of("quantity", 4, "unitCost", 120), 200), "105");
        assertCost(call(post(count), Map.of("quantity", 32, "unitCost", 0), 200), "52.5");
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'ADD_UNITS_COST' and entity_id = ?",
                Long.class, lot)).isEqualTo(2L);

        callAs(clerk, post(add), Map.of("quantity", 1, "unitCost", 5), 403);
        callAs(clerk, post(count), Map.of("quantity", 40, "unitCost", 5), 403);
        call(post(count), Map.of("quantity", 5, "unitCost", 5), 422);
        call(post(STOCK + "/" + lot + "/remove"), Map.of("quantity", 1, "unitCost", 5), 422);

        UUID unknown = lot(10, null);
        call(post(STOCK + "/" + unknown + "/add"), Map.of("quantity", 1, "unitCost", 5), 422);
        assertThat(call(post(STOCK + "/" + unknown + "/add"), Map.of("quantity", 1), 200).get("purchasePrice").isNull()).isTrue();
        call(post(STOCK + "/" + unknown + "/count"), Map.of("quantity", 0), 200);
        assertCost(call(post(STOCK + "/" + unknown + "/add"), Map.of("quantity", 3, "unitCost", 5), 200), "5");
    }

    @Test
    void valuationCountsOwnedStockOnly() throws Exception {
        UUID main = lot(10, "3.333333");
        assertValuation("33.33", 1, 0);
        UUID second = id(call(post("/api/v1/stock-locations"), Map.of("name", "Second"), 201));
        call(post(STOCK + "/" + main + "/transfer"), Map.of("targetLocationId", second, "quantity", 3), 200);
        call(post(STOCK + "/" + main + "/split"), Map.of("splitQuantity", 1), 200);
        assertValuation("33.33", 3, 0);

        UUID quarantined = lot(1, "50");
        call(post(STOCK + "/" + quarantined + "/status"), Map.of("status", "QUARANTINED"), 200);
        lot(4, null);
        assertValuation("83.33", 5, 1);

        UUID sold = lot(5, "40");
        shippedOrder(sold);
        UUID lost = lot(1, "70");
        call(post(STOCK + "/" + lost + "/status"), Map.of("status", "LOST"), 200);
        assertValuation("83.33", 5, 1);

        callAs(clerk, get("/api/v1/stock/valuation"), null, 403);
        callAs(tokenWith("FINANCE:VIEW"), get("/api/v1/stock/valuation"), null, 200);
    }

    private void assertValuation(String value, int lots, int withoutCost) throws Exception {
        JsonNode valuation = call(get("/api/v1/stock/valuation"), null, 200);
        assertThat(valuation.get("totalValue").decimalValue()).isEqualByComparingTo(value);
        assertThat(valuation.get("lotCount").asInt()).isEqualTo(lots);
        assertThat(valuation.get("lotsWithoutCost").asInt()).isEqualTo(withoutCost);
        assertThat(valuation.get("currency").asText()).isEqualTo("USD");
    }

    @Test
    void importNeedsThePermissionsOfTheTargetScreen() throws Exception {
        String viewer = tokenWith("STOCK:VIEW", "PART:VIEW", "COMPANY:VIEW");
        for (String target : List.of("STOCK", "PART", "PART_PARAMETER", "BOM", "SUPPLIER_PART")) {
            callAs(viewer, upload(target), null, 403);
            call(upload(target), null, 201);
        }
        String session = importSession("sku,qty\nA-001,1\n");
        Map<String, Object> request = Map.of("columnMapping", Map.of("ipn", "sku", "quantity", "qty"), "requiredFields", List.of());
        callAs(viewer, post(session + "/dry-run"), request, 403);
        callAs(viewer, post(session + "/commit"), request, 403);
        callAs(tokenWith("PART:CREATE"), upload("PART"), null, 403);
        callAs(clerk, post(session + "/commit"), request, 200);
    }

    private String tokenWith(String... permissions) {
        return jwtTokenService.createTenantAccessToken(tenant.userId(), tenant.tenantId(), tenant.email(), "User", Set.of(permissions));
    }

    private static MockHttpServletRequestBuilder upload(String target) {
        return multipart("/api/v1/imports/sessions")
                .file(new MockMultipartFile("file", "rows.csv", "text/csv", "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8)))
                .param("targetType", target);
    }

    private void merge(UUID a, UUID b, String expectedMessage) throws Exception {
        assertThat(call(post(STOCK + "/merge"), Map.of("stockItemIds", List.of(a, b)), 422).toString()).contains(expectedMessage);
    }

    private UUID lot(int quantity, String unitCost) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("partId", part, "locationId", location, "quantity", quantity));
        if (unitCost != null) {
            body.put("purchasePrice", new BigDecimal(unitCost));
        }
        JsonNode created = call(post(STOCK), body, 201);
        if (unitCost == null) {
            assertThat(created.get("purchasePrice").isNull()).isTrue();
        }
        return id(created);
    }

    private UUID salesOrder() throws Exception {
        return id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer, "currency", "USD"), 201));
    }

    private UUID salesLine(UUID order, int quantity) throws Exception {
        return id(call(post(SO + order + "/lines"), Map.of("partId", part, "quantity", quantity, "salePrice", 100), 201)
                .get("lines").get(0));
    }

    private UUID allocate(UUID order, UUID line, UUID lot, int quantity) throws Exception {
        UUID shipment = id(call(post(SO + order + "/shipments"), Map.of("carrier", "Counter"), 201));
        call(post(SO + order + "/allocate"),
                Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", lot, "quantity", quantity), 201);
        return shipment;
    }

    private UUID shippedOrder(UUID... lots) throws Exception {
        UUID order = salesOrder();
        UUID line = salesLine(order, 5 * lots.length);
        for (UUID lot : lots) {
            UUID shipment = allocate(order, line, lot, 5);
            call(post(SO + order + "/shipments/" + shipment + "/complete"), Map.of(), 200);
        }
        return order;
    }

    private UUID counterReturn(UUID salesOrder) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("customerId", customer, "resolutionType", "REFUND"));
        if (salesOrder != null) {
            body.put("salesOrderId", salesOrder);
        }
        UUID rma = id(call(post("/api/v1/return-orders"), body, 201));
        call(post(RMA + rma + "/lines"), Map.of("partId", part, "quantity", 1, "unitCreditPrice", 100), 200, 201);
        return rma;
    }

    private JsonNode receiveCounterReturn(UUID salesOrder, Integer unitCost) throws Exception {
        UUID rma = counterReturn(salesOrder);
        JsonNode line = call(get(RMA + rma), null, 200).get("lines").get(0);
        assertThat(line.get("salesOrderLineItemId").isNull()).isEqualTo(salesOrder == null);
        Map<String, Object> body = new HashMap<>(Map.of("outcome", "RESTOCK", "quarantineLocationId", location));
        if (unitCost != null) {
            body.put("unitCost", unitCost);
        }
        JsonNode received = call(post(RMA + rma + "/lines/" + id(line) + "/receive"), body, 200);
        return call(get(STOCK + "/" + received.get("lines").get(0).get("stockItemId").asText()), null, 200);
    }

    private String importSession(String csv) throws Exception {
        var file = new MockMultipartFile("file", "stock.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        JsonNode session = call(multipart("/api/v1/imports/sessions").file(file).param("targetType", "STOCK"), null, 201);
        return "/api/v1/imports/sessions/" + session.get("sessionId").asText();
    }

    private static void assertCost(JsonNode lot, String expected) {
        assertThat(lot.get("purchasePrice").decimalValue()).isEqualByComparingTo(expected);
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asText());
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Object body, Integer... expectedStatuses) throws Exception {
        return callAs(owner, request, body, expectedStatuses);
    }

    private JsonNode callAs(String token, MockHttpServletRequestBuilder request, Object body, Integer... expectedStatuses) throws Exception {
        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        var response = mockMvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isIn((Object[]) expectedStatuses);
        return response.getContentAsString().isBlank() ? null : objectMapper.readTree(response.getContentAsString());
    }
}
