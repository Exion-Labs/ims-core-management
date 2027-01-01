package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.identity.spi.TenantProvisioningPort;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Shop details, the bill style, and the salesman on customer bills. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class BillDetailsIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;

    @Test
    void theBillUsesTheShopDetailsAndTheStyleOfTheTenant() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Sample & Sons", "bill-" + suffix, "bill-" + suffix + "@example.com", "Asiri Perera",
                "Password123!", "LKR", "UTC", "ENTERPRISE", "TRADE_SPAREPARTS", " 1 Main Road\nKandy ", "077 1234567"), true);
        JsonNode me = call(get("/api/v1/me"), null, 200);
        assertThat(me.get("tenantAddress").asText()).isEqualTo("1 Main Road\nKandy");
        assertThat(me.get("tenantPhone").asText()).isEqualTo("077 1234567");
        assertThat(me.get("billStyle").asText()).isEqualTo("STANDARD");

        UUID customer = id(call(post("/api/v1/companies"), Map.of("name", "Buyer Motors", "customer", true), 201));
        call(post("/api/v1/companies/" + customer + "/addresses"),
                Map.of("label", "Main", "line1", "96 Lake Road", "city", "Nittambuwa", "primaryBilling", true), 201);
        JsonNode created = call(post("/api/v1/sales-orders"),
                Map.of("customerId", customer, "discountType", "PERCENT", "discountValue", 22.5), 201);
        assertThat(created.get("salespersonName").asText()).isEqualTo("Asiri Perera");
        String order = "/api/v1/sales-orders/" + id(created);
        for (int i = 1; i <= 23; i++) {
            UUID part = id(call(post("/api/v1/parts"), Map.of("ipn", "P-%03d".formatted(i), "name", "Side clutch cable " + i, "salable", true), 201));
            call(post(order + "/lines"), Map.of("partId", part, "quantity", 50, "salePrice", 797), 201);
        }

        String standard = send(get(order + "/document"), null).getContentAsString();
        assertThat(standard).contains("Sample &amp; Sons", "1 Main Road<br />Kandy", "Tel: 077 1234567")
                .doesNotContain("Cash/Credit Memo");

        String settings = "/api/v1/settings/organization";
        call(patch(settings), Map.of("billStyle", "OTHER"), 400);
        call(patch(settings), Map.of("billStyle", "CASH_CREDIT_MEMO", "billTerms", "1. Goods once sold <will> not be taken back."), 200);
        assertThat(call(get("/api/v1/me"), null, 200).get("tenantPhone").asText()).isEqualTo("077 1234567");

        // 23 x 50 x 797 = 916,550.00, less 22.5 %.
        assertThat(send(get(order + "/document"), null).getContentAsString()).contains("Cash/Credit Memo", ": Asiri Perera",
                "96 Lake Road", "Nittambuwa</div><div>SL</div>", "@ 22.5 %", "206,223.75", "710,326.25", "1,150.00",
                "Seven Hundred Ten Thousand Three Hundred Twenty Six and Cents Twenty Five Only", "&lt;will&gt;");
        byte[] pdf = send(get(order + "/document.pdf"), null).getContentAsByteArray();
        assertThat(new String(pdf, 0, 5, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");

        // One shipment that completes the order gives the memo its number. Several shipments do not.
        UUID part = id(call(post("/api/v1/parts"), Map.of("ipn", "S-001", "name", "Oil seal", "salable", true), 201));
        UUID shelf = id(call(post("/api/v1/stock-locations"), Map.of("name", "Shelf"), 201));
        call(post("/api/v1/stock-items"), Map.of("partId", part, "locationId", shelf, "quantity", 10, "status", "OK"), 201);
        assertThat(memoAfterShipping(customer, part, shelf, 4)).contains(": INV-1<");
        assertThat(memoAfterShipping(customer, part, shelf, 1)).doesNotContain("INV-").contains(": SO-");
        assertThat(memoAfterShipping(customer, part, shelf, 1, 3)).doesNotContain("INV-").contains(": SO-");

        call(patch(settings), Map.of("phone", ""), 200);
        assertThat(call(get("/api/v1/me"), null, 200).get("tenantPhone").isNull()).isTrue();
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

    /** Ships an order of 4 in the given quantities, with the invoice numbers INV-1, INV-2 and so on. */
    private String memoAfterShipping(UUID customer, UUID part, UUID shelf, int... quantities) throws Exception {
        String order = "/api/v1/sales-orders/" + id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer), 201));
        UUID line = id(call(post(order + "/lines"), Map.of("partId", part, "quantity", 4, "salePrice", 79), 201).get("lines").get(0));
        call(post(order + "/issue"), null, 200);
        for (int i = 0; i < quantities.length; i++) {
            UUID shipment = id(call(post(order + "/shipments"), Map.of(), 201));
            UUID stock = id(call(get("/api/v1/stock-items?partId=" + part + "&locationId=" + shelf), null, 200).get("content").get(0));
            call(post(order + "/allocate"),
                    Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", stock, "quantity", quantities[i]), 201);
            call(post(order + "/shipments/" + shipment + "/complete"), Map.of("invoiceNumber", "INV-" + (i + 1)), 200);
        }
        return send(get(order + "/document"), null).getContentAsString();
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        MockHttpServletResponse response = send(request, body);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
        return response.getContentAsString().isBlank() ? null : objectMapper.readTree(response.getContentAsString());
    }
}
