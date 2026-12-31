package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Cash and bank accounts, expenses, loans, owner money, checks, credit notes, and refunds of unused credit. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class MoneyAndCreditNoteIntegrationTest extends LedgerTestBase {

    private static final String RECEIPTS = "/api/v1/sales-orders/customer-receipts/";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private UUID bank;
    private UUID uncleared;

    @BeforeEach
    void setUpAccounts() throws Exception {
        startBooks();
        bank = id(call(post(FINANCE + "money-accounts"), Map.of("name", "Bank", "kind", "BANK"), 201));
        uncleared = jdbc.queryForObject("select id from money_accounts where tenant_id = ? and kind = 'CLEARING'", UUID.class, tenant.tenantId());
    }

    @Test
    void expensesArePaidNowOrLaterAndEquipmentIsNotACost() throws Exception {
        UUID rent = category("Rent");
        expense(rent, "500", cash);
        assertThat(moneyBalance(cash)).isEqualByComparingTo("-500");
        UUID unpaid = expense(rent, "120.50", null);
        assertThat(balance("ACCOUNTS_PAYABLE", null)).isEqualByComparingTo("-120.50");
        assertLedgerAgrees("unpaid expense");
        call(post(FINANCE + "expenses/" + unpaid + "/pay"), Map.of("moneyAccountId", bank), 200);
        call(post(FINANCE + "expenses/" + unpaid + "/pay"), Map.of("moneyAccountId", bank), 409);
        assertThat(moneyBalance(bank)).isEqualByComparingTo("-120.50");
        call(post(FINANCE + "expenses/" + unpaid + "/void"), Map.of("reason", "Wrong"), 200);
        assertThat(moneyBalance(bank)).isEqualByComparingTo("0");
        assertThat(balance("ACCOUNTS_PAYABLE", null)).isEqualByComparingTo("0");

        expense(category("Equipment"), "900", bank);
        assertThat(total("EQUIPMENT")).isEqualByComparingTo("900");
        assertThat(flow("INVESTING")).isEqualByComparingTo("-900");
        assertThat(flow("OPERATING")).isEqualByComparingTo("-500");
        call(post(FINANCE + "expenses"), Map.of("categoryId", rent, "amount", 1, "expenseDate", today().plusDays(1).toString()), 400, 422);
        assertThat(call(get(FINANCE + "expenses?unpaidOnly=true"), null, 200).get("content")).isEmpty();
        assertThat(call(get(FINANCE + "expenses"), null, 200).get("content")).hasSize(3);
    }

    @Test
    void loansOwnerMoneyTransfersAndOtherIncome() throws Exception {
        UUID loan = movement("LOAN_RECEIVED", "1000", bank, Map.of());
        call(post(FINANCE + "money-movements"), body("LOAN_REPAID", "1000.01", bank, Map.of()), 422);
        UUID repayment = movement("LOAN_REPAID", "300", bank, Map.of("interestAmount", "25"));
        assertThat(total("LOANS")).isEqualByComparingTo("-700");
        assertThat(total("INTEREST_EXPENSE")).isEqualByComparingTo("25");
        call(post(FINANCE + "money-movements/" + loan + "/void"), Map.of("reason", "x"), 422);
        call(post(FINANCE + "money-movements/" + repayment + "/void"), Map.of("reason", "x"), 200);
        call(post(FINANCE + "money-movements/" + repayment + "/void"), Map.of("reason", "x"), 409);
        call(post(FINANCE + "money-movements/" + loan + "/void"), Map.of("reason", "x"), 200);
        assertThat(moneyBalance(bank)).isEqualByComparingTo("0");

        movement("OWNER_IN", "400", cash, Map.of());
        movement("OWNER_OUT", "50", cash, Map.of());
        movement("TRANSFER", "200", cash, Map.of("toAccountId", bank));
        movement("OTHER_INCOME", "7.25", bank, Map.of());
        assertThat(moneyBalance(cash)).isEqualByComparingTo("150");
        assertThat(moneyBalance(bank)).isEqualByComparingTo("207.25");
        assertThat(total("OWNER_CAPITAL")).isEqualByComparingTo("-400");
        assertThat(total("OWNER_DRAWINGS")).isEqualByComparingTo("50");
        assertThat(flow("FINANCING")).as("a transfer is not a cash flow").isEqualByComparingTo("350");
        call(post(FINANCE + "money-movements"), body("TRANSFER", "1", cash, Map.of()), 400);
        call(post(FINANCE + "money-movements"), body("CHECK_CLEARED", "1", cash, Map.of("toAccountId", bank)), 400);
    }

    @Test
    void returnedCheckLeavesTheAccountThatHeldIt() throws Exception {
        UUID lot = lot("10", "5");
        UUID order = order(line(part, "2", "100"));
        ship(order, lot, "2");
        UUID early = check(order, "120");
        UUID late = check(order, "80");
        movement("CHECK_CLEARED", "120", uncleared, Map.of("toAccountId", bank));
        call(post(SO + order + "/payments/" + late + "/void"), Map.of("reason", "Returned"), 400);
        call(post(SO + order + "/payments/" + late + "/void"), Map.of("reason", "Returned", "moneyAccountId", uncleared), 200);
        assertThat(moneyBalance(uncleared)).isEqualByComparingTo("0");
        call(post(SO + order + "/payments/" + early + "/void"), Map.of("reason", "Returned", "moneyAccountId", bank), 200);
        assertThat(moneyBalance(bank)).isEqualByComparingTo("0");
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("200");
    }

    @Test
    void creditNoteReducesTheBalanceAndTheRestIsPaidBack() throws Exception {
        UUID lot = lot("10", "5");
        UUID order = order(line(part, "2", "100"));
        call(post(SO + order + "/credit-notes"), Map.of("amount", 10, "reason", "Damaged box"), 422);
        ship(order, lot, "2");
        pay(order, "170");
        UUID note = id(call(post(SO + order + "/credit-notes"), Map.of("amount", 50, "reason", "Damaged box"), 201));
        assertThat(total("SALES_RETURNS")).isEqualByComparingTo("50");
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("0");
        assertThat(balance("CUSTOMER_ADVANCES", null)).isEqualByComparingTo("-20");
        assertThat(call(get(SO + order), null, 200).get("paymentStatus").asText()).isEqualTo("PAID");
        assertLedgerAgrees("credit note");
        UUID allocation = jdbc.queryForObject("select id from sales_order_payments where customer_receipt_id = ?", UUID.class, note);
        call(post(SO + order + "/payments/" + allocation + "/void"), Map.of("reason", "x"), 422);
        call(post(RECEIPTS + note + "/void"), Map.of("reason", "x"), 422);

        call(post(RECEIPTS + note + "/refunds"), Map.of("amount", 21, "paymentMethod", "CASH", "moneyAccountId", cash), 422);
        call(post(RECEIPTS + note + "/refunds"), Map.of("amount", 20, "paymentMethod", "CASH"), 400);
        JsonNode refunded = call(post(RECEIPTS + note + "/refunds"), Map.of("amount", 20, "paymentMethod", "CASH", "moneyAccountId", cash), 201);
        assertThat(moneyBalance(cash)).isEqualByComparingTo("150");
        assertThat(balance("CUSTOMER_ADVANCES", null)).isEqualByComparingTo("0");
        assertLedgerAgrees("refund");
        call(post("/api/v1/sales-orders/credit-notes/" + note + "/void"), Map.of("reason", "x"), 422);
        String refund = refunded.get("refunds").get(0).get("id").asText();
        call(post(RECEIPTS + note + "/refunds/" + refund + "/void"), Map.of("reason", "x"), 200);
        call(post("/api/v1/sales-orders/credit-notes/" + note + "/void"), Map.of("reason", "x"), 200);
        assertThat(total("SALES_RETURNS")).isEqualByComparingTo("0");
        assertThat(balance("ACCOUNTS_RECEIVABLE", order)).isEqualByComparingTo("30");
        assertThat(moneyBalance(cash)).isEqualByComparingTo("170");
    }

    @Test
    void creditNotesAndReturnsCannotExceedTheValueDelivered() throws Exception {
        UUID lot = lot("10", "5");
        UUID order = order(line(part, "2", "100"));
        ship(order, lot, "2");
        call(post(SO + order + "/credit-notes"), Map.of("amount", "200.01", "reason", "x"), 422);
        UUID note = id(call(post(SO + order + "/credit-notes"), Map.of("amount", 60, "reason", "x"), 201));
        UUID rma = returnOrder(order, "0");
        UUID line = returnLine(rma, order, "2");
        call(post(RMA + rma + "/lines/" + line + "/receive"), Map.of("quarantineLocationId", location, "outcome", "OK"), 422);
        assertLedgerAgrees("rejected return leaves no trace");
        call(post("/api/v1/sales-orders/credit-notes/" + note + "/void"), Map.of("reason", "Goods returned"), 200);
        receive(rma, line, "OK");
        call(post(SO + order + "/credit-notes"), Map.of("amount", 1, "reason", "x"), 422);
    }

    @Test
    void creditOnAPaidOrderCanBePaidBackAtOnce() throws Exception {
        UUID lot = lot("10", "5");
        UUID order = order(line(part, "1", "100"));
        ship(order, lot, "1");
        pay(order, "100");
        JsonNode note = call(post(SO + order + "/credit-notes"),
                Map.of("amount", 15, "reason", "Scratch", "refundMethod", "CASH", "moneyAccountId", cash), 201);
        assertThat(note.get("unappliedAmount").decimalValue()).isEqualByComparingTo("0");
        assertThat(moneyBalance(cash)).isEqualByComparingTo("85");
    }

    @Test
    void anAccountWithMoneyCannotBeSwitchedOffAndUsualAccountsAreReturned() throws Exception {
        movement("OWNER_IN", "10", bank, Map.of());
        call(put(FINANCE + "money-accounts/" + bank), Map.of("name", "Bank", "active", false), 422);
        call(post(FINANCE + "money-accounts"), Map.of("name", "bank", "kind", "BANK"), 409);
        JsonNode accounts = call(put(FINANCE + "payment-accounts"), Map.of("CHECK", uncleared, "CASH", cash), 200).get("accounts");
        assertThat(call(get(FINANCE + "payment-accounts"), null, 200).get("booksStarted").asBoolean()).isTrue();
        assertThat(accounts).hasSize(3);
        assertThat(accounts.findValuesAsText("usualFor")).hasSize(3);
        call(put(FINANCE + "payment-accounts"), Map.of("BARTER", cash), 400);
        movement("TRANSFER", "10", bank, Map.of("toAccountId", cash));
        call(put(FINANCE + "money-accounts/" + bank), Map.of("name", "Old bank", "active", false), 200);
        call(post(FINANCE + "money-movements"), body("OWNER_IN", "1", bank, Map.of()), 400);
        assertThat(jdbc.queryForObject("select count(*) from gl_accounts where tenant_id = ? and name = 'Old bank'", Integer.class,
                tenant.tenantId())).isEqualTo(1);
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }

    private UUID category(String name) throws Exception {
        for (JsonNode c : call(get(FINANCE + "expense-categories"), null, 200)) {
            if (c.get("name").asText().equals(name)) {
                return id(c);
            }
        }
        throw new AssertionError("No category " + name);
    }

    private UUID expense(UUID category, String amount, UUID account) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("categoryId", category, "amount", amount, "payee", "Someone"));
        if (account != null) {
            body.put("moneyAccountId", account);
        }
        return id(call(post(FINANCE + "expenses"), body, 201));
    }

    private static Map<String, Object> body(String type, String amount, UUID account, Map<String, ?> more) {
        Map<String, Object> body = new HashMap<>(more);
        body.putAll(Map.of("type", type, "amount", amount, "moneyAccountId", account));
        return body;
    }

    private UUID movement(String type, String amount, UUID account, Map<String, ?> more) throws Exception {
        return id(call(post(FINANCE + "money-movements"), body(type, amount, account, more), 201));
    }

    private UUID check(UUID order, String amount) throws Exception {
        call(post(SO + order + "/payments"), Map.of("amount", amount, "paymentMethod", "CHECK", "moneyAccountId", uncleared), 201);
        return jdbc.queryForObject("select id from sales_order_payments where sales_order_id = ? and amount = ?", UUID.class,
                order, new BigDecimal(amount));
    }

    private BigDecimal moneyBalance(UUID account) {
        return jdbc.queryForObject("select coalesce(sum(l.debit - l.credit), 0) from gl_journal_lines l "
                + "join money_accounts m on m.gl_account_id = l.account_id where m.id = ?", BigDecimal.class, account);
    }

    private BigDecimal flow(String category) {
        return jdbc.queryForObject("select coalesce(sum(debit - credit), 0) from gl_journal_lines where tenant_id = ? and cash_flow_category = ?",
                BigDecimal.class, tenant.tenantId(), category);
    }
}
