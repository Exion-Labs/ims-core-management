package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.identity.spi.TenantProvisioningPort;
import com.ims.stock.application.StockReconciliationJob;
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
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ReturnAndRtvIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired StockReconciliationJob stockReconciliationJob;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private UUID tenantId;
    private String token;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Returns Corp " + suffix,
                "ret-corp-" + suffix,
                "ret-" + suffix + "@example.com",
                "Ops",
                "Password123!",
                "USD",
                "UTC",
                "ENTERPRISE"
        ), true);
        tenantId = tenant.tenantId();
        token = tenant.accessToken();
    }

    @Test
    void discountedPartialBatchReturnAndExchangeSettlements() throws Exception {
        UUID binA = createLocation("Main-Bin");
        UUID quarantine = createLocation("Quarantine-Bay");
        UUID partId = createSalablePart("RET-SENS-01", "Precision Sensor");
        UUID stockId = createStock(partId, binA, 20);
        UUID customerId = createCompany("Acme Robotics", true, false);

        // 1. Create SalesOrder with 10% line discount (100 * 0.9 = 90 net unit) and ship 10 of 20
        UUID soId = createSalesOrder(customerId, "USD");
        JsonNode soLine = addSalesOrderLine(soId, partId, 10, 100, 10);
        UUID soLineId = UUID.fromString(soLine.get("id").asText());
        UUID shipmentId = createShipment(soId);
        allocateStock(soId, soLineId, shipmentId, stockId, 10);
        JsonNode shippedSo = completeShipment(soId, shipmentId);

        // Allocation must now point to the split shipped child lot (10 units)
        UUID shippedChildStockId = UUID.fromString(
                shippedSo.get("lines").get(0).get("allocations").get(0).get("stockItemId").asText()
        );
        assertThat(shippedChildStockId).isNotEqualTo(stockId);

        // 2. Create RMA linked to SO, return 4 of the 10 shipped units
        MvcResult rmaRes = mockMvc.perform(post("/api/v1/return-orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", customerId,
                                "salesOrderId", soId,
                                "resolutionType", "REFUND"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID rmaId = UUID.fromString(objectMapper.readTree(rmaRes.getResponse().getContentAsString()).get("id").asText());

        MvcResult addLineRes = mockMvc.perform(post("/api/v1/return-orders/" + rmaId + "/lines")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "stockItemId", shippedChildStockId,
                                "quantity", 4
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.returnCreditTotal").value(360.0))
                .andExpect(jsonPath("$.remainingBalance").value(-360.0))
                .andReturn();
        UUID rmaLineId = UUID.fromString(
                objectMapper.readTree(addLineRes.getResponse().getContentAsString()).get("lines").get(0).get("id").asText()
        );

        // 3. Receive 4 units into Quarantine as RESTOCK (OK) -> partial batch split leaves 6 with customer, 14 in stock
        mockMvc.perform(post("/api/v1/return-orders/" + rmaId + "/lines/" + rmaLineId + "/receive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "quarantineLocationId", quarantine,
                                "outcome", "RESTOCK"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETE"));

        // Verify in_stock = 14 (10 remaining + 4 restocked) and customer lot = 6
        mockMvc.perform(get("/api/v1/parts/" + partId + "/stock-summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inStock").value(14));

        mockMvc.perform(get("/api/v1/stock-items/" + shippedChildStockId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quantity").value(6));

        // 4. Link upgrade replacement SO of 400.00 -> net balance = +40.00 -> collect top-up
        UUID replSoId = createSalesOrder(customerId, "USD");
        addSalesOrderLine(replSoId, partId, 4, 100, 0);

        mockMvc.perform(post("/api/v1/return-orders/" + rmaId + "/replacement-order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("existingSalesOrderId", replSoId))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.replacementOrderTotal").value(400.0))
                .andExpect(jsonPath("$.remainingBalance").value(40.0));

        // Over-collection blocked (422)
        mockMvc.perform(post("/api/v1/return-orders/" + rmaId + "/settlements")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "settlementType", "CUSTOMER_PAYMENT",
                                "amount", 50,
                                "paymentMethod", "CASH"
                        ))))
                .andExpect(status().isUnprocessableEntity());

        // Exact 40.00 top-up settles RMA
        mockMvc.perform(post("/api/v1/return-orders/" + rmaId + "/settlements")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "settlementType", "CUSTOMER_PAYMENT",
                                "amount", 40,
                                "paymentMethod", "CARD",
                                "reference", "TXN-1001"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.remainingBalance").value(0.0))
                .andExpect(jsonPath("$.settlementStatus").value("SETTLED"));

        var report = stockReconciliationJob.reconcileTenant(tenantId);
        assertThat(report.driftsFoundAndCorrected()).isZero();
    }

    @Test
    void walkInCounterReturnAndDamagedRmaToSupplierRtvMixedFlow() throws Exception {
        UUID binA = createLocation("Bin-A");
        UUID quarantine = createLocation("Quarantine-Bay");
        UUID partId = createSalablePart("RTV-PART-01", "Valve Assembly");
        UUID customerId = createCompany("Walk-In Buyer", true, false);
        UUID supplierId = createCompany("Valve Co Supplier", false, true);

        // 1. Walk-in Counter RMA (no StockItem, no SO)
        MvcResult rmaRes = mockMvc.perform(post("/api/v1/return-orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", customerId,
                                "resolutionType", "STORE_CREDIT"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID rmaId = UUID.fromString(objectMapper.readTree(rmaRes.getResponse().getContentAsString()).get("id").asText());

        MvcResult lineRes = mockMvc.perform(post("/api/v1/return-orders/" + rmaId + "/lines")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "quantity", 5,
                                "unitCreditPrice", 25.00
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.returnCreditTotal").value(125.0))
                .andReturn();
        UUID rmaLineId = UUID.fromString(
                objectMapper.readTree(lineRes.getResponse().getContentAsString()).get("lines").get(0).get("id").asText()
        );

        // Receive counter return as DAMAGED into Quarantine -> creates new DAMAGED StockItem (in_stock = 0)
        MvcResult recvRes = mockMvc.perform(post("/api/v1/return-orders/" + rmaId + "/lines/" + rmaLineId + "/receive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "quarantineLocationId", quarantine,
                                "outcome", "DAMAGED"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        UUID damagedStockId = UUID.fromString(
                objectMapper.readTree(recvRes.getResponse().getContentAsString()).get("lines").get(0).get("stockItemId").asText()
        );

        // 2. Create 1-click Supplier RTV (MIXED: 3 replaced + 2 credited @ 20.00 = 40.00 debit)
        MvcResult rtvRes = mockMvc.perform(post("/api/v1/purchase-return-orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierId", supplierId,
                                "resolutionType", "MIXED",
                                "currency", "USD",
                                "lines", List.of(Map.of(
                                        "stockItemId", damagedStockId,
                                        "quantity", 5,
                                        "unitDebitPrice", 20.0,
                                        "expectedReplacementQty", 3,
                                        "sourceReturnOrderLineId", rmaLineId,
                                        "reason", "Defective batch"
                                ))
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalReturnValue").value(100.0))
                .andExpect(jsonPath("$.expectedReplacementValue").value(60.0))
                .andExpect(jsonPath("$.expectedFinancialDebitTotal").value(40.0))
                .andReturn();
        JsonNode rtvNode = objectMapper.readTree(rtvRes.getResponse().getContentAsString());
        UUID rtvId = UUID.fromString(rtvNode.get("id").asText());
        UUID rtvLineId = UUID.fromString(rtvNode.get("lines").get(0).get("id").asText());

        // Verify bidirectional RMA -> RTV link
        mockMvc.perform(get("/api/v1/return-orders/" + rmaId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].linkedRtv.rtvId").value(rtvId.toString()));

        // 3. Ship RTV to supplier (in_stock must remain 0, not go negative!)
        mockMvc.perform(post("/api/v1/purchase-return-orders/" + rtvId + "/ship")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("carrier", "DHL", "trackingNumber", "DHL-999"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED"));

        // 4. Receive 3 replacement units into Bin-A -> in_stock becomes 3
        mockMvc.perform(post("/api/v1/purchase-return-orders/" + rtvId + "/receive-replacements")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "lines", List.of(Map.of(
                                        "lineItemId", rtvLineId,
                                        "quantity", 3,
                                        "locationId", binA
                                ))
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));

        // 5. Record Supplier Credit Note of 40.00 -> RTV auto-completes!
        mockMvc.perform(post("/api/v1/purchase-return-orders/" + rtvId + "/settlements")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "settlementType", "SUPPLIER_CREDIT_NOTE",
                                "amount", 40.0,
                                "reference", "CN-SUP-40"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("COMPLETE"))
                .andExpect(jsonPath("$.settlementStatus").value("SETTLED"))
                .andExpect(jsonPath("$.remainingDebitBalance").value(0.0));

        mockMvc.perform(get("/api/v1/parts/" + partId + "/stock-summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inStock").value(3));

        var report = stockReconciliationJob.reconcileTenant(tenantId);
        assertThat(report.driftsFoundAndCorrected()).isZero();
    }

    private UUID createLocation(String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/stock-locations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "locationType", "BIN", "structural", false))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createSalablePart(String ipn, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/parts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("ipn", ipn, "name", name, "salable", true, "active", true))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createStock(UUID partId, UUID locationId, double qty) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/stock-items")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "locationId", locationId,
                                "quantity", BigDecimal.valueOf(qty),
                                "status", "OK"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createCompany(String name, boolean customer, boolean supplier) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "customer", customer,
                                "supplier", supplier
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createSalesOrder(UUID customerId, String currency) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/sales-orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("customerId", customerId, "currency", currency))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private JsonNode addSalesOrderLine(UUID soId, UUID partId, double qty, double price, double discountPct) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/sales-orders/" + soId + "/lines")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "quantity", qty,
                                "salePrice", price,
                                "discountPercent", discountPct
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode lines = objectMapper.readTree(res.getResponse().getContentAsString()).get("lines");
        return lines.get(lines.size() - 1);
    }

    private UUID createShipment(UUID soId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/sales-orders/" + soId + "/shipments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private void allocateStock(UUID soId, UUID lineId, UUID shipmentId, UUID stockId, double qty) throws Exception {
        mockMvc.perform(post("/api/v1/sales-orders/" + soId + "/allocate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "lineItemId", lineId,
                                "shipmentId", shipmentId,
                                "stockItemId", stockId,
                                "quantity", qty
                        ))))
                .andExpect(status().isCreated());
    }

    private JsonNode completeShipment(UUID soId, UUID shipmentId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/sales-orders/" + soId + "/shipments/" + shipmentId + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }
}
