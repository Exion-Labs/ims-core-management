package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
class SalesPostingIntegrationTest extends LedgerTestBase {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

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
    void exchangeCreditPaysTheReplacementOrderAndFollowsLaterChanges() throws Exception {
        UUID lot = lot("50", "40");
        startBooks();
        UUID original = order(line(part, "3", "100"));
        ship(original, lot, "3");
        pay(original, "300");
        UUID rma = returnOrder(original, "20");
        UUID line = returnLine(rma, original, "3");
        UUID replacement = id(call(post("/api/v1/sales-orders"), Map.of("customerId", customer, "currency", "LKR"), 201));
        JsonNode drafted = call(post(SO + replacement + "/lines"), line(part, "4", "100"), 200, 201);
        UUID replacementLine = UUID.fromString(drafted.get("lines").get(0).get("id").asText());
        call(post(RMA + rma + "/replacement-order"), Map.of("existingSalesOrderId", replacement), 200, 201);
        call(post(SO + replacement + "/issue"), null, 200);
        assertThat(due(replacement)).as("no credit before the goods come back").isEqualByComparingTo("400");

        receive(rma, line, "OK");
        assertThat(due(replacement)).isEqualByComparingTo("120");
        assertThat(balance("CUSTOMER_CREDIT", null)).isEqualByComparingTo("0");
        assertThat(call(get(RMA + rma), null, 200).get("remainingBalance").decimalValue()).isEqualByComparingTo("120");
        assertLedgerAgrees("credit applied");

        ship(replacement, lot, "2");
        assertThat(balance("CUSTOMER_ADVANCES", replacement)).isEqualByComparingTo("-80");
        call(put(SO + replacement + "/lines/" + replacementLine), line(part, "2", "100"), 200);
        assertThat(due(replacement)).isEqualByComparingTo("0");
        assertThat(balance("CUSTOMER_CREDIT", null)).as("credit that is no longer needed").isEqualByComparingTo("-80");
        assertLedgerAgrees("order reduced");
        settle(rma, "CUSTOMER_REFUND", "80", true);
        assertThat(balance("CUSTOMER_CREDIT", null)).isEqualByComparingTo("0");
        assertThat(call(get(RMA + rma), null, 200).get("settlementStatus").asText()).isEqualTo("SETTLED");

        UUID applied = jdbc.queryForObject("select id from sales_order_payments where sales_order_id = ? and not voided", UUID.class, replacement);
        call(post(SO + replacement + "/payments/" + applied + "/void"), Map.of("reason", "x"), 400, 409, 422);
    }

    @Test
    void theDifferenceOfAnExchangeCanBePaidOnTheReturnOrOnTheReplacementOrder() throws Exception {
        UUID lot = lot("50", "40");
        startBooks();
        UUID original = order(line(part, "1", "100"));
        ship(original, lot, "1");
        pay(original, "100");
        UUID rma = returnOrder(original, "0");
        receive(rma, returnLine(rma, original, "1"), "OK");
        UUID replacement = order(line(part, "2", "100"));
        call(post(RMA + rma + "/replacement-order"), Map.of("existingSalesOrderId", replacement), 200, 201);
        assertThat(due(replacement)).isEqualByComparingTo("100");

        pay(replacement, "60");
        assertThat(call(get(RMA + rma), null, 200).get("remainingBalance").decimalValue()).isEqualByComparingTo("40");
        UUID topUp = settle(rma, "CUSTOMER_PAYMENT", "40", true);
        assertThat(due(replacement)).isEqualByComparingTo("0");
        assertThat(balance("CUSTOMER_CREDIT", null)).isEqualByComparingTo("0");
        assertLedgerAgrees("difference paid");
        call(post(RMA + rma + "/settlements/" + topUp + "/void"), Map.of("reason", "x"), 200);
        assertThat(due(replacement)).isEqualByComparingTo("40");
        assertLedgerAgrees("difference voided");
        call(post(SO + replacement + "/cancel"), null, 400, 409, 422);
        call(post(SO + replacement + "/payments/" + jdbc.queryForObject("select id from sales_order_payments where sales_order_id = ? "
                + "and payment_method = 'CASH' and not voided", UUID.class, replacement) + "/void"), Map.of("reason", "x"), 200);
        call(post(SO + replacement + "/cancel"), null, 200);
        assertThat(balance("CUSTOMER_CREDIT", null)).as("the credit returns to the customer").isEqualByComparingTo("-100");
        settle(rma, "STORE_CREDIT", "100", false);
    }

    @Test
    void moneyMovedBeforeTheBooksStartedIsCorrectedAgainstOpeningEquity() throws Exception {
        UUID order = order(line(service, "1", "100"));
        UUID payment = lastPayment(call(post(SO + order + "/payments"), Map.of("amount", 40, "paymentMethod", "CASH"), 200, 201));
        call(post(SO + order + "/deliver-services"), null, 200);
        startBooks();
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
}
