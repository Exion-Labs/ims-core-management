package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.entitlement.spi.EntitlementAdminPort;
import com.ims.identity.spi.TenantProvisioningPort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Helpers for tests that compare the ledger with the operational records. Each subclass declares its own database. */
abstract class LedgerTestBase {

    protected static final String SO = "/api/v1/sales-orders/";
    protected static final String RMA = "/api/v1/return-orders/";
    protected static final String PO = "/api/v1/purchase-orders/";
    protected static final String RTV = "/api/v1/purchase-return-orders/";
    protected static final String FINANCE = "/api/v1/finance/";
    protected static final String REPORTS = FINANCE + "reports/";

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired EntitlementAdminPort entitlements;
    @Autowired JdbcTemplate jdbc;

    @Value("${ims.security.proxy-secret}")
    protected String proxySecret;

    protected TenantProvisioningPort.AuthTokensResponse tenant;
    protected UUID customer;
    protected UUID location;
    protected UUID part;
    protected UUID service;
    protected UUID supplier;
    protected UUID supplierPart;
    protected UUID cash;

    @BeforeEach
    void setUp() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Trader " + suffix, "trader-" + suffix, "trader-" + suffix + "@example.com", "Owner",
                "Password123!", "LKR", "UTC", "ENTERPRISE"), true);
        entitlements.setFeatureOverride(tenant.tenantId(), "ACCOUNTING", true, null, "Test");
        location = id(call(post("/api/v1/stock-locations"), Map.of("name", "Main"), 201));
        part = id(call(post("/api/v1/parts"), Map.of("ipn", "A-001", "name", "Bolt", "salable", true, "purchaseable", true), 201));
        service = id(call(post("/api/v1/parts"), Map.of("ipn", "S-001", "name", "Fitting", "salable", true, "itemType", "SERVICE"), 201));
        customer = id(call(post("/api/v1/companies"), Map.of("name", "Buyer " + suffix, "customer", true, "currency", "LKR"), 201));
        supplier = id(call(post("/api/v1/companies"), Map.of("name", "Supplier " + suffix, "supplier", true, "currency", "LKR"), 201));
        supplierPart = id(call(post("/api/v1/supplier-parts"), Map.of("partId", part, "supplierId", supplier, "sku", "SKU-1", "packQuantity", 3), 201));
    }

    /** Runs after every test, so each scenario must leave the ledger in agreement with the operational records. */
    @AfterEach
    void ledgerAgrees() throws Exception {
        if (cash != null) {
            assertLedgerAgrees("end of test");
            assertReportsAgree();
        }
    }

    /** Each figure that appears in two reports must be the same in both, and in the ledger. */
    private void assertReportsAgree() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String range = "?from=" + today.minusDays(30) + "&to=" + today;
        String period = today.minusDays(30) + "/" + today;
        JsonNode profit = call(get(REPORTS + "profit-and-loss?periods=" + period + "," + today + "/" + today), null, 200);
        assertThat(first(profit, "netProfit")).as("net profit").isEqualByComparingTo(number("select -sum(l.debit - l.credit) from gl_journal_lines l "
                + "join gl_accounts a on a.id = l.account_id where a.tenant_id = ? and a.account_type in ('INCOME', 'EXPENSE')"));

        JsonNode sheet = call(get(REPORTS + "balance-sheet"), null, 200);
        assertThat(sheet.get("balanced").asBoolean()).as(sheet.toString()).isTrue();
        assertThat(amount(sheet, "earlierProfit").add(amount(sheet, "currentYearProfit"))).isEqualByComparingTo(first(profit, "netProfit"));
        JsonNode trial = call(get(REPORTS + "trial-balance"), null, 200);
        assertThat(amount(trial, "totalDebit")).isEqualByComparingTo(amount(trial, "totalCredit"));

        JsonNode cashFlow = call(get(REPORTS + "cash-flow" + range), null, 200);
        assertThat(cashFlow.get("balanced").asBoolean()).as(cashFlow.toString()).isTrue();
        BigDecimal flows = BigDecimal.ZERO;
        for (JsonNode total : cashFlow.get("totals")) {
            flows = flows.add(total.decimalValue());
        }
        assertThat(amount(call(get(REPORTS + "payments" + range + "&direction=RECEIVED"), null, 200), "total")
                .subtract(amount(call(get(REPORTS + "payments" + range + "&direction=MADE"), null, 200), "total"))).as("payments").isEqualByComparingTo(flows);

        for (String report : List.of("sales-by-item", "sales-by-customer")) {
            JsonNode total = call(get(REPORTS + report + range), null, 200).get("total");
            assertThat(amount(total, "netSales")).as(report).isEqualByComparingTo(first(profit, "netSales"));
            assertThat(amount(total, "grossProfit")).as(report).isEqualByComparingTo(first(profit, "grossProfit"));
        }
        JsonNode register = call(get(REPORTS + "sales-register" + range), null, 200);
        assertThat(amount(register, "netSales")).isEqualByComparingTo(first(profit, "netSales"));
        assertThat(amount(register, "cost")).isEqualByComparingTo(first(profit, "costOfGoodsSold"));

        JsonNode receivables = call(get(FINANCE + "receivables-aging"), null, 200);
        assertThat(amount(receivables, "total")).isEqualByComparingTo(total("ACCOUNTS_RECEIVABLE"));
        assertThat(amount(receivables, "totalCredits").negate()).isEqualByComparingTo(total("CUSTOMER_ADVANCES").add(total("CUSTOMER_CREDIT")));
        JsonNode payables = call(get(FINANCE + "payables-aging"), null, 200);
        assertThat(amount(payables, "total").negate()).isEqualByComparingTo(total("ACCOUNTS_PAYABLE"));
        assertThat(amount(payables, "totalCredits")).isEqualByComparingTo(total("SUPPLIER_ADVANCES").add(total("SUPPLIER_CREDIT")));

        BigDecimal value = BigDecimal.ZERO;
        for (JsonNode item : call(get("/api/v1/stock/valuation/items"), null, 200)) {
            value = value.add(item.get("value").isNull() ? BigDecimal.ZERO : amount(item, "value"));
        }
        assertThat(value).as("stock value by item").isEqualByComparingTo(total("INVENTORY"));
        UUID ledgerAccount = jdbc.queryForObject("select gl_account_id from money_accounts where id = ?", UUID.class, cash);
        assertThat(amount(call(get(FINANCE + "accounts/" + ledgerAccount + "/movements" + range), null, 200), "closing")).isEqualByComparingTo(cashBalance());
    }

    protected static BigDecimal amount(JsonNode node, String field) {
        return node.get(field).decimalValue();
    }

    protected static BigDecimal first(JsonNode report, String field) {
        return report.get(field).get(0).decimalValue();
    }

    protected void assertLedgerAgrees(String when) {
        try {
            assertThat(call(get(FINANCE + "reconciliation"), null, 200).get("differences")).as("nightly check, " + when).isEmpty();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        Object t = tenant.tenantId();
        assertThat(jdbc.queryForList("""
                with moved as (
                    select so.id,
                           coalesce((select sum(l.delivered_revenue) from sales_order_line_items l where l.sales_order_id = so.id), 0)
                         - coalesce((select sum(p.amount) from sales_order_payments p where p.sales_order_id = so.id and not p.voided), 0) as net
                    from sales_orders so where so.tenant_id = ?),
                ledger as (
                    select l.order_id as id,
                           sum(case when a.role = 'ACCOUNTS_RECEIVABLE' then l.debit - l.credit else 0 end) as receivable,
                           sum(case when a.role = 'CUSTOMER_ADVANCES' then l.debit - l.credit else 0 end) as advance
                    from gl_journal_lines l join gl_accounts a on a.id = l.account_id
                    where l.tenant_id = ? and l.order_id is not null group by l.order_id)
                select m.id, m.net, g.receivable, g.advance from moved m left join ledger g on g.id = m.id
                where coalesce(g.receivable, 0) <> greatest(m.net, 0) or coalesce(g.advance, 0) <> least(m.net, 0)
                """, t, t)).as("receivable and advance by order, " + when).isEmpty();
        assertThat(balance("CUSTOMER_ADVANCES", null).negate()).as("unallocated receipts, " + when).isEqualByComparingTo(
                number("select sum(unapplied_amount) from customer_payment_receipts where tenant_id = ? and not voided"));
        assertThat(balance("CUSTOMER_CREDIT", null).negate()).as("customer credit, " + when).isEqualByComparingTo(
                number("select sum(l.credit_amount) from return_order_line_items l where l.tenant_id = ?")
                        .subtract(number("select sum(recognized_fee) from return_orders where tenant_id = ?"))
                        .add(number("select sum(case settlement_type when 'CUSTOMER_REFUND' then -amount when 'INVOICE_BALANCE_OFFSET' "
                                + "then -amount when 'REPLACEMENT_ORDER_CREDIT' then -amount when 'CUSTOMER_PAYMENT' then amount else 0 end) from return_order_settlements "
                                + "where tenant_id = ? and not voided"))
                        .subtract(number("select sum(amount) from sales_order_payments where tenant_id = ? and not voided "
                                + "and payment_method = 'STORE_CREDIT'")));
        assertThat(jdbc.queryForList("""
                with moved as (
                    select po.id,
                           coalesce((select sum(l.received_value) from purchase_order_line_items l where l.purchase_order_id = po.id), 0)
                         + coalesce((select sum(e.charged_amount) from purchase_order_extra_lines e where e.purchase_order_id = po.id), 0)
                         - coalesce((select sum(p.amount) from purchase_order_payments p where p.purchase_order_id = po.id and not p.voided), 0) as net
                    from purchase_orders po where po.tenant_id = ?),
                ledger as (
                    select l.order_id as id,
                           sum(case when a.role = 'ACCOUNTS_PAYABLE' then l.credit - l.debit else 0 end) as payable,
                           sum(case when a.role = 'SUPPLIER_ADVANCES' then l.credit - l.debit else 0 end) as advance
                    from gl_journal_lines l join gl_accounts a on a.id = l.account_id
                    where l.tenant_id = ? and l.order_id is not null group by l.order_id)
                select m.id, m.net, g.payable, g.advance from moved m left join ledger g on g.id = m.id
                where coalesce(g.payable, 0) <> greatest(m.net, 0) or coalesce(g.advance, 0) <> least(m.net, 0)
                """, t, t)).as("payable and advance by purchase order, " + when).isEmpty();
        assertThat(balance("ACCOUNTS_PAYABLE", null).negate()).as("unpaid expenses, " + when).isEqualByComparingTo(
                number("select sum(amount) from expenses where tenant_id = ? and paid_on is null and not voided"));
        assertThat(total("SUPPLIER_CREDIT")).as("supplier credit, " + when).isEqualByComparingTo(
                number("select sum(round(l.quantity * l.unit_debit_price, 2) - round(l.replacement_received_qty * l.unit_debit_price, 2)) "
                        + "from purchase_return_line_items l join purchase_return_orders r on r.id = l.purchase_return_order_id "
                        + "where r.tenant_id = ? and r.status not in ('PENDING', 'CANCELLED')")
                        .subtract(number("select sum(amount) from purchase_return_settlements where tenant_id = ? and not voided "
                                + "and settlement_type in ('SUPPLIER_REFUND', 'PO_BALANCE_OFFSET')"))
                        .subtract(number("select sum(amount) from purchase_order_payments where tenant_id = ? and not voided "
                                + "and payment_method = 'SUPPLIER_CREDIT_NOTE'")));
        assertThat(total("INVENTORY")).as("stock value, " + when).isEqualByComparingTo(ownedStock());
        assertThat(number("select sum(debit - credit) from gl_journal_lines where tenant_id = ?")).isEqualByComparingTo("0");
    }

    protected BigDecimal ownedStock() {
        return number("select sum(book_value) from stock_items where tenant_id = ? and customer_id is null "
                + "and quantity > 0 and installed_in_id is null and not is_building and status not in ('RETURNED', 'LOST', 'DESTROYED')");
    }

    protected BigDecimal number(String sql) {
        BigDecimal value = jdbc.queryForObject(sql, BigDecimal.class, tenant.tenantId());
        return value == null ? BigDecimal.ZERO : value;
    }

    /** Balance of the lines that belong to the order, or to no order when it is null. */
    protected BigDecimal balance(String role, UUID order) {
        return jdbc.queryForObject("select coalesce(sum(l.debit - l.credit), 0) from gl_journal_lines l join gl_accounts a on a.id = l.account_id "
                + "where a.tenant_id = ? and a.role = ? and l.order_id is not distinct from cast(? as uuid)", BigDecimal.class,
                tenant.tenantId(), role, order == null ? null : order.toString());
    }

    protected BigDecimal total(String role) {
        return jdbc.queryForObject("select coalesce(sum(l.debit - l.credit), 0) from gl_journal_lines l join gl_accounts a on a.id = l.account_id "
                + "where a.tenant_id = ? and a.role = ?", BigDecimal.class, tenant.tenantId(), role);
    }

    protected BigDecimal cashBalance() {
        return jdbc.queryForObject("select coalesce(sum(l.debit - l.credit), 0) from gl_journal_lines l "
                + "join money_accounts m on m.gl_account_id = l.account_id where m.id = ?", BigDecimal.class, cash);
    }

    /** Starts the books today, then moves the start date back so that tests can use earlier dates. */
    protected void startBooks() throws Exception {
        beginSetup("0");
        call(post(FINANCE + "setup/activate"), Map.of("confirmation", preview().get("confirmation").asText()), 200);
        jdbc.update("update accounting_settings set books_start_date = ? where tenant_id = ?",
                LocalDate.now(ZoneOffset.UTC).minusDays(30), tenant.tenantId());
    }

    /** Answers every setup question, with the given amount of cash and nothing in the other accounts. */
    protected void beginSetup(String openingCash) throws Exception {
        call(post(FINANCE + "setup"), null, 200);
        cash = id(call(post(FINANCE + "money-accounts"), Map.of("name", "Cash", "kind", "CASH"), 201));
        UUID uncleared = jdbc.queryForObject("select id from money_accounts where tenant_id = ? and kind = 'CLEARING'", UUID.class, tenant.tenantId());
        call(put(FINANCE + "setup"), Map.of("vatRegistered", false, "openingLoans", 0, "openingEquipment", 0,
                "moneyAccountBalances", Map.of(cash, openingCash, uncleared, 0)), 200);
    }

    protected JsonNode preview() throws Exception {
        return call(get(FINANCE + "setup/preview"), null, 200);
    }

    protected UUID lot(String quantity, String cost) throws Exception {
        return id(call(post("/api/v1/stock-items"), Map.of("partId", part, "locationId", location, "quantity", quantity,
                "purchasePrice", cost), 201));
    }

    protected static Map<String, Object> line(UUID partId, String quantity, String price) {
        return Map.of("partId", partId, "quantity", quantity, "salePrice", price);
    }

    protected UUID order(Map<String, Object> line) throws Exception {
        UUID order = id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer, "currency", "LKR"), 201));
        call(post(SO + order + "/lines"), line, 200, 201);
        call(post(SO + order + "/issue"), null, 200);
        return order;
    }

    protected void ship(UUID order, UUID lot, String quantity) throws Exception {
        call(post(SO + order + "/shipments/" + allocate(order, lot, quantity) + "/complete"), null, 200);
    }

    protected UUID allocate(UUID order, UUID lot, String quantity) throws Exception {
        return allocateLine(order, UUID.fromString(call(get(SO + order), null, 200).get("lines").get(0).get("id").asText()), lot, quantity);
    }

    protected UUID allocateLine(UUID order, UUID line, UUID lot, String quantity) throws Exception {
        UUID shipment = id(call(post(SO + order + "/shipments"), null, 200, 201));
        call(post(SO + order + "/allocate"), Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", lot, "quantity", quantity), 200, 201);
        return shipment;
    }

    protected UUID pay(UUID order, String amount) throws Exception {
        return lastPayment(call(post(SO + order + "/payments"),
                Map.of("amount", amount, "paymentMethod", "CASH", "moneyAccountId", cash), 200, 201));
    }

    protected static UUID lastPayment(JsonNode order) {
        JsonNode payments = order.get("payments");
        return UUID.fromString(payments.get(payments.size() - 1).get("id").asText());
    }

    protected UUID receipt(String amount, List<?> allocations) throws Exception {
        return id(call(post("/api/v1/sales-orders/customer-receipts"), Map.of("customerId", customer, "amount", amount,
                "paymentMethod", "CASH", "moneyAccountId", cash, "allocations", allocations), 200, 201));
    }

    protected UUID returnOrder(UUID order, String fee) throws Exception {
        return id(call(post("/api/v1/return-orders"), Map.of("customerId", customer, "salesOrderId", order, "restockingFee", fee), 200, 201));
    }

    protected UUID returnLine(UUID rma, UUID order, String quantity) throws Exception {
        UUID shipped = jdbc.queryForObject("select a.stock_item_id from sales_order_allocations a join sales_order_line_items l "
                + "on l.id = a.line_item_id where l.sales_order_id = ? limit 1", UUID.class, order);
        return UUID.fromString(call(post(RMA + rma + "/lines"), Map.of("stockItemId", shipped, "quantity", quantity), 200, 201)
                .get("lines").get(0).get("id").asText());
    }

    protected void receive(UUID rma, UUID line, String outcome) throws Exception {
        call(post(RMA + rma + "/lines/" + line + "/receive"), Map.of("quarantineLocationId", location, "outcome", outcome), 200);
    }

    protected UUID settle(UUID rma, String type, String amount, boolean money) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("settlementType", type, "amount", amount));
        if (money) {
            body.put("moneyAccountId", cash);
        }
        UUID settlement = null;
        for (JsonNode s : call(post(RMA + rma + "/settlements"), body, 200, 201).get("settlements")) {
            if (type.equals(s.get("settlementType").asText())) {
                settlement = UUID.fromString(s.get("id").asText());
            }
        }
        return settlement;
    }

    protected static MockHttpServletRequestBuilder patch(String url) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(url);
    }

    protected static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asText());
    }

    protected JsonNode call(MockHttpServletRequestBuilder request, Object body, Integer... expected) throws Exception {
        var response = perform(request, body);
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as(content).isIn((Object[]) expected);
        return content.isEmpty() ? null : objectMapper.readTree(content);
    }

    protected org.springframework.mock.web.MockHttpServletResponse perform(MockHttpServletRequestBuilder request, Object body) throws Exception {
        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                .header("Idempotency-Key", UUID.randomUUID().toString());
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }
    protected BigDecimal due(UUID order) throws Exception {
        return call(get(SO + order), null, 200).get("balanceDue").decimalValue();
    }

    protected static MockHttpServletRequestBuilder put(String url) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(url);
    }

    protected String attempt(MockHttpServletRequestBuilder request, Object body) throws Exception {
        int status = perform(request, body).getStatus();
        assertThat(status).as("server error").isLessThan(500);
        return status < 300 ? "ok" : "rejected " + status;
    }

    protected Map<String, Object> purchaseLine(String packs, String price) {
        return Map.of("supplierPartId", supplierPart, "quantity", packs, "unitPrice", price, "destinationLocationId", location);
    }

    protected UUID purchase(String packs, String price) throws Exception {
        UUID order = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "currency", "LKR"), 201));
        call(post(PO + order + "/lines"), purchaseLine(packs, price), 200, 201);
        call(post(PO + order + "/place"), null, 200);
        return order;
    }

    protected UUID lineId(UUID order, int index) throws Exception {
        return UUID.fromString(call(get(PO + order), null, 200).get("lines").get(index).get("id").asText());
    }

    protected UUID receivePacks(UUID order, String packs) throws Exception {
        return receiveLine(order, 0, packs);
    }

    protected UUID receiveLine(UUID order, int index, String packs) throws Exception {
        call(post(PO + order + "/receive"), Map.of("lines", List.of(Map.of("lineItemId", lineId(order, index),
                "quantityPacks", packs, "locationId", location))), 200, 201);
        return jdbc.queryForObject("select id from stock_items where tenant_id = ? order by created_at desc limit 1", UUID.class, tenant.tenantId());
    }

    protected UUID paySupplier(UUID order, String amount) throws Exception {
        return lastPayment(call(post(PO + order + "/payments"),
                Map.of("amount", amount, "paymentMethod", "CASH", "moneyAccountId", cash), 200, 201));
    }

    protected UUID settleRtv(UUID rtv, String type, String amount, boolean money) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("settlementType", type, "amount", amount));
        if (money) {
            body.put("moneyAccountId", cash);
        }
        JsonNode settlements = call(post(RTV + rtv + "/settlements"), body, 200, 201).get("settlements");
        return UUID.fromString(settlements.get(settlements.size() - 1).get("id").asText());
    }
}
