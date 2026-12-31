package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.accounting.application.LedgerSetupService;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantProvisioningPort;
import org.junit.jupiter.api.AfterEach;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Sales, customer payments, and customer returns post to the ledger, which then agrees with the operational records. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class SalesPostingIntegrationTest {

    private static final String SO = "/api/v1/sales-orders/";
    private static final String RMA = "/api/v1/return-orders/";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired LedgerSetupService setup;
    @Autowired JdbcTemplate jdbc;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private UUID customer;
    private UUID location;
    private UUID part;
    private UUID service;
    private UUID cash;
    private BigDecimal openingStock;

    @BeforeEach
    void setUp() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Trader " + suffix, "trader-" + suffix, "trader-" + suffix + "@example.com", "Owner",
                "Password123!", "LKR", "UTC", "ENTERPRISE"), true);
        location = id(call(post("/api/v1/stock-locations"), Map.of("name", "Main"), 201));
        part = id(call(post("/api/v1/parts"), Map.of("ipn", "A-001", "name", "Bolt", "salable", true, "purchaseable", true), 201));
        service = id(call(post("/api/v1/parts"), Map.of("ipn", "S-001", "name", "Fitting", "salable", true, "itemType", "SERVICE"), 201));
        customer = id(call(post("/api/v1/companies"), Map.of("name", "Buyer " + suffix, "customer", true, "currency", "LKR"), 201));
    }

    /** Runs after every test, so each scenario must leave the ledger in agreement with the operational records. */
    @AfterEach
    void ledgerAgrees() {
        if (cash != null) {
            assertLedgerAgrees("end of test");
        }
    }

    @Test
    void paymentBeforeShipmentIsAnAdvanceAndIsUsedAsGoodsShip() throws Exception {
        UUID lot = lot("100", "4");
        startBooks();
        UUID order = order(line(part, "10", "100"));
        pay(order, "600");
        assertThat(balance("CUSTOMER_ADVANCES", order)).isEqualByComparingTo("-600");
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("0");

        ship(order, lot, "4");
        assertThat(balance("CUSTOMER_ADVANCES", order)).isEqualByComparingTo("-200");
        ship(order, lot, "6");
        assertThat(balance("CUSTOMER_ADVANCES", order)).isEqualByComparingTo("0");
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("400");
        assertThat(balance("SALES", order)).isEqualByComparingTo("-1000");
        assertThat(balance("COST_OF_GOODS_SOLD", order)).isEqualByComparingTo("40");
    }

    @Test
    void voidingAnAdvanceAfterShipmentLeavesTheFullReceivable() throws Exception {
        UUID lot = lot("100", "4");
        startBooks();
        UUID order = order(line(part, "10", "100"));
        UUID payment = pay(order, "600");
        ship(order, lot, "4");
        call(post(SO + order + "/payments/" + payment + "/void"), Map.of("reason", "Wrong order"), 200);

        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("400");
        assertThat(balance("CUSTOMER_ADVANCES", order)).isEqualByComparingTo("0");
        assertThat(cashBalance()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from gl_journals v join gl_journals p on p.id = v.reverses_journal_id "
                + "where v.event_key = ? and p.event_key = ?", Integer.class, "payment-void:" + payment, "payment:" + payment)).isEqualTo(1);
    }

    @Test
    void servicesArePostedUndoneAndDeliveredAgain() throws Exception {
        startBooks();
        UUID order = order(line(service, "1", "250.55"));
        call(post(SO + order + "/deliver-services"), null, 200);
        assertThat(balance("SALES", order)).isEqualByComparingTo("-250.55");
        call(post(SO + order + "/undo-service-delivery"), Map.of("reason", "Not done"), 200);
        assertThat(balance("SALES", order)).isEqualByComparingTo("0");
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("0");
        call(post(SO + order + "/deliver-services"), null, 200);
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("250.55");
    }

    @Test
    void receiptIsOneJournalAndItsUnusedPartIsAnAdvance() throws Exception {
        UUID lot = lot("100", "4");
        startBooks();
        UUID first = order(line(part, "1", "100"));
        UUID second = order(line(part, "1", "50"));
        ship(first, lot, "1");
        UUID receipt = receipt("200", List.of(Map.of("salesOrderId", first, "amount", 100), Map.of("salesOrderId", second, "amount", 30)));
        assertThat(jdbc.queryForObject("select count(*) from gl_journals where source_id = ?", Integer.class, receipt)).isEqualTo(1);
        assertThat(balance("ACCOUNTS_RECEIVABLE", first)).isEqualByComparingTo("0");
        assertThat(balance("CUSTOMER_ADVANCES", second)).isEqualByComparingTo("-30");
        assertThat(balance("CUSTOMER_ADVANCES", null)).isEqualByComparingTo("-70");

        UUID advance = lastPayment(call(post(SO + second + "/payments"),
                Map.of("amount", 20, "paymentMethod", "CUSTOMER_ADVANCE"), 200, 201));
        assertThat(balance("CUSTOMER_ADVANCES", second)).isEqualByComparingTo("-50");
        assertLedgerAgrees("advance applied");
        call(post(SO + second + "/payments/" + advance + "/void"), Map.of("reason", "x"), 200);
        UUID allocation = jdbc.queryForObject("select id from sales_order_payments where customer_receipt_id = ? and sales_order_id = ? "
                + "and not voided", UUID.class, receipt, first);
        call(post(SO + first + "/payments/" + allocation + "/void"), Map.of("reason", "x"), 200);
        assertThat(balance("ACCOUNTS_RECEIVABLE", first)).isEqualByComparingTo("100");
        assertLedgerAgrees("allocation voided");

        call(post("/api/v1/sales-orders/customer-receipts/" + receipt + "/void"), Map.of("reason", "Bounced"), 200);
        assertThat(cashBalance()).isEqualByComparingTo("0");
        assertThat(balance("CUSTOMER_ADVANCES", null)).isEqualByComparingTo("0");
    }

    @Test
    void returnWithARestockingFeeIsRefunded() throws Exception {
        UUID lot = lot("10", "40");
        startBooks();
        UUID order = order(line(part, "2", "100"));
        ship(order, lot, "2");
        pay(order, "200");
        UUID rma = returnOrder(order, "15");
        UUID line = returnLine(rma, order, "1");
        receive(rma, line, "OK");
        assertThat(balance("SALES_RETURNS", null)).isEqualByComparingTo("100");
        assertThat(balance("OTHER_INCOME", null)).isEqualByComparingTo("-15");
        assertThat(balance("CUSTOMER_CREDIT", null)).isEqualByComparingTo("-85");
        assertThat(total("COST_OF_GOODS_SOLD")).isEqualByComparingTo("40");

        UUID settlement = settle(rma, "CUSTOMER_REFUND", "85", true);
        assertThat(balance("CUSTOMER_CREDIT", null)).isEqualByComparingTo("0");
        assertThat(cashBalance()).isEqualByComparingTo("115");
        assertLedgerAgrees("refunded");
        call(post(RMA + rma + "/settlements/" + settlement + "/void"), Map.of("reason", "Wrong amount"), 200);
        assertThat(balance("CUSTOMER_CREDIT", null)).isEqualByComparingTo("-85");
        assertThat(balance("OTHER_INCOME", null)).as("the return is complete, so the fee stays").isEqualByComparingTo("-15");
    }

    @Test
    void refundBeforeTheGoodsComeBackRecordsTheFeeOnceAndRejectedGoodsGiveNoCredit() throws Exception {
        UUID lot = lot("10", "40");
        startBooks();
        UUID order = order(line(part, "2", "100"));
        ship(order, lot, "2");
        pay(order, "200");
        UUID rma = returnOrder(order, "15");
        UUID line = returnLine(rma, order, "1");
        UUID settlement = settle(rma, "CUSTOMER_REFUND", "85", true);
        assertThat(balance("CUSTOMER_CREDIT", null)).as("the customer owes the goods").isEqualByComparingTo("100");
        call(post(RMA + rma + "/settlements/" + settlement + "/void"), Map.of("reason", "x"), 200);
        assertThat(balance("OTHER_INCOME", null)).as("fee taken back").isEqualByComparingTo("0");
        assertLedgerAgrees("fee taken back");
        receive(rma, line, "REJECTED");
        assertThat(balance("SALES_RETURNS", null)).isEqualByComparingTo("0");
        assertThat(balance("OTHER_INCOME", null)).as("the fee cannot exceed the credit").isEqualByComparingTo("0");
    }

    @Test
    void returnCreditPaysAnUnpaidOrderOrBecomesStoreCredit() throws Exception {
        UUID lot = lot("10", "40");
        startBooks();
        UUID unpaid = order(line(part, "2", "100"));
        ship(unpaid, lot, "2");
        UUID rma = returnOrder(unpaid, "0");
        receive(rma, returnLine(rma, unpaid, "1"), "OK");
        UUID offset = settle(rma, "INVOICE_BALANCE_OFFSET", "100", false);
        assertThat(balance("ACCOUNTS_RECEIVABLE", unpaid)).isEqualByComparingTo("100");
        assertThat(balance("CUSTOMER_CREDIT", null)).isEqualByComparingTo("0");
        call(post(RMA + rma + "/settlements/" + offset + "/void"), Map.of("reason", "x"), 200);
        assertThat(balance("ACCOUNTS_RECEIVABLE", unpaid)).isEqualByComparingTo("200");

        UUID paid = order(line(part, "1", "100"));
        ship(paid, lot, "1");
        pay(paid, "100");
        UUID second = returnOrder(paid, "0");
        receive(second, returnLine(second, paid, "1"), "OK");
        settle(second, "STORE_CREDIT", "100", false);
        assertLedgerAgrees("store credit issued");
        UUID next = order(line(part, "1", "70"));
        ship(next, lot, "1");
        call(post(SO + next + "/payments"), Map.of("amount", 70, "paymentMethod", "STORE_CREDIT"), 200, 201);
        assertThat(balance("ACCOUNTS_RECEIVABLE", next)).isEqualByComparingTo("0");
    }

    @Test
    void moneyMovedBeforeTheBooksStartedIsCorrectedAgainstOpeningEquity() throws Exception {
        UUID order = order(line(service, "1", "100"));
        UUID payment = lastPayment(call(post(SO + order + "/payments"), Map.of("amount", 40, "paymentMethod", "CASH"), 200, 201));
        call(post(SO + order + "/deliver-services"), null, 200);
        startBooks();
        opening(order, "60");
        assertLedgerAgrees("opening balance");

        call(post(SO + order + "/payments/" + payment + "/void"), Map.of("reason", "Entered in error"), 200);
        assertThat(cashBalance()).isEqualByComparingTo("0");
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("100");
        call(post(SO + order + "/undo-service-delivery"), Map.of("reason", "x"), 200);
        assertThat(balance("SALES", order)).as("this sale was before the start date").isEqualByComparingTo("0");
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("0");
    }

    @Test
    void anAccountIsRequiredOnlyAfterTheBooksStart() throws Exception {
        UUID order = order(line(service, "1", "100"));
        call(post(SO + order + "/payments"), Map.of("amount", 10, "paymentMethod", "CASH"), 200, 201);
        assertThat(jdbc.queryForObject("select count(*) from gl_journals where tenant_id = ?", Integer.class, tenant.tenantId())).isZero();
        startBooks();
        opening(order, "-10");
        call(post(SO + order + "/payments"), Map.of("amount", 10, "paymentMethod", "CASH"), 400, 422);
        call(post(SO + order + "/payments"), Map.of("amount", 10, "paymentMethod", "CASH", "moneyAccountId", UUID.randomUUID()), 400, 422);
        call(post(SO + order + "/payments"), Map.of("amount", 10, "paymentMethod", "STORE_CREDIT", "moneyAccountId", cash), 400, 422);
        pay(order, "10");
    }

    @Test
    void aClosedPeriodCancelsTheWholeAction() throws Exception {
        UUID lot = lot("10", "40");
        startBooks();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        jdbc.update("update accounting_settings set closed_through_date = ? where tenant_id = ?", today.minusDays(1), tenant.tenantId());
        UUID order = order(line(part, "2", "100"));
        UUID shipment = allocate(order, lot, "2");
        call(post(SO + order + "/shipments/" + shipment + "/complete"), Map.of("shipmentDate", today.minusDays(1)), 400, 422);
        assertThat(call(get(SO + order), null, 200).get("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(jdbc.queryForObject("select quantity from stock_items where id = ?", BigDecimal.class, lot)).isEqualByComparingTo("10");
        call(post(SO + order + "/payments"), Map.of("amount", 10, "paymentMethod", "CASH", "moneyAccountId", cash,
                "paidAt", Instant.now().minus(1, ChronoUnit.DAYS)), 400, 422);
        assertThat(call(get(SO + order), null, 200).get("paidAmount").decimalValue()).isEqualByComparingTo("0");
    }

    /** Percentage discounts and thirds of a cent are used on purpose, so that rounding differences occur. */
    @Test
    void ledgerAgreesAfterEveryStepOfRandomSequences() throws Exception {
        for (long seed = 1; seed <= 3; seed++) {
            Random random = new Random(seed);
            if (seed > 1) {
                setUp();
            }
            UUID lot = lot("1000", "3.333333");
            startBooks();
            List<UUID> orders = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                UUID order = id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer, "currency", "LKR"), 201));
                call(post(SO + order + "/lines"), line(part, "7", "9.999333"), 200, 201);
                call(post(SO + order + "/lines"), line(part, "3", "33.335"), 200, 201);
                call(post(SO + order + "/lines"), line(service, "1", "10.005"), 200, 201);
                call(patch(SO + order + "/discount"), Map.of("discountType", "PERCENT", "discountValue", 7.5), 200);
                call(post(SO + order + "/issue"), null, 200);
                orders.add(order);
            }
            int done = 0;
            for (int step = 0; step < 35; step++) {
                UUID order = orders.get(random.nextInt(orders.size()));
                String action = step(random, order, lot);
                done += action.endsWith("ok") ? 1 : 0;
                assertLedgerAgrees("seed " + seed + ", step " + step + ", " + action);
            }
            assertThat(done).as("steps accepted with seed " + seed).isGreaterThan(12);
        }
    }

    /** Runs one random action. The application may reject it, and a rejected action must leave no trace. */
    private String step(Random random, UUID order, UUID lot) throws Exception {
        JsonNode view = call(get(SO + order), null, 200);
        String amount = String.valueOf(1 + random.nextInt(60)) + "." + (10 + random.nextInt(90));
        return switch (random.nextInt(10)) {
            case 0, 1, 2 -> {
                List<JsonNode> open = new ArrayList<>();
                view.get("lines").forEach(l -> {
                    if (part.toString().equals(l.get("partId").asText())
                            && l.get("shipped").decimalValue().compareTo(l.get("quantity").decimalValue()) < 0) {
                        open.add(l);
                    }
                });
                if (open.isEmpty() || !"IN_PROGRESS".equals(view.get("status").asText())) {
                    yield "nothing to ship";
                }
                JsonNode line = open.get(random.nextInt(open.size()));
                int left = line.get("quantity").decimalValue().subtract(line.get("shipped").decimalValue()).intValue();
                UUID shipment = allocateLine(order, UUID.fromString(line.get("id").asText()), lot, String.valueOf(1 + random.nextInt(left)));
                yield "ship " + attempt(post(SO + order + "/shipments/" + shipment + "/complete"), null);
            }
            case 3 -> "deliver " + attempt(post(SO + order + "/deliver-services"), null);
            case 4 -> "undo " + attempt(post(SO + order + "/undo-service-delivery"), Map.of("reason", "Random"));
            case 5, 6 -> "pay " + attempt(post(SO + order + "/payments"),
                    Map.of("amount", amount, "paymentMethod", "CASH", "moneyAccountId", cash));
            case 7 -> {
                List<UUID> payments = jdbc.queryForList(
                        "select id from sales_order_payments where sales_order_id = ? and not voided", UUID.class, order);
                yield payments.isEmpty() ? "nothing to void" : "void " + attempt(
                        post(SO + order + "/payments/" + payments.get(random.nextInt(payments.size())) + "/void"), Map.of("reason", "Random"));
            }
            case 8 -> "receipt " + attempt(post("/api/v1/sales-orders/customer-receipts"),
                    Map.of("customerId", customer, "amount", amount, "paymentMethod", "CASH", "moneyAccountId", cash));
            default -> random.nextInt(4) == 0
                    ? "close " + attempt(post(SO + order + "/close-remaining"), null)
                    : "advance " + attempt(post(SO + order + "/payments"), Map.of("amount", amount, "paymentMethod", "CUSTOMER_ADVANCE"));
        };
    }

    private String attempt(MockHttpServletRequestBuilder request, Object body) throws Exception {
        int status = perform(request, body).getStatus();
        assertThat(status).as("server error").isLessThan(500);
        return status < 300 ? "ok" : "rejected " + status;
    }

    private void assertLedgerAgrees(String when) {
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
                                + "then -amount when 'CUSTOMER_PAYMENT' then amount else 0 end) from return_order_settlements "
                                + "where tenant_id = ? and not voided"))
                        .subtract(number("select sum(amount) from sales_order_payments where tenant_id = ? and not voided "
                                + "and payment_method = 'STORE_CREDIT'")));
        assertThat(total("INVENTORY")).as("stock value, " + when).isEqualByComparingTo(ownedStock().subtract(openingStock));
        assertThat(number("select sum(debit - credit) from gl_journal_lines where tenant_id = ?")).isEqualByComparingTo("0");
    }

    private BigDecimal ownedStock() {
        return number("select sum(book_value) from stock_items where tenant_id = ? and customer_id is null and status <> 'RETURNED'");
    }

    private BigDecimal number(String sql) {
        BigDecimal value = jdbc.queryForObject(sql, BigDecimal.class, tenant.tenantId());
        return value == null ? BigDecimal.ZERO : value;
    }

    /** Balance of the lines that belong to the order, or to no order when it is null. */
    private BigDecimal balance(String role, UUID order) {
        return jdbc.queryForObject("select coalesce(sum(l.debit - l.credit), 0) from gl_journal_lines l join gl_accounts a on a.id = l.account_id "
                + "where a.tenant_id = ? and a.role = ? and l.order_id is not distinct from cast(? as uuid)", BigDecimal.class,
                tenant.tenantId(), role, order == null ? null : order.toString());
    }

    private BigDecimal total(String role) {
        return jdbc.queryForObject("select coalesce(sum(l.debit - l.credit), 0) from gl_journal_lines l join gl_accounts a on a.id = l.account_id "
                + "where a.tenant_id = ? and a.role = ?", BigDecimal.class, tenant.tenantId(), role);
    }

    private BigDecimal cashBalance() {
        return jdbc.queryForObject("select coalesce(sum(l.debit - l.credit), 0) from gl_journal_lines l "
                + "join money_accounts m on m.gl_account_id = l.account_id where m.id = ?", BigDecimal.class, cash);
    }

    private void startBooks() {
        TenantContext.runAs(tenant.tenantId(), setup::prepare);
        UUID ledgerAccount = UUID.randomUUID();
        cash = UUID.randomUUID();
        jdbc.update("insert into gl_accounts (id, tenant_id, code, name, account_type) values (?, ?, '1010', 'Cash', 'ASSET')",
                ledgerAccount, tenant.tenantId());
        jdbc.update("insert into money_accounts (id, tenant_id, name, kind, gl_account_id) values (?, ?, 'Cash', 'CASH', ?)",
                cash, tenant.tenantId(), ledgerAccount);
        jdbc.update("update accounting_settings set vat_registered = false, books_start_date = ?, activated_at = now() where tenant_id = ?",
                LocalDate.now(ZoneOffset.UTC).minusDays(30), tenant.tenantId());
        openingStock = ownedStock();
    }

    /** Stands in for the opening balances of a later part. */
    private void opening(UUID order, String receivable) {
        UUID journal = UUID.randomUUID();
        BigDecimal amount = new BigDecimal(receivable);
        boolean owed = amount.signum() > 0;
        jdbc.update("""
                with j as (
                    insert into gl_journals (id, tenant_id, accounting_date, event_type, source_type, source_id, event_key, description,
                                             line_count, total_amount)
                    values (?, ?, current_date - 30, 'GOODS_SHIPPED', 'OPENING', ?, ?, 'Opening balance', 2, ?) returning id, tenant_id)
                insert into gl_journal_lines (id, tenant_id, journal_id, account_id, debit, credit, order_id)
                select gen_random_uuid(), j.tenant_id, j.id, a.id,
                       case when (a.role = 'OPENING_EQUITY') <> ? then ? else 0 end,
                       case when (a.role = 'OPENING_EQUITY') <> ? then 0 else ? end,
                       case when a.role = 'OPENING_EQUITY' then null else ? end
                from j join gl_accounts a on a.tenant_id = j.tenant_id and a.role in ('OPENING_EQUITY', ?)
                """, journal, tenant.tenantId(), journal, "opening:" + journal, amount.abs(), owed, amount.abs(), owed, amount.abs(),
                order, owed ? "ACCOUNTS_RECEIVABLE" : "CUSTOMER_ADVANCES");
    }

    private UUID lot(String quantity, String cost) throws Exception {
        return id(call(post("/api/v1/stock-items"), Map.of("partId", part, "locationId", location, "quantity", quantity,
                "purchasePrice", cost), 201));
    }

    private static Map<String, Object> line(UUID partId, String quantity, String price) {
        return Map.of("partId", partId, "quantity", quantity, "salePrice", price);
    }

    private UUID order(Map<String, Object> line) throws Exception {
        UUID order = id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer, "currency", "LKR"), 201));
        call(post(SO + order + "/lines"), line, 200, 201);
        call(post(SO + order + "/issue"), null, 200);
        return order;
    }

    private void ship(UUID order, UUID lot, String quantity) throws Exception {
        call(post(SO + order + "/shipments/" + allocate(order, lot, quantity) + "/complete"), null, 200);
    }

    private UUID allocate(UUID order, UUID lot, String quantity) throws Exception {
        return allocateLine(order, UUID.fromString(call(get(SO + order), null, 200).get("lines").get(0).get("id").asText()), lot, quantity);
    }

    private UUID allocateLine(UUID order, UUID line, UUID lot, String quantity) throws Exception {
        UUID shipment = id(call(post(SO + order + "/shipments"), null, 200, 201));
        call(post(SO + order + "/allocate"), Map.of("lineItemId", line, "shipmentId", shipment, "stockItemId", lot, "quantity", quantity), 200, 201);
        return shipment;
    }

    private UUID pay(UUID order, String amount) throws Exception {
        return lastPayment(call(post(SO + order + "/payments"),
                Map.of("amount", amount, "paymentMethod", "CASH", "moneyAccountId", cash), 200, 201));
    }

    private static UUID lastPayment(JsonNode order) {
        JsonNode payments = order.get("payments");
        return UUID.fromString(payments.get(payments.size() - 1).get("id").asText());
    }

    private UUID receipt(String amount, List<?> allocations) throws Exception {
        return id(call(post("/api/v1/sales-orders/customer-receipts"), Map.of("customerId", customer, "amount", amount,
                "paymentMethod", "CASH", "moneyAccountId", cash, "allocations", allocations), 200, 201));
    }

    private UUID returnOrder(UUID order, String fee) throws Exception {
        return id(call(post("/api/v1/return-orders"), Map.of("customerId", customer, "salesOrderId", order, "restockingFee", fee), 200, 201));
    }

    private UUID returnLine(UUID rma, UUID order, String quantity) throws Exception {
        UUID shipped = jdbc.queryForObject("select a.stock_item_id from sales_order_allocations a join sales_order_line_items l "
                + "on l.id = a.line_item_id where l.sales_order_id = ? limit 1", UUID.class, order);
        return UUID.fromString(call(post(RMA + rma + "/lines"), Map.of("stockItemId", shipped, "quantity", quantity), 200, 201)
                .get("lines").get(0).get("id").asText());
    }

    private void receive(UUID rma, UUID line, String outcome) throws Exception {
        call(post(RMA + rma + "/lines/" + line + "/receive"), Map.of("quarantineLocationId", location, "outcome", outcome), 200);
    }

    private UUID settle(UUID rma, String type, String amount, boolean money) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("settlementType", type, "amount", amount));
        if (money) {
            body.put("moneyAccountId", cash);
        }
        JsonNode settlements = call(post(RMA + rma + "/settlements"), body, 200, 201).get("settlements");
        return UUID.fromString(settlements.get(settlements.size() - 1).get("id").asText());
    }

    private static MockHttpServletRequestBuilder patch(String url) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(url);
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asText());
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Object body, Integer... expected) throws Exception {
        var response = perform(request, body);
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as(content).isIn((Object[]) expected);
        return content.isEmpty() ? null : objectMapper.readTree(content);
    }

    private org.springframework.mock.web.MockHttpServletResponse perform(MockHttpServletRequestBuilder request, Object body) throws Exception {
        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                .header("Idempotency-Key", UUID.randomUUID().toString());
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }
}
