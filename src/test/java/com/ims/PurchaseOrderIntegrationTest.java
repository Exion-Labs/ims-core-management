package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.partner.application.CurrencyService;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.stock.application.StockReconciliationJob;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Milestone 4 Verification Suite:
 * - Create a Purchase Order in tenant base currency (USD), rejecting foreign currencies (422)
 * - Auto-price line items from SupplierPriceBreak with packQuantity conversion
 * - Place PO -> verifies PartStockSummary.onOrder increments
 * - Receive partial & full deliveries into warehouse bins -> converts packs to internal units,
 *   stamps purchasePrice + currency, moves quantities from onOrder to inStock with zero reconciliation drift
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class PurchaseOrderIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TenantProvisioningPort TenantProvisioningPort;

    @Autowired
    private CurrencyService currencyService;

    @Autowired
    private StockReconciliationJob reconciliationJob;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;

    @BeforeEach
    void setUp() {
        currencyService.ensureDefaultRatesSeeded();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = TenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Purchasing Corp " + suffix,
                "po-corp-" + suffix,
                "po-" + suffix + "@example.com",
                "Buyer",
                "Password123!",
                "USD",
                "UTC",
                "ENTERPRISE"
        ), true);
    }

    @Test
    void poPlacementPartialAndFullReceivingUpdatesStockAndOnOrderAtomically() throws Exception {
        // 1. Create Part, Warehouse Bin, Supplier (USD), SupplierPart (packQuantity = 500), PriceBreak (25.00 USD/pack)
        UUID partId = createPart("RES-001", "Resistor 1kOhm 0603");
        UUID binId = createLocation("Receiving Bin R1");
        UUID supplierId = createSupplier("EuroComponents GmbH", "USD");
        UUID spId = createSupplierPart(partId, supplierId, "EU-RES-1K-REEL", new BigDecimal("500"), "USD");

        mockMvc.perform(post("/api/v1/supplier-parts/" + spId + "/price-breaks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "minQuantity", 1,
                                "unitPrice", new BigDecimal("25.00"),
                                "currency", "USD"
                        ))))
                .andExpect(status().isCreated());

        // Creating a PO in a non-tenant currency (EUR on USD tenant) is rejected with 422
        mockMvc.perform(post("/api/v1/purchase-orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierId", supplierId,
                                "description", "Foreign Currency Attempt",
                                "currency", "EUR",
                                "destinationLocationId", binId
                        ))))
                .andExpect(status().isUnprocessableEntity());

        // 2. Create PO in USD -> reference PO-0001
        MvcResult poRes = mockMvc.perform(post("/api/v1/purchase-orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierId", supplierId,
                                "description", "Q4 Resistor Replenishment",
                                "currency", "USD",
                                "destinationLocationId", binId
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reference").value("PO-0001"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();
        UUID poId = UUID.fromString(objectMapper.readTree(poRes.getResponse().getContentAsString()).get("id").asText());

        // 3. Add line item: 4 packs (4 * 500 = 2,000 internal pcs), auto-priced at 25.00 USD/pack = 100.00 USD total
        MvcResult addLineRes = mockMvc.perform(post("/api/v1/purchase-orders/" + poId + "/lines")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierPartId", spId,
                                "quantity", 4
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalAmount").value(100.0))
                .andReturn();
        UUID lineId = UUID.fromString(objectMapper.readTree(addLineRes.getResponse().getContentAsString())
                .get("lines").get(0).get("id").asText());

        // 4. Place PO -> status becomes PLACED and PartStockSummary.onOrder becomes 2,000
        mockMvc.perform(post("/api/v1/purchase-orders/" + poId + "/place")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PLACED"));

        mockMvc.perform(get("/api/v1/parts/" + partId + "/stock-summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onOrder").value(2000.0))
                .andExpect(jsonPath("$.inStock").value(0.0));

        // 5. Partial receive: 1 pack (500 pcs) -> status IN_PROGRESS, inStock = 500, onOrder = 1,500
        mockMvc.perform(post("/api/v1/purchase-orders/" + poId + "/receive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "lines", List.of(Map.of(
                                        "lineItemId", lineId,
                                        "quantityPacks", 1,
                                        "locationId", binId,
                                        "batchCode", "LOT-EU-01"
                                ))
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderStatus").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.createdStockItems[0].quantity").value(500.0))
                .andExpect(jsonPath("$.createdStockItems[0].currency").value("USD"));

        mockMvc.perform(get("/api/v1/parts/" + partId + "/stock-summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inStock").value(500.0))
                .andExpect(jsonPath("$.onOrder").value(1500.0));

        // 6. Receive remaining 3 packs (1,500 pcs) -> status COMPLETE, inStock = 2,000, onOrder = 0
        mockMvc.perform(post("/api/v1/purchase-orders/" + poId + "/receive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "lines", List.of(Map.of(
                                        "lineItemId", lineId,
                                        "quantityPacks", 3,
                                        "locationId", binId,
                                        "batchCode", "LOT-EU-02"
                                ))
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderStatus").value("COMPLETE"));

        mockMvc.perform(get("/api/v1/parts/" + partId + "/stock-summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inStock").value(2000.0))
                .andExpect(jsonPath("$.onOrder").value(0.0));

        // 7. Verify printable PO document renders
        MvcResult docRes = mockMvc.perform(get("/api/v1/purchase-orders/" + poId + "/document")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(docRes.getResponse().getContentAsString()).contains("PO-0001", "EuroComponents GmbH", "EU-RES-1K-REEL");

        // 8. Verify zero reconciliation drift
        StockReconciliationJob.ReconciliationReport report = reconciliationJob.reconcileTenant(tenant.tenantId());
        assertThat(report.driftsFoundAndCorrected()).isZero();
    }

    @Test
    void lineAndOrderDiscountsProRateIntoSixDecimalStockCostAndLockAfterReceipt() throws Exception {
        UUID partId = createPart("CAP-001", "Capacitor 100nF 0402");
        UUID binId = createLocation("Receiving Bin D1");
        UUID supplierId = createSupplier("Discount Supply Co", "USD");
        UUID spId = createSupplierPart(partId, supplierId, "DSC-CAP-100N", new BigDecimal("5000"), "USD");

        // Create PO with 10% order-level discount
        MvcResult poRes = mockMvc.perform(post("/api/v1/purchase-orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierId", supplierId,
                                "currency", "USD",
                                "destinationLocationId", binId,
                                "discountType", "PERCENT",
                                "discountValue", new BigDecimal("10")
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.discountType").value("PERCENT"))
                .andExpect(jsonPath("$.discountValue").value(10.0))
                .andReturn();
        UUID poId = UUID.fromString(objectMapper.readTree(poRes.getResponse().getContentAsString()).get("id").asText());

        // Add line: 2 reels @ $100.00/reel with 20% line discount -> net $80/reel ($160 subtotal), then 10% PO discount -> $144.00 total
        // Effective unit price per reel = $72.00; per internal unit (5000/reel) = 72 / 5000 = 0.014400
        MvcResult addLineRes = mockMvc.perform(post("/api/v1/purchase-orders/" + poId + "/lines")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierPartId", spId,
                                "quantity", 2,
                                "unitPrice", new BigDecimal("100.00"),
                                "discountPercent", new BigDecimal("20")
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.grossSubtotal").value(200.0))
                .andExpect(jsonPath("$.lineDiscountTotal").value(40.0))
                .andExpect(jsonPath("$.subtotal").value(160.0))
                .andExpect(jsonPath("$.orderDiscountAmount").value(16.0))
                .andExpect(jsonPath("$.totalDiscountAmount").value(56.0))
                .andExpect(jsonPath("$.totalAmount").value(144.0))
                .andExpect(jsonPath("$.lines[0].effectiveUnitPrice").value(72.0))
                .andExpect(jsonPath("$.lines[0].effectiveInternalUnitCost").value(0.0144))
                .andReturn();
        UUID lineId = UUID.fromString(objectMapper.readTree(addLineRes.getResponse().getContentAsString())
                .get("lines").get(0).get("id").asText());

        // Update line discount before receiving: 25% line discount -> subtotal 150, 10% PO discount -> total 135, internal cost = 67.5 / 5000 = 0.013500
        mockMvc.perform(put("/api/v1/purchase-orders/" + poId + "/lines/" + lineId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "quantity", 2,
                                "unitPrice", new BigDecimal("100.00"),
                                "discountPercent", new BigDecimal("25")
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subtotal").value(150.0))
                .andExpect(jsonPath("$.totalAmount").value(135.0))
                .andExpect(jsonPath("$.lines[0].effectiveInternalUnitCost").value(0.0135));

        // Update PO header discount to 5% -> total = 150 - 7.50 = 142.50 -> effective/reel = 71.25 -> 71.25 / 5000 = 0.014250
        mockMvc.perform(patch("/api/v1/purchase-orders/" + poId + "/discount")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "discountType", "PERCENT",
                                "discountValue", new BigDecimal("5")
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalAmount").value(142.5))
                .andExpect(jsonPath("$.lines[0].effectiveInternalUnitCost").value(0.01425));

        // Place & receive 1 pack -> StockItem.purchasePrice must be 0.014250
        mockMvc.perform(post("/api/v1/purchase-orders/" + poId + "/place")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/purchase-orders/" + poId + "/receive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "lines", List.of(Map.of(
                                        "lineItemId", lineId,
                                        "quantityPacks", 1,
                                        "locationId", binId
                                ))
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.createdStockItems[0].purchasePrice").value(0.01425));

        // Editing PO order discount after partial receipt must fail with 409 Conflict
        mockMvc.perform(patch("/api/v1/purchase-orders/" + poId + "/discount")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "discountType", "NONE",
                                "discountValue", 0
                        ))))
                .andExpect(status().isConflict());
    }

    private UUID createPart(String ipn, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/parts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("ipn", ipn, "name", name))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createLocation(String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/stock-locations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "locationType", "BIN"))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createSupplier(String name, String currency) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name, "supplier", true, "defaultCurrency", currency
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createSupplierPart(UUID partId, UUID supplierId, String sku, BigDecimal packQty, String currency) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/supplier-parts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId, "supplierId", supplierId, "sku", sku,
                                "packQuantity", packQty, "currency", currency
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }
}
