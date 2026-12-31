package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.ims.accounting.application.ReconciliationService;
import com.ims.config.security.JwtTokenService;
import com.ims.config.security.TenantAuthAndContextFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Starting the books with work in progress (Section 4.6 of the plan), closing a period, and the nightly check. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class OpeningBalancesIntegrationTest extends LedgerTestBase {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired ReconciliationService reconciliation;
    @Autowired JwtTokenService jwt;

    @Test
    void salesInProgressBecomeOpeningBalancesAndLaterEventsAgree() throws Exception {
        receiptBefore("55");
        UUID lot = lot("100", "4");
        UUID partlyShipped = order(line(part, "10", "100"));
        ship(partlyShipped, lot, "4");
        payBefore(partlyShipped, "150");
        UUID overpaid = order(line(part, "10", "100"));
        ship(overpaid, lot, "1");
        UUID oldPayment = payBefore(overpaid, "600");
        UUID paidOnly = order(line(part, "1", "70"));
        payBefore(paidOnly, "70");
        order(line(part, "3", "100"));
        UUID returned = order(line(part, "2", "100"));
        ship(returned, lot, "2");
        payBefore(returned, "200");
        UUID rma = returnOrder(returned, "5");
        receive(rma, returnLine(rma, returned, "1"), "OK");

        startBooks();
        assertThat(balance("ACCOUNTS_RECEIVABLE", partlyShipped)).isEqualByComparingTo("250");
        assertThat(balance("CUSTOMER_ADVANCES", overpaid)).isEqualByComparingTo("-500");
        assertThat(balance("CUSTOMER_ADVANCES", paidOnly)).isEqualByComparingTo("-70");
        assertThat(balance("CUSTOMER_ADVANCES", null)).isEqualByComparingTo("-55");
        assertThat(total("CUSTOMER_CREDIT")).as("net of the fee").isEqualByComparingTo("-95");
        assertThat(total("INVENTORY")).isEqualByComparingTo("376");
        assertThat(total("SALES")).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from gl_journals where tenant_id = ?", Integer.class, tenant.tenantId())).isEqualTo(1);
        assertLedgerAgrees("start");

        ship(partlyShipped, lot, "6");
        assertThat(balance("ACCOUNTS_RECEIVABLE", partlyShipped)).isEqualByComparingTo("850");
        assertThat(total("SALES")).as("only goods shipped after the start").isEqualByComparingTo("-600");
        BigDecimal equity = total("OPENING_EQUITY");
        call(post(SO + overpaid + "/payments/" + oldPayment + "/void"), Map.of("reason", "Entered by mistake"), 200);
        assertThat(balance("ACCOUNTS_RECEIVABLE", overpaid)).isEqualByComparingTo("100");
        assertThat(total("OPENING_EQUITY").subtract(equity)).isEqualByComparingTo("-600");
        assertThat(cashBalance()).isEqualByComparingTo("0");
        settle(rma, "CUSTOMER_REFUND", "95", true);
        assertThat(total("CUSTOMER_CREDIT")).isEqualByComparingTo("0");
        UUID second = returnOrder(returned, "0");
        receive(second, returnLine(second, returned, "1"), "OK");
        assertThat(total("COST_OF_GOODS_SOLD")).as("the cost of the original shipment").isEqualByComparingTo("20");
    }

    @Test
    void amountsMissingFromAnEarlierVersionAreRecordedAtTheStart() throws Exception {
        UUID lot = lot("100", "4");
        UUID sold = order(line(part, "3", "33.335"));
        ship(sold, lot, "3");
        UUID rma = returnOrder(sold, "10");
        receive(rma, returnLine(rma, sold, "1"), "OK");
        UUID replacement = order(line(part, "1", "20"));
        call(post(RMA + rma + "/replacement-order"), Map.of("existingSalesOrderId", replacement), 200, 201);
        UUID bought = purchase("3", "33.335");
        receivePacks(bought, "2");
        // The state left by the version before these columns existed. The exchange credit was never applied.
        jdbc.update("update sales_order_line_items set delivered_revenue = null where tenant_id = ?", tenant.tenantId());
        jdbc.update("update purchase_order_line_items set received_value = null where tenant_id = ?", tenant.tenantId());
        jdbc.update("update return_order_line_items set credit_amount = null where tenant_id = ?", tenant.tenantId());
        jdbc.update("update return_orders set recognized_fee = null where tenant_id = ?", tenant.tenantId());
        jdbc.update("delete from sales_order_payments where tenant_id = ?", tenant.tenantId());
        jdbc.update("delete from return_order_settlements where tenant_id = ?", tenant.tenantId());

        beginSetup("0");
        JsonNode preview = preview();
        assertThat(figure(preview, "Accounts receivable")).isEqualByComparingTo("100.01");
        assertThat(jdbc.queryForObject("select count(*) from sales_order_line_items where tenant_id = ? and delivered_revenue is not null",
                Integer.class, tenant.tenantId())).as("the preview saves nothing").isZero();
        call(post(FINANCE + "setup/activate"), Map.of("confirmation", preview.get("confirmation").asText()), 200);
        assertThat(balance("ACCOUNTS_RECEIVABLE", sold)).isEqualByComparingTo("100.01");
        assertThat(balance("ACCOUNTS_PAYABLE", bought)).isEqualByComparingTo("-66.67");
        assertThat(balance("CUSTOMER_ADVANCES", replacement)).as("exchange credit applied").isEqualByComparingTo("-20");
        assertThat(total("CUSTOMER_CREDIT")).as("33.34 less the fee of 10 and the 20 used").isEqualByComparingTo("-3.34");
        assertLedgerAgrees("start");
        ship(replacement, lot, "1");
        receivePacks(bought, "1");
        assertThat(balance("ACCOUNTS_PAYABLE", bought)).isEqualByComparingTo("-100.01");
    }

    @Test
    void purchasesAndEnteredBalancesBecomeOpeningBalances() throws Exception {
        UUID unpaid = purchase("10", "30");
        UUID lot = receivePacks(unpaid, "4");
        UUID prepaid = purchase("1", "80");
        call(post(PO + prepaid + "/payments"), Map.of("amount", 80, "paymentMethod", "CASH"), 200, 201);
        UUID rtv = id(call(post("/api/v1/purchase-return-orders"), Map.of("supplierId", supplier, "purchaseOrderId", unpaid,
                "resolutionType", "REFUND", "lines", List.of(Map.of("stockItemId", lot, "quantity", 2))), 201));
        call(post(RTV + rtv + "/ship"), Map.of(), 200);

        beginSetup("1000");
        UUID bank = id(call(post(FINANCE + "money-accounts"), Map.of("name", "Bank", "kind", "BANK"), 201));
        assertThat(blockers(preview())).containsExactly("BALANCE_NOT_ENTERED");
        UUID uncleared = jdbc.queryForObject("select id from money_accounts where tenant_id = ? and kind = 'CLEARING'", UUID.class, tenant.tenantId());
        call(put(FINANCE + "setup"), Map.of("vatRegistered", false, "openingLoans", 500, "openingEquipment", "750.50",
                "moneyAccountBalances", Map.of(cash, 1000, bank, -40, uncleared, 60)), 200);
        UUID rent = UUID.fromString(jdbc.queryForObject("select id::text from expense_categories where tenant_id = ? and name = 'Rent'",
                String.class, tenant.tenantId()));
        call(post(FINANCE + "expenses"), Map.of("categoryId", rent, "amount", 25, "moneyAccountId", cash), 422);
        UUID owed = id(call(post(FINANCE + "expenses"), Map.of("categoryId", rent, "amount", 25), 201));

        JsonNode preview = preview();
        assertThat(blockers(preview)).isEmpty();
        // 1000 - 40 + 60 + stock 100 + prepaid 80 + supplier credit 20 + equipment 750.50 - payable 120 - rent 25 - loans 500
        assertThat(preview.get("openingEquity").decimalValue()).isEqualByComparingTo("1325.50");
        call(post(FINANCE + "setup/activate"), Map.of("confirmation", preview.get("confirmation").asText()), 200);
        assertThat(total("OPENING_EQUITY")).isEqualByComparingTo("-1325.50");
        assertThat(balance("ACCOUNTS_PAYABLE", unpaid)).isEqualByComparingTo("-120");
        assertThat(balance("SUPPLIER_ADVANCES", prepaid)).isEqualByComparingTo("80");
        assertThat(total("SUPPLIER_CREDIT")).isEqualByComparingTo("20");
        assertLedgerAgrees("start");

        call(post(FINANCE + "expenses/" + owed + "/pay"), Map.of("moneyAccountId", cash), 200);
        assertThat(cashBalance()).isEqualByComparingTo("975");
        assertThat(jdbc.queryForObject("select count(*) from gl_journal_lines l join gl_accounts a on a.id = l.account_id "
                + "where a.tenant_id = ? and a.name = 'Rent'", Integer.class, tenant.tenantId())).as("not a cost of this period").isZero();
        settleRtv(rtv, "PO_BALANCE_OFFSET", "20", false);
        assertThat(balance("ACCOUNTS_PAYABLE", unpaid)).isEqualByComparingTo("-100");
        receivePacks(prepaid, "1");
        assertThat(total("SUPPLIER_ADVANCES")).isEqualByComparingTo("0");
    }

    @Test
    void theBooksStartOnceWithTheConfirmedFiguresOnly() throws Exception {
        assertThat(call(get(FINANCE + "setup"), null, 200).get("begun").asBoolean()).isFalse();
        call(get(FINANCE + "setup/preview"), null, 422);
        call(post(FINANCE + "setup"), null, 200);
        assertThat(blockers(preview())).containsExactly("VAT_NOT_ANSWERED", "NO_MONEY_ACCOUNT", "BALANCE_NOT_ENTERED", "LOANS_OR_EQUIPMENT_NOT_ENTERED");
        beginSetup("10");
        Map<String, Object> free = new HashMap<>(Map.of("partId", part, "locationId", location, "quantity", 5));
        UUID unknown = id(call(post("/api/v1/stock-items"), free, 201));
        JsonNode blocked = preview();
        assertThat(blockers(blocked)).containsExactly("STOCK_WITHOUT_COST");
        call(post(FINANCE + "setup/activate"), Map.of("confirmation", blocked.get("confirmation").asText()), 422);
        call(post("/api/v1/stock-items/" + unknown + "/correct-cost"), Map.of("unitCost", 2, "reason", "Bill found"), 200);

        JsonNode reviewed = preview();
        lot("1", "3");
        call(post(FINANCE + "setup/activate"), Map.of("confirmation", reviewed.get("confirmation").asText()), 409);
        JsonNode again = preview();
        assertThat(figure(again, "Inventory")).isEqualByComparingTo("13");
        String confirmation = again.get("confirmation").asText();
        call(post(FINANCE + "setup/activate"), Map.of("confirmation", confirmation), 200);
        call(post(FINANCE + "setup/activate"), Map.of("confirmation", confirmation), 409);
        call(put(FINANCE + "setup"), Map.of("vatRegistered", false), 409);
        call(get(FINANCE + "setup/preview"), null, 409);
        assertThat(cashBalance()).isEqualByComparingTo("10");
    }

    @Test
    void aClosedPeriodRejectsEntriesUntilItIsOpenedAgain() throws Exception {
        startBooks();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate closed = today.minusDays(5);
        call(put(FINANCE + "closed-through"), Map.of("closedThrough", today), 400);
        call(put(FINANCE + "closed-through"), Map.of("closedThrough", today.minusDays(31)), 400);
        call(put(FINANCE + "closed-through"), Map.of("closedThrough", closed), 200);
        call(post(FINANCE + "money-movements"), ownerIn(closed), 400);
        call(post(FINANCE + "money-movements"), ownerIn(closed.plusDays(1)), 201);
        call(put(FINANCE + "closed-through"), Map.of("closedThrough", closed.minusDays(1)), 400);
        call(put(FINANCE + "closed-through"), Map.of("closedThrough", closed.minusDays(1), "reason", "Missing entry"), 200);
        call(post(FINANCE + "money-movements"), ownerIn(closed), 201);
        assertThat(jdbc.queryForObject("select count(*) from audit_event where tenant_id = ? and action = 'CLOSE_PERIOD'",
                Integer.class, tenant.tenantId())).isEqualTo(2);
    }

    @Test
    void aDifferenceIsReportedWithTheOrderAndNotifiedOnce() throws Exception {
        UUID lot = lot("10", "5");
        startBooks();
        UUID order = order(line(part, "2", "100"));
        ship(order, lot, "2");
        jdbc.update("update sales_order_line_items set delivered_revenue = 201 where sales_order_id = ?", order);
        jdbc.update("update stock_items set book_value = book_value + 1 where id = ?", lot);
        JsonNode differences = call(get(FINANCE + "reconciliation"), null, 200).get("differences");
        assertThat(differences).hasSize(2);
        assertThat(differences.findValuesAsText("orderId")).contains(order.toString());
        assertThat(differences.findValuesAsText("account")).containsExactlyInAnyOrder("Accounts receivable", "Inventory");
        assertThat(total("INVENTORY")).as("nothing is corrected").isEqualByComparingTo("40");

        reconciliation.checkAllTenants();
        Map<String, Object> event = jdbc.queryForMap("select payload::text as payload from outbox_events where tenant_id = ? and event_type = ?",
                tenant.tenantId(), ReconciliationService.EVENT_DIFFERENCE);
        assertThat((String) event.get("payload")).contains("Accounts receivable (SO-").doesNotContain("201");
        jdbc.update("update sales_order_line_items set delivered_revenue = 200 where sales_order_id = ?", order);
        jdbc.update("update stock_items set book_value = book_value - 1 where id = ?", lot);
    }

    @Test
    void financePermissionsAreRequired() throws Exception {
        assertThat(status(get(FINANCE + "setup"), "ORDER:VIEW", "STOCK:VIEW")).isEqualTo(403);
        assertThat(status(get(FINANCE + "payment-accounts"), "ORDER:VIEW")).isEqualTo(200);
        assertThat(status(get(FINANCE + "setup"), "FINANCE:VIEW")).isEqualTo(200);
        assertThat(status(post(FINANCE + "setup"), "FINANCE:VIEW", "FINANCE:POST")).isEqualTo(403);
        assertThat(status(get(FINANCE + "setup/preview"), "FINANCE:VIEW", "FINANCE:POST")).isEqualTo(403);
        assertThat(status(get(FINANCE + "expenses"), "ORDER:VIEW")).isEqualTo(403);
    }

    private int status(MockHttpServletRequestBuilder request, String... permissions) throws Exception {
        UUID user = jdbc.queryForObject("select id from users where tenant_id = ? limit 1", UUID.class, tenant.tenantId());
        String token = jwt.createTenantAccessToken(user, tenant.tenantId(), "staff@example.com", "Staff", Set.of(permissions));
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, proxySecret)
                .header("Idempotency-Key", UUID.randomUUID().toString())).andReturn().getResponse().getStatus();
    }

    private static List<String> blockers(JsonNode preview) {
        return preview.get("blockers").findValuesAsText("code");
    }

    private static BigDecimal figure(JsonNode preview, String account) {
        for (JsonNode f : preview.get("figures")) {
            if (f.get("account").asText().equals(account)) {
                return f.get("amount").decimalValue();
            }
        }
        throw new AssertionError("No figure " + account);
    }

    private Map<String, Object> ownerIn(LocalDate date) {
        return Map.of("type", "OWNER_IN", "amount", 1, "moneyAccountId", cash, "date", date);
    }

    private UUID payBefore(UUID order, String amount) throws Exception {
        return lastPayment(call(post(SO + order + "/payments"), Map.of("amount", amount, "paymentMethod", "CASH"), 200, 201));
    }

    private void receiptBefore(String amount) throws Exception {
        call(post("/api/v1/sales-orders/customer-receipts"), Map.of("customerId", customer, "amount", amount, "paymentMethod", "CASH",
                "allocations", List.of()), 200, 201);
    }
}
