package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.identity.spi.TenantProvisioningPort;
import com.ims.partner.application.CurrencyService;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class PartQuickSummaryIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TenantProvisioningPort tenantProvisioningPort;

    @Autowired
    private CurrencyService currencyService;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;

    @BeforeEach
    void setUp() {
        currencyService.ensureDefaultRatesSeeded();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Summary Corp " + suffix,
                "sum-corp-" + suffix,
                "owner-" + suffix + "@example.com",
                "Owner User",
                "SecretPass123!",
                "LKR",
                "UTC",
                "ENTERPRISE"
        ), true);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder authed(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req
    ) {
        return req.header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                .contentType(MediaType.APPLICATION_JSON);
    }

    @Test
    void returnsPackAutoPriceStockBinsAndPurchaseHistory() throws Exception {
        // 1. Create Part
        MvcResult partRes = mockMvc.perform(authed(post("/api/v1/parts"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ipn", "EL-101",
                                "name", "Barcode Scanner",
                                "unit", "pcs",
                                "minimumStock", 50,
                                "purchaseable", true,
                                "salable", true
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String partId = objectMapper.readTree(partRes.getResponse().getContentAsString()).get("id").asText();

        // 2. Create Supplier
        MvcResult supRes = mockMvc.perform(authed(post("/api/v1/companies"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "MedCore Distributors",
                                "supplier", true
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String supplierId = objectMapper.readTree(supRes.getResponse().getContentAsString()).get("id").asText();

        // 3. Create SupplierPart with packQuantity=10 and tiered price breaks (1+ -> 450, 10+ -> 400)
        MvcResult spRes = mockMvc.perform(authed(post("/api/v1/supplier-parts"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "supplierId", supplierId,
                                "sku", "SUP-EL-101",
                                "packQuantity", 10,
                                "moq", 1,
                                "multiple", 1,
                                "currency", "LKR"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String spId = objectMapper.readTree(spRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(authed(post("/api/v1/supplier-parts/" + spId + "/price-breaks"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "minQuantity", 1,
                                "unitPrice", 450,
                                "currency", "LKR"
                        ))))
                .andExpect(status().isCreated());
        mockMvc.perform(authed(post("/api/v1/supplier-parts/" + spId + "/price-breaks"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "minQuantity", 10,
                                "unitPrice", 400,
                                "currency", "LKR"
                        ))))
                .andExpect(status().isCreated());

        // 4. Create Location & Stock Item (20 pcs)
        MvcResult locRes = mockMvc.perform(authed(post("/api/v1/stock-locations"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Bin A1",
                                "locationType", "BIN"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String locId = objectMapper.readTree(locRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(authed(post("/api/v1/stock-items"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "locationId", locId,
                                "quantity", 20,
                                "status", "OK"
                        ))))
                .andExpect(status().isCreated());

        // 5. Create PO + Add Line (420 with 10% discount -> netPackPrice = 378)
        MvcResult poRes = mockMvc.perform(authed(post("/api/v1/purchase-orders"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierId", supplierId,
                                "currency", "LKR"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String poId = objectMapper.readTree(poRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(authed(post("/api/v1/purchase-orders/" + poId + "/lines"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierPartId", spId,
                                "quantity", 2,
                                "unitPrice", 420,
                                "discountPercent", 10
                        ))))
                .andExpect(status().isCreated());

        // 6. Verify quick-summary at quantity=1 (tier 450)
        mockMvc.perform(authed(get("/api/v1/parts/" + partId + "/quick-summary")
                        .param("supplierPartId", spId)
                        .param("supplierId", supplierId)
                        .param("quantity", "1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ipn").value("EL-101"))
                .andExpect(jsonPath("$.lowStock").value(true))
                .andExpect(jsonPath("$.stock.availableStock").value(20))
                .andExpect(jsonPath("$.topLocations[0].locationName").value("Bin A1"))
                .andExpect(jsonPath("$.topLocations[0].quantity").value(20))
                .andExpect(jsonPath("$.selectedSupplierPart.resolvedAutoPackPrice").value(450))
                .andExpect(jsonPath("$.selectedSupplierPart.resolvedAutoInternalUnitPrice").value(45))
                .andExpect(jsonPath("$.selectedSupplierPart.autoPriceSource").value("PRICE_BREAK"))
                .andExpect(jsonPath("$.recentPurchases[0].sameSupplier").value(true))
                .andExpect(jsonPath("$.recentPurchases[0].netPackPrice").value(378));

        // 7. Verify quick-summary at quantity=10 (tier 400)
        mockMvc.perform(authed(get("/api/v1/parts/" + partId + "/quick-summary")
                        .param("supplierPartId", spId)
                        .param("quantity", "10")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectedSupplierPart.resolvedAutoPackPrice").value(400))
                .andExpect(jsonPath("$.selectedSupplierPart.resolvedAutoInternalUnitPrice").value(40));
    }

    @Test
    void fallsBackToLowestPriceBreakWhenQuantityBelowAllTiers() throws Exception {
        MvcResult partRes = mockMvc.perform(authed(post("/api/v1/parts"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ipn", "EL-102",
                                "name", "Thermal Label",
                                "unit", "pcs",
                                "purchaseable", true
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String partId = objectMapper.readTree(partRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult supRes = mockMvc.perform(authed(post("/api/v1/companies"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Label Co",
                                "supplier", true
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String supplierId = objectMapper.readTree(supRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult spRes = mockMvc.perform(authed(post("/api/v1/supplier-parts"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "supplierId", supplierId,
                                "sku", "SUP-EL-102",
                                "packQuantity", 10,
                                "moq", 5,
                                "multiple", 1,
                                "currency", "LKR"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String spId = objectMapper.readTree(spRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(authed(post("/api/v1/supplier-parts/" + spId + "/price-breaks"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "minQuantity", 5,
                                "unitPrice", 500,
                                "currency", "LKR"
                        ))))
                .andExpect(status().isCreated());
        mockMvc.perform(authed(post("/api/v1/supplier-parts/" + spId + "/price-breaks"))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "minQuantity", 20,
                                "unitPrice", 400,
                                "currency", "LKR"
                        ))))
                .andExpect(status().isCreated());

        // Omit quantity (defaults to 1, below minQuantity=5) -> falls back to lowest break (5 -> 500)
        mockMvc.perform(authed(get("/api/v1/parts/" + partId + "/quick-summary")
                        .param("supplierPartId", spId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectedSupplierPart.autoPriceSource").value("PRICE_BREAK"))
                .andExpect(jsonPath("$.selectedSupplierPart.matchedMinQuantity").value(5))
                .andExpect(jsonPath("$.selectedSupplierPart.resolvedAutoPackPrice").value(500))
                .andExpect(jsonPath("$.selectedSupplierPart.resolvedAutoInternalUnitPrice").value(50));
    }
}
