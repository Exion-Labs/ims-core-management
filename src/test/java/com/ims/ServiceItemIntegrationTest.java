package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.catalog.application.PartService;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.config.tenant.TenantContext;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Story 12, Phase 1: GOODS / SERVICE item types and service delivery on sales orders. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ServiceItemIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired PartService partService;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;

    @BeforeEach
    void setUp() {
        tenant = registerTenant();
    }

    @Test
    void serviceIsCreatedWithTypeSpecificDefaultsAndFilteredByType() throws Exception {
        JsonNode haircut = createService("HC-001", "Haircut");
        createGoods("SH-001", "Shampoo");

        assertThat(haircut.get("itemType").asText()).isEqualTo("SERVICE");
        assertThat(haircut.get("virtual").asBoolean()).isTrue();
        assertThat(haircut.get("purchaseable").asBoolean()).isFalse();
        assertThat(haircut.get("component").asBoolean()).isFalse();
        assertThat(haircut.get("unit").asText()).isEqualTo("service");
        assertThat(haircut.get("serviceDurationMins").asInt()).isEqualTo(45);
        assertThat(haircut.get("serviceBufferMins").asInt()).isEqualTo(10);

        assertThat(partIpns("itemType=SERVICE")).containsExactly("HC-001");
        assertThat(partIpns("itemType=GOODS")).containsExactly("SH-001");
        assertThat(partIpns("lowStock=true")).containsExactly("SH-001");
        call(get("/api/v1/parts?itemType=OTHER"), null, 400);
    }

    @Test
    void legacyVirtualFlagMapsToServiceAndConflictsAreRejected() throws Exception {
        JsonNode legacy = call(post("/api/v1/parts"), Map.of(
                "ipn", "LG-001", "name", "Legacy", "virtual", true, "component", true, "minimumStock", 5), 201);
        assertThat(legacy.get("itemType").asText()).isEqualTo("SERVICE");
        assertThat(legacy.get("minimumStock").decimalValue()).isEqualByComparingTo("0");

        call(post("/api/v1/parts"), Map.of("ipn", "LG-002", "name", "X", "virtual", false, "itemType", "SERVICE"), 400);
        call(post("/api/v1/parts"), Map.of("ipn", "LG-003", "name", "X", "serviceDurationMins", 30), 400);
        call(post("/api/v1/parts"), Map.of("ipn", "LG-004", "name", "X", "itemType", "SERVICE", "trackable", true), 422);
    }

    @Test
    void servicesCannotHoldStockHaveSuppliersOrBeAllocated() throws Exception {
        UUID service = id(createService("HC-001", "Haircut"));
        UUID goods = id(createGoods("SH-001", "Shampoo"));
        UUID location = createLocation();

        call(post("/api/v1/stock-items"), Map.of("partId", service, "locationId", location, "quantity", 1), 422);

        UUID supplier = id(call(post("/api/v1/companies"), Map.of("name", "Supplier", "supplier", true), 201));
        call(post("/api/v1/supplier-parts"), Map.of("partId", service, "supplierId", supplier, "sku", "S-1"), 422);

        UUID stock = createStock(goods, location, 5);
        UUID order = createOrder();
        UUID line = addLine(order, service, 1);
        call(post("/api/v1/sales-orders/" + order + "/allocate"),
                Map.of("lineItemId", line, "stockItemId", stock, "quantity", 1), 422);
    }

    @Test
    void goodsConvertToServiceOnlyWithoutStockAndServicesNeverConvertBack() throws Exception {
        UUID stocked = id(createGoods("GD-001", "Stocked"));
        UUID empty = id(createGoods("GD-002", "Empty"));
        createStock(stocked, createLocation(), 3);

        call(put("/api/v1/parts/" + stocked), Map.of("itemType", "SERVICE"), 422);

        JsonNode converted = call(put("/api/v1/parts/" + empty),
                Map.of("itemType", "SERVICE", "serviceDurationMins", 60), 200);
        assertThat(converted.get("itemType").asText()).isEqualTo("SERVICE");
        assertThat(converted.get("purchaseable").asBoolean()).isFalse();

        call(put("/api/v1/parts/" + empty), Map.of("itemType", "GOODS"), 422);
        // An unrelated edit keeps the type and the duration.
        JsonNode renamed = call(put("/api/v1/parts/" + empty), Map.of("name", "Facial"), 200);
        assertThat(renamed.get("itemType").asText()).isEqualTo("SERVICE");
        assertThat(renamed.get("serviceDurationMins").asInt()).isEqualTo(60);
    }

    @Test
    void goodsOnUnreceivedPurchaseOrderCannotConvertToService() throws Exception {
        UUID goods = id(createGoods("GD-001", "Ordered"));
        UUID supplier = id(call(post("/api/v1/companies"),
                Map.of("name", "Supplier", "supplier", true, "currency", "USD"), 201));
        UUID supplierPart = id(call(post("/api/v1/supplier-parts"),
                Map.of("partId", goods, "supplierId", supplier, "sku", "S-1"), 201));
        UUID order = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "currency", "USD"), 201));
        call(post("/api/v1/purchase-orders/" + order + "/lines"),
                Map.of("supplierPartId", supplierPart, "quantity", 2, "unitPrice", 5), 201);

        // Still PENDING, so nothing is counted as on order yet.
        JsonNode rejected = call(put("/api/v1/parts/" + goods), Map.of("itemType", "SERVICE"), 422);
        assertThat(rejected.toString()).contains("ITEM_HAS_OPEN_PURCHASE_ORDERS");

        call(post("/api/v1/purchase-orders/" + order + "/cancel"), null, 200);
        call(put("/api/v1/parts/" + goods), Map.of("itemType", "SERVICE"), 200);
    }

    @Test
    void mixedOrderCompletesOnlyWhenGoodsShippedAndServicesDeliveredInEitherSequence() throws Exception {
        UUID service = id(createService("HC-001", "Haircut"));
        UUID goods = id(createGoods("SH-001", "Shampoo"));
        UUID stock = createStock(goods, createLocation(), 10);

        for (boolean servicesFirst : new boolean[]{true, false}) {
            UUID order = createOrder();
            addLine(order, service, 1);
            UUID goodsLine = addLine(order, goods, 2);
            call(post("/api/v1/sales-orders/" + order + "/deliver-services"), null, 422);
            call(post("/api/v1/sales-orders/" + order + "/issue"), null, 200);

            JsonNode afterFirst = servicesFirst ? deliver(order) : ship(order, goodsLine, stock, 2);
            assertThat(afterFirst.get("status").asText()).isEqualTo("IN_PROGRESS");
            JsonNode afterSecond = servicesFirst ? ship(order, goodsLine, stock, 2) : deliver(order);
            assertThat(afterSecond.get("status").asText()).isEqualTo("SHIPPED");
        }
    }

    @Test
    void serviceOnlyOrderCompletesAndDeliveryCanBeUndone() throws Exception {
        UUID service = id(createService("HC-001", "Haircut"));
        UUID order = createOrder();
        addLine(order, service, 1);
        call(post("/api/v1/sales-orders/" + order + "/issue"), null, 200);

        JsonNode done = deliver(order);
        assertThat(done.get("status").asText()).isEqualTo("SHIPPED");
        assertThat(done.get("lines").get(0).get("itemType").asText()).isEqualTo("SERVICE");
        assertThat(done.get("shipments")).isEmpty();
        call(post("/api/v1/sales-orders/" + order + "/deliver-services"), null, 422);

        call(post("/api/v1/sales-orders/" + order + "/undo-service-delivery"), Map.of("reason", " "), 400);
        JsonNode undone = call(post("/api/v1/sales-orders/" + order + "/undo-service-delivery"),
                Map.of("reason", "Billed in error"), 200);
        assertThat(undone.get("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(undone.get("lines").get(0).get("shipped").decimalValue()).isEqualByComparingTo("0");
        assertThat(undone.get("shipmentDate").isNull()).isTrue();
    }

    @Test
    void importHonorsItemTypeAndKeepsExistingTypeWhenColumnIsAbsent() throws Exception {
        TenantContext.callUncheckedAs(tenant.tenantId(), () -> {
            Map<String, String> row = new HashMap<>(Map.of(
                    "ipn", "FC-001", "name", "Facial", "itemType", "service", "serviceDurationMins", "60"));
            assertThat(partService.validatePartImportRow(row)).isEmpty();
            assertThat(partService.commitImportedPartRow(row)).isTrue();
            assertThat(partService.commitImportedPartRow(Map.of("ipn", "FC-001", "name", "Deep Facial"))).isTrue();
            assertThat(partService.validatePartImportRow(Map.of("ipn", "FC-002", "name", "X", "itemType", "BAD"))).hasSize(1);
            assertThat(partService.validatePartImportRow(Map.of(
                    "ipn", "FC-002", "name", "X", "itemType", "SERVICE", "serviceDurationMins", "abc"))).hasSize(1);
            return null;
        });
        JsonNode facial = call(get("/api/v1/parts?itemType=SERVICE"), null, 200).get("content").get(0);
        assertThat(facial.get("name").asText()).isEqualTo("Deep Facial");
        assertThat(facial.get("salable").asBoolean()).isTrue();
        assertThat(facial.get("serviceDurationMins").asInt()).isEqualTo(60);
    }

    @Test
    void anotherTenantCannotDeliverServicesOnTheOrder() throws Exception {
        UUID service = id(createService("HC-001", "Haircut"));
        UUID order = createOrder();
        addLine(order, service, 1);
        call(post("/api/v1/sales-orders/" + order + "/issue"), null, 200);

        tenant = registerTenant();
        call(post("/api/v1/sales-orders/" + order + "/deliver-services"), null, 404);
        assertThat(partIpns("itemType=SERVICE")).isEmpty();
    }

    private TenantProvisioningPort.AuthTokensResponse registerTenant() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Salon " + suffix, "salon-" + suffix, "salon-" + suffix + "@example.com", "Owner",
                "Password123!", "USD", "UTC", "ENTERPRISE"), true);
    }

    private JsonNode createService(String ipn, String name) throws Exception {
        return call(post("/api/v1/parts"), Map.of("ipn", ipn, "name", name, "itemType", "SERVICE",
                "salable", true, "serviceDurationMins", 45, "serviceBufferMins", 10), 201);
    }

    private JsonNode createGoods(String ipn, String name) throws Exception {
        return call(post("/api/v1/parts"), Map.of("ipn", ipn, "name", name, "salable", true), 201);
    }

    private UUID createLocation() throws Exception {
        return id(call(post("/api/v1/stock-locations"), Map.of("name", "Loc-" + UUID.randomUUID()), 201));
    }

    private UUID createStock(UUID part, UUID location, int quantity) throws Exception {
        return id(call(post("/api/v1/stock-items"),
                Map.of("partId", part, "locationId", location, "quantity", quantity, "status", "OK"), 201));
    }

    private UUID createOrder() throws Exception {
        UUID customer = id(call(post("/api/v1/companies"),
                Map.of("name", "Client " + UUID.randomUUID(), "customer", true, "currency", "USD"), 201));
        return id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer, "currency", "USD"), 201));
    }

    private UUID addLine(UUID order, UUID part, int quantity) throws Exception {
        JsonNode view = call(post("/api/v1/sales-orders/" + order + "/lines"),
                Map.of("partId", part, "quantity", quantity, "salePrice", 25), 201);
        for (JsonNode line : view.get("lines")) {
            if (line.get("partId").asText().equals(part.toString())) {
                return id(line);
            }
        }
        throw new AssertionError("Line not found");
    }

    private JsonNode deliver(UUID order) throws Exception {
        return call(post("/api/v1/sales-orders/" + order + "/deliver-services"), null, 200);
    }

    private JsonNode ship(UUID order, UUID line, UUID stock, int quantity) throws Exception {
        UUID shipment = id(call(post("/api/v1/sales-orders/" + order + "/shipments"), Map.of("carrier", "Counter"), 201));
        call(post("/api/v1/sales-orders/" + order + "/allocate"),
                Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", stock, "quantity", quantity), 201);
        return call(post("/api/v1/sales-orders/" + order + "/shipments/" + shipment + "/complete"), Map.of(), 200);
    }

    private List<String> partIpns(String query) throws Exception {
        return call(get("/api/v1/parts?" + query), null, 200).get("content").findValuesAsText("ipn");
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
