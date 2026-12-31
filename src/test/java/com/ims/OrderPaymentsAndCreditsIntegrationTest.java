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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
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

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class OrderPaymentsAndCreditsIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private UUID tenantId;
    private String token;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Credit Ledger Corp " + suffix,
                "credit-corp-" + suffix,
                "credit-" + suffix + "@example.com",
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
    void creditTermsCreditLimitAndCreditHold() throws Exception {
        UUID bin = createLocation("Main-Bin");
        UUID partId = createPart("CRD-001", "Controller Board", true, true);
        UUID stockId = createStock(partId, bin, 20);

        UUID customerId = createCompany("Apex Credit Co", true, false, "NET_30", new BigDecimal("1000"), false, null);

        // A draft may exceed the $1,000 credit limit; its credit days have not started
        JsonNode so = createSalesOrder(customerId, null, null);
        UUID soId = UUID.fromString(so.get("id").asText());
        assertThat(so.get("paymentTerms").asText()).isEqualTo("NET_30");
        assertThat(so.get("dueDate").isNull()).isTrue();

        JsonNode line = addSalesOrderLine(soId, partId, 15, 100);
        UUID lineId = UUID.fromString(line.get("id").asText());
        UUID shipmentId = createShipment(soId);
        allocateStock(soId, lineId, shipmentId, stockId, 15);

        mockMvc.perform(get("/api/v1/sales-orders/customer-summary/{id}", customerId).headers(authHeaders()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.creditLimitExceeded").value(true))
                .andExpect(jsonPath("$.netExposureInCustomerCurrency").value(1500.0));

        // Toggle creditHold = true -> blocks new SO creation and unpaid shipment completion
        updateCompanyCredit(customerId, "Apex Credit Co", "NET_30", new BigDecimal("1000"), true, "Overdue balance");

        mockMvc.perform(post("/api/v1/sales-orders")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("customerId", customerId))))
                .andExpect(status().isUnprocessableEntity());

        mockMvc.perform(post("/api/v1/sales-orders/{id}/shipments/{shpId}/complete", soId, shipmentId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity());

        // Lift creditHold -> the credit limit still applies until the credit is approved
        updateCompanyCredit(customerId, "Apex Credit Co", "NET_30", new BigDecimal("1000"), false, null);
        mockMvc.perform(post("/api/v1/sales-orders/{id}/shipments/{shpId}/complete", soId, shipmentId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CREDIT_LIMIT_EXCEEDED"));
        mockMvc.perform(post("/api/v1/sales-orders/{id}/credit-approval", soId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Approved by the owner"))))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/sales-orders/{id}/shipments/{shpId}/complete", soId, shipmentId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED"))
                .andExpect(jsonPath("$.paymentStatus").value("UNPAID"));
    }

    @Test
    void lumpSumReceiptAutoFifoAdvanceAndBounceVoid() throws Exception {
        UUID partId = createPart("FIF-001", "Relay Module", true, true);
        UUID customerId = createCompany("Bulk Payer Ltd", true, false, "NET_30", null, false, null);

        UUID so1 = UUID.fromString(createSalesOrder(customerId, "CUSTOM", LocalDate.now().plusDays(5)).get("id").asText());
        addSalesOrderLine(so1, partId, 4, 100); // $400
        UUID so2 = UUID.fromString(createSalesOrder(customerId, "CUSTOM", LocalDate.now().plusDays(15)).get("id").asText());
        addSalesOrderLine(so2, partId, 6, 100); // $600
        UUID so3 = UUID.fromString(createSalesOrder(customerId, "CUSTOM", LocalDate.now().plusDays(30)).get("id").asText());
        addSalesOrderLine(so3, partId, 5, 100); // $500

        // 1. $1,200 lump-sum check -> $400 SO1 PAID, $600 SO2 PAID, $200 SO3 PARTIALLY_PAID ($300 due)
        MvcResult rcpt1Res = mockMvc.perform(post("/api/v1/sales-orders/customer-receipts")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", customerId,
                                "amount", 1200,
                                "currency", "USD",
                                "paymentMethod", "CHECK",
                                "reference", "CHK-1001"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.unappliedAmount").value(0))
                .andReturn();
        UUID rcpt1Id = UUID.fromString(objectMapper.readTree(rcpt1Res.getResponse().getContentAsString()).get("id").asText());

        mockMvc.perform(get("/api/v1/sales-orders/{id}", so1).headers(authHeaders()))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.balanceDue").value(0));
        mockMvc.perform(get("/api/v1/sales-orders/{id}", so2).headers(authHeaders()))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"));
        mockMvc.perform(get("/api/v1/sales-orders/{id}", so3).headers(authHeaders()))
                .andExpect(jsonPath("$.paymentStatus").value("PARTIALLY_PAID"))
                .andExpect(jsonPath("$.balanceDue").value(300));

        // 2. Second $500 receipt -> settles remaining $300 on SO3, leaves $200 unapplied advance
        mockMvc.perform(post("/api/v1/sales-orders/customer-receipts")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", customerId,
                                "amount", 500,
                                "currency", "USD",
                                "paymentMethod", "BANK_TRANSFER",
                                "reference", "WIRE-2002"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.unappliedAmount").value(200));

        // Redeem $200 CUSTOMER_ADVANCE on SO4
        UUID so4 = UUID.fromString(createSalesOrder(customerId, null, null).get("id").asText());
        addSalesOrderLine(so4, partId, 5, 100); // $500
        mockMvc.perform(post("/api/v1/sales-orders/{id}/payments", so4)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "amount", 200,
                                "paymentMethod", "CUSTOMER_ADVANCE"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentStatus").value("PARTIALLY_PAID"))
                .andExpect(jsonPath("$.balanceDue").value(300));

        // 3. Void bounced RCPT-1 -> SO1 and SO2 revert to UNPAID!
        mockMvc.perform(post("/api/v1/sales-orders/customer-receipts/{id}/void", rcpt1Id)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Bounced check\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voided").value(true));

        mockMvc.perform(get("/api/v1/sales-orders/{id}", so1).headers(authHeaders()))
                .andExpect(jsonPath("$.paymentStatus").value("UNPAID"))
                .andExpect(jsonPath("$.balanceDue").value(400));
        mockMvc.perform(get("/api/v1/sales-orders/{id}", so2).headers(authHeaders()))
                .andExpect(jsonPath("$.paymentStatus").value("UNPAID"))
                .andExpect(jsonPath("$.balanceDue").value(600));
    }

    @Test
    void arAgingAndCustomerStatementOfAccount() throws Exception {
        UUID partId = createPart("AGE-001", "Switch", true, true);
        UUID customerId = createCompany("Aging Corp", true, false, "NET_30", null, false, null);

        UUID soCur = UUID.fromString(createSalesOrder(customerId, "CUSTOM", LocalDate.now().plusDays(10)).get("id").asText());
        addSalesOrderLine(soCur, partId, 1, 100); // $100 Current
        UUID so15 = UUID.fromString(createSalesOrder(customerId, "CUSTOM", LocalDate.now().minusDays(15)).get("id").asText());
        addSalesOrderLine(so15, partId, 2, 100); // $200 1-30d
        UUID so45 = UUID.fromString(createSalesOrder(customerId, "CUSTOM", LocalDate.now().minusDays(45)).get("id").asText());
        addSalesOrderLine(so45, partId, 3, 100); // $300 31-60d
        UUID so75 = UUID.fromString(createSalesOrder(customerId, "CUSTOM", LocalDate.now().minusDays(75)).get("id").asText());
        addSalesOrderLine(so75, partId, 4, 100); // $400 60+d

        // Issue $50 unspent STORE_CREDIT via counter RMA
        MvcResult rmaRes = mockMvc.perform(post("/api/v1/return-orders")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", customerId,
                                "resolutionType", "STORE_CREDIT",
                                "currency", "USD"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID rmaId = UUID.fromString(objectMapper.readTree(rmaRes.getResponse().getContentAsString()).get("id").asText());
        mockMvc.perform(post("/api/v1/return-orders/{id}/lines", rmaId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("partId", partId, "quantity", 1, "unitCreditPrice", 50))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/return-orders/{id}/settlements", rmaId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "settlementType", "STORE_CREDIT",
                                "amount", 50,
                                "paymentMethod", "STORE_CREDIT"
                        ))))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/sales-orders/receivables-aging").headers(authHeaders()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalOpenReceivableInBase").value(1000.0))
                .andExpect(jsonPath("$.totalCurrentInBase").value(100.0))
                .andExpect(jsonPath("$.totalDays1To30InBase").value(200.0))
                .andExpect(jsonPath("$.totalDays31To60InBase").value(300.0))
                .andExpect(jsonPath("$.totalDays61PlusInBase").value(400.0))
                .andExpect(jsonPath("$.totalAvailableCreditInBase").value(50.0));

        mockMvc.perform(get("/api/v1/sales-orders/customer-statement/{id}", customerId).headers(authHeaders()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalOpenReceivable").value(1000.0))
                .andExpect(jsonPath("$.availableStoreCredit").value(50.0))
                .andExpect(jsonPath("$.netBalancePayable").value(950.0));
    }

    @Test
    void unpaidAndPartiallyPaidSoRmaGuardrailsAndUnderTotalProtection() throws Exception {
        UUID bin = createLocation("Main-Bin");
        UUID partId = createPart("RMA-001", "Servo", true, true);
        UUID stockId = createStock(partId, bin, 10);
        UUID customerId = createCompany("Guardrail Cust", true, false, "NET_30", null, false, null);

        // SO = $100
        UUID soId = UUID.fromString(createSalesOrder(customerId, null, null).get("id").asText());
        JsonNode line = addSalesOrderLine(soId, partId, 1, 100);
        UUID lineId = UUID.fromString(line.get("id").asText());

        // Pay $70 deposit
        JsonNode paidSo = objectMapper.readTree(mockMvc.perform(post("/api/v1/sales-orders/{id}/payments", soId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("amount", 70, "paymentMethod", "CASH"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentStatus").value("PARTIALLY_PAID"))
                .andReturn().getResponse().getContentAsString());
        UUID paymentId = UUID.fromString(paidSo.get("payments").get(0).get("id").asText());

        // Cancel blocked while payment active
        mockMvc.perform(post("/api/v1/sales-orders/{id}/cancel", soId).headers(authHeaders()))
                .andExpect(status().isUnprocessableEntity());

        // Under-total edit blocked ($100 -> $50 < $70 paid)
        mockMvc.perform(put("/api/v1/sales-orders/{id}/lines/{lineId}", soId, lineId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("quantity", 1, "salePrice", 50))))
                .andExpect(status().isUnprocessableEntity());

        // Ship SO
        UUID shpId = createShipment(soId);
        allocateStock(soId, lineId, shpId, stockId, 1);
        completeShipment(soId, shpId);

        // Linked RMA for $50 credit
        UUID rmaId = UUID.fromString(objectMapper.readTree(mockMvc.perform(post("/api/v1/return-orders")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "customerId", customerId,
                                "salesOrderId", soId,
                                "resolutionType", "REFUND",
                                "currency", "USD"
                        ))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asText());
        mockMvc.perform(post("/api/v1/return-orders/{id}/lines", rmaId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("partId", partId, "quantity", 1, "unitCreditPrice", 50))))
                .andExpect(status().isCreated());

        // Cash refund of $50 blocked because $30 is still unpaid on SO (maxRefundOrCredit = $20)
        mockMvc.perform(post("/api/v1/return-orders/{id}/settlements", rmaId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "settlementType", "CUSTOMER_REFUND",
                                "amount", 50,
                                "paymentMethod", "CASH"
                        ))))
                .andExpect(status().isUnprocessableEntity());

        // Offset $30 unpaid SO balance -> SO becomes PAID ($0 due)
        mockMvc.perform(post("/api/v1/return-orders/{id}/settlements", rmaId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "settlementType", "INVOICE_BALANCE_OFFSET",
                                "amount", 30
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.remainingBalance").value(-20.0));

        mockMvc.perform(get("/api/v1/sales-orders/{id}", soId).headers(authHeaders()))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.appliedRmaOffsetAmount").value(30.0));

        // Refund remaining $20 in cash
        mockMvc.perform(post("/api/v1/return-orders/{id}/settlements", rmaId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "settlementType", "CUSTOMER_REFUND",
                                "amount", 20,
                                "paymentMethod", "CASH"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.settlementStatus").value("SETTLED"));

        // Voiding $70 SO payment blocked because $20 cash refund already paid out!
        mockMvc.perform(post("/api/v1/sales-orders/{id}/payments/{pid}/void", soId, paymentId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void purchaseOrderPaymentsSupplierCreditNotesAndRtvOffsetReopen() throws Exception {
        UUID bin = createLocation("Recv-Bin");
        UUID partId = createPart("POP-001", "Power Supply", false, true);
        UUID supplierId = createCompany("Vendor Alpha", false, true, "NET_30", null, false, null);
        UUID spId = createSupplierPart(partId, supplierId, "VEND-PSU-01");

        // Create PO = $200 (2 packs @ $100)
        UUID poId = UUID.fromString(objectMapper.readTree(mockMvc.perform(post("/api/v1/purchase-orders")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("supplierId", supplierId))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentTerms").value("NET_30"))
                .andReturn().getResponse().getContentAsString()).get("id").asText());
        UUID poLineId = UUID.fromString(objectMapper.readTree(mockMvc.perform(post("/api/v1/purchase-orders/{id}/lines", poId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierPartId", spId,
                                "quantity", 2,
                                "unitPrice", 100
                        ))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("lines").get(0).get("id").asText());
        mockMvc.perform(post("/api/v1/purchase-orders/{id}/place", poId).headers(authHeaders()))
                .andExpect(status().isOk());
        JsonNode recv = objectMapper.readTree(mockMvc.perform(post("/api/v1/purchase-orders/{id}/receive", poId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("lines", List.of(Map.of(
                                "lineItemId", poLineId,
                                "quantityPacks", 2,
                                "locationId", bin
                        ))))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        UUID stockId = UUID.fromString(recv.get("createdStockItems").get(0).get("id").asText());

        // Pay $50 deposit -> $150 balance due
        mockMvc.perform(post("/api/v1/purchase-orders/{id}/payments", poId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("amount", 50, "paymentMethod", "BANK_TRANSFER"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentStatus").value("PARTIALLY_PAID"))
                .andExpect(jsonPath("$.balanceDue").value(150));

        // Create RTV for 1 unit ($100 debit) linked to PO, ship it
        UUID rtvId = UUID.fromString(objectMapper.readTree(mockMvc.perform(post("/api/v1/purchase-return-orders")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "supplierId", supplierId,
                                "purchaseOrderId", poId,
                                "resolutionType", "REFUND",
                                "lines", List.of(Map.of(
                                        "stockItemId", stockId,
                                        "quantity", 1,
                                        "unitDebitPrice", 100,
                                        "expectedReplacementQty", 0
                                ))
                        ))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asText());
        mockMvc.perform(post("/api/v1/purchase-return-orders/{id}/ship", rtvId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        // Cash SUPPLIER_REFUND blocked while PO has $150 unpaid balance
        mockMvc.perform(post("/api/v1/purchase-return-orders/{id}/settlements", rtvId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("settlementType", "SUPPLIER_REFUND", "amount", 100))))
                .andExpect(status().isUnprocessableEntity());

        // Offset $100 PO balance -> RTV becomes COMPLETE, PO balanceDue becomes $50
        JsonNode rtvSettled = objectMapper.readTree(mockMvc.perform(post("/api/v1/purchase-return-orders/{id}/settlements", rtvId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("settlementType", "PO_BALANCE_OFFSET", "amount", 100))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("COMPLETE"))
                .andReturn().getResponse().getContentAsString());
        UUID rtvSettleId = UUID.fromString(rtvSettled.get("settlements").get(0).get("id").asText());

        mockMvc.perform(get("/api/v1/purchase-orders/{id}", poId).headers(authHeaders()))
                .andExpect(jsonPath("$.balanceDue").value(50))
                .andExpect(jsonPath("$.appliedRtvOffsetAmount").value(100));

        // Void PO_BALANCE_OFFSET on RTV -> RTV reopens COMPLETE -> IN_PROGRESS, PO balanceDue returns to $150
        mockMvc.perform(post("/api/v1/purchase-return-orders/{id}/settlements/{sid}/void", rtvId, rtvSettleId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Supplier rejected debit\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.remainingDebitBalance").value(100));

        mockMvc.perform(get("/api/v1/purchase-orders/{id}", poId).headers(authHeaders()))
                .andExpect(jsonPath("$.balanceDue").value(150));
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private HttpHeaders authHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.set(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        h.set(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret);
        return h;
    }

    private UUID createLocation(String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/stock-locations")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createPart(String ipn, String name, boolean salable, boolean purchaseable) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/parts")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ipn", ipn,
                                "name", name,
                                "salable", salable,
                                "purchaseable", purchaseable
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createStock(UUID partId, UUID locationId, int qty) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/stock-items")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "locationId", locationId,
                                "quantity", qty
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createCompany(
            String name, boolean customer, boolean supplier,
            String defaultTerms, BigDecimal creditLimit, boolean creditHold, String holdReason
    ) throws Exception {
        var payload = new java.util.HashMap<String, Object>();
        payload.put("name", name);
        payload.put("customer", customer);
        payload.put("supplier", supplier);
        if (defaultTerms != null) payload.put("defaultPaymentTerms", defaultTerms);
        if (creditLimit != null) payload.put("creditLimit", creditLimit);
        payload.put("creditHold", creditHold);
        if (holdReason != null) payload.put("creditHoldReason", holdReason);

        MvcResult res = mockMvc.perform(post("/api/v1/companies")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private void updateCompanyCredit(
            UUID companyId, String name, String defaultTerms, BigDecimal creditLimit, boolean creditHold, String holdReason
    ) throws Exception {
        var payload = new java.util.HashMap<String, Object>();
        payload.put("name", name);
        if (defaultTerms != null) payload.put("defaultPaymentTerms", defaultTerms);
        if (creditLimit != null) payload.put("creditLimit", creditLimit);
        payload.put("creditHold", creditHold);
        if (holdReason != null) payload.put("creditHoldReason", holdReason);
        mockMvc.perform(put("/api/v1/companies/{id}", companyId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk());
    }

    private UUID createSupplierPart(UUID partId, UUID supplierId, String sku) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/supplier-parts")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "supplierId", supplierId,
                                "sku", sku
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private JsonNode createSalesOrder(UUID customerId, String terms, LocalDate dueDate) throws Exception {
        var payload = new java.util.HashMap<String, Object>();
        payload.put("customerId", customerId);
        if (terms != null) payload.put("paymentTerms", terms);
        if (dueDate != null) payload.put("dueDate", dueDate.toString());
        MvcResult res = mockMvc.perform(post("/api/v1/sales-orders")
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    private JsonNode addSalesOrderLine(UUID soId, UUID partId, int qty, int price) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/sales-orders/{id}/lines", soId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "partId", partId,
                                "quantity", qty,
                                "salePrice", price
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode so = objectMapper.readTree(res.getResponse().getContentAsString());
        JsonNode lines = so.get("lines");
        return lines.get(lines.size() - 1);
    }

    private UUID createShipment(UUID soId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/sales-orders/{id}/shipments", soId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private void allocateStock(UUID soId, UUID lineId, UUID shipmentId, UUID stockId, int qty) throws Exception {
        mockMvc.perform(post("/api/v1/sales-orders/{id}/allocate", soId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "lineItemId", lineId,
                                "shipmentId", shipmentId,
                                "stockItemId", stockId,
                                "quantity", qty
                        ))))
                .andExpect(status().isCreated());
    }

    private void completeShipment(UUID soId, UUID shipmentId) throws Exception {
        mockMvc.perform(post("/api/v1/sales-orders/{id}/shipments/{shpId}/complete", soId, shipmentId)
                        .headers(authHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
    }
}
