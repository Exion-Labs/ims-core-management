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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The figures of each report for a small business. LedgerTestBase also checks after every test that the reports agree. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class FinanceReportIntegrationTest extends LedgerTestBase {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private final LocalDate today = LocalDate.now(ZoneOffset.UTC);

    @Test
    void reportsShowTheMonthOfASmallShop() throws Exception {
        startBooks();
        call(post(FINANCE + "money-movements"), Map.of("type", "OWNER_IN", "amount", 1000, "moneyAccountId", cash, "date", today.minusDays(10)), 201);
        UUID bought = purchase("10", "30");
        call(post(PO + bought + "/extra-lines"), Map.of("description", "Delivery", "unitPrice", 15), 200, 201);
        UUID lot = receivePacks(bought, "10");
        paySupplier(bought, "100");
        UUID sold = order(line(part, "20", "25"));
        ship(sold, lot, "20");
        pay(sold, "300");
        UUID fitted = order(line(service, "1", "80"));
        call(post(SO + fitted + "/deliver-services"), null, 200);
        UUID rma = returnOrder(sold, "5");
        receive(rma, returnLine(rma, sold, "2"), "OK");
        call(post(SO + sold + "/credit-notes"), Map.of("amount", 10, "reason", "Scratched"), 201);
        expense("Rent", "120", today.minusDays(10), cash);
        expense("Transport and delivery", "40", today, null);

        JsonNode profit = call(get(REPORTS + "profit-and-loss?periods=" + today.minusDays(5) + "/" + today + "," + today.minusDays(12) + "/" + today.minusDays(6)), null, 200);
        assertThat(first(profit, "sales")).isEqualByComparingTo("580");
        assertThat(first(profit, "salesReturns")).as("2 returned at 25, and the credit note").isEqualByComparingTo("60");
        assertThat(first(profit, "costOfGoodsSold")).as("18 units at 10").isEqualByComparingTo("180");
        assertThat(first(profit, "grossProfit")).isEqualByComparingTo("340");
        assertThat(profit.get("otherCosts").findValuesAsText("name")).containsExactly("Purchase costs");
        assertThat(profit.get("otherIncome").get(0).get("amounts").get(0).decimalValue()).as("the restocking fee").isEqualByComparingTo("5");
        // 340 + 5 - 15 delivery - 40 transport
        assertThat(first(profit, "netProfit")).isEqualByComparingTo("290");
        assertThat(profit.get("netProfit").get(1).decimalValue()).as("the earlier period has only the rent").isEqualByComparingTo("-120");
        assertThat(profit.get("ordersWithoutCost")).isEmpty();

        JsonNode sheet = call(get(REPORTS + "balance-sheet"), null, 200);
        assertThat(named(sheet.get("assets"), "Cash")).isEqualByComparingTo("1080");
        assertThat(named(sheet.get("assets"), "Inventory")).isEqualByComparingTo("120");
        assertThat(named(sheet.get("assets"), "Accounts receivable")).as("190 for the goods and 80 for the service").isEqualByComparingTo("270");
        assertThat(named(sheet.get("liabilities"), "Accounts payable")).as("215 for the order and 40 for transport").isEqualByComparingTo("255");
        assertThat(named(sheet.get("liabilities"), "Customer credit")).isEqualByComparingTo("45");
        assertThat(amount(sheet, "totalEquity")).isEqualByComparingTo("1170");
        assertThat(amount(call(get(REPORTS + "balance-sheet?asOf=" + today.minusDays(9)), null, 200), "totalAssets")).isEqualByComparingTo("880");
        call(get(REPORTS + "balance-sheet?asOf=" + today.plusDays(1)), null, 400);

        JsonNode cashFlow = call(get(REPORTS + "cash-flow?from=" + today.minusDays(5) + "&to=" + today), null, 200);
        assertThat(amount(cashFlow, "openingCash")).isEqualByComparingTo("880");
        assertThat(amount(cashFlow.get("totals"), "OPERATING")).isEqualByComparingTo("200");
        assertThat(amount(cashFlow, "closingCash")).isEqualByComparingTo("1080");

        JsonNode items = call(get(REPORTS + "sales-by-item?from=" + today + "&to=" + today), null, 200).get("rows");
        assertThat(items.findValuesAsText("code")).contains("A-001", "S-001");
        assertThat(items).as("two items, and the credit note without an item").hasSize(3);
        assertThat(items.get(0).get("grossProfit").decimalValue()).as("450 less 180").isEqualByComparingTo("270");
        assertThat(items.get(0).get("marginPercent").decimalValue()).isEqualByComparingTo("60");

        JsonNode payables = call(get(FINANCE + "payables-aging"), null, 200);
        assertThat(payables.get("rows")).hasSize(2);
        assertThat(amount(payables, "total")).isEqualByComparingTo("255");
        JsonNode movements = call(get("/api/v1/stock/movements?from=" + today + "&to=" + today + "&partId=" + part), null, 200).get("content");
        assertThat(movements.size()).isGreaterThanOrEqualTo(3);
        assertThat(movements.get(0).get("ipn").asText()).isEqualTo("A-001");
        call(get(REPORTS + "profit-and-loss?periods=2026-04-01"), null, 400);
        call(get(REPORTS + "cash-flow?from=" + today + "&to=" + today.minusDays(1)), null, 400);
    }

    @Test
    void salesWithoutACostAreNamedUntilTheCostIsEntered() throws Exception {
        startBooks();
        UUID lot = id(call(post("/api/v1/stock-items"), Map.of("partId", part, "locationId", location, "quantity", 5), 201));
        UUID order = order(line(part, "5", "10"));
        ship(order, lot, "5");
        String url = REPORTS + "profit-and-loss?periods=" + today + "/" + today;
        assertThat(call(get(url), null, 200).get("ordersWithoutCost")).hasSize(1);
        UUID sold = jdbc.queryForObject("select id from stock_items where customer_id = ?", UUID.class, customer);
        call(post("/api/v1/stock-items/" + sold + "/correct-cost"), Map.of("unitCost", 4, "reason", "Bill found"), 200);
        JsonNode profit = call(get(url), null, 200);
        assertThat(profit.get("ordersWithoutCost")).isEmpty();
        assertThat(first(profit, "costOfGoodsSold")).isEqualByComparingTo("20");
        JsonNode customers = call(get(REPORTS + "sales-by-customer?from=" + today + "&to=" + today), null, 200).get("rows");
        assertThat(customers).as("the later cost belongs to the same customer").hasSize(1);
    }

    @Test
    void aVoidedPaymentReducesThePaymentsReceived() throws Exception {
        startBooks();
        UUID order = order(line(service, "1", "100"));
        UUID payment = pay(order, "60");
        pay(order, "30");
        call(post(SO + order + "/payments/" + payment + "/void"), Map.of("reason", "x"), 200);
        String range = "?from=" + today + "&to=" + today;
        JsonNode received = call(get(REPORTS + "payments" + range + "&direction=RECEIVED"), null, 200);
        assertThat(received.get("rows")).hasSize(3);
        assertThat(amount(received, "total")).isEqualByComparingTo("30");
        assertThat(call(get(REPORTS + "payments" + range + "&direction=MADE"), null, 200).get("rows")).isEmpty();
    }

    @Test
    void seasonsAreSavedAndReportsNeedStartedBooks() throws Exception {
        call(get(REPORTS + "balance-sheet"), null, 422);
        Map<String, Object> season = Map.of("name", "New Year", "startDate", "2026-03-15", "endDate", "2026-04-20");
        UUID id = id(call(post(FINANCE + "seasons"), season, 201));
        call(post(FINANCE + "seasons"), Map.of("name", "new year", "startDate", "2026-03-15", "endDate", "2026-04-20"), 409);
        call(post(FINANCE + "seasons"), Map.of("name", "Wrong", "startDate", "2026-04-15", "endDate", "2026-03-20"), 400);
        call(put(FINANCE + "seasons/" + id), Map.of("name", "Avurudu", "startDate", "2026-03-15", "endDate", "2026-04-20"), 200);
        assertThat(call(get(FINANCE + "seasons"), null, 200).findValuesAsText("name")).isEqualTo(List.of("Avurudu"));
        call(delete(FINANCE + "seasons/" + id), null, 204);
        assertThat(call(get(FINANCE + "seasons"), null, 200)).isEmpty();
    }

    private void expense(String category, String amount, LocalDate date, UUID account) throws Exception {
        for (JsonNode c : call(get(FINANCE + "expense-categories"), null, 200)) {
            if (c.get("name").asText().equals(category)) {
                Map<String, Object> body = new HashMap<>(Map.of("categoryId", id(c), "amount", amount, "expenseDate", date));
                if (account != null) {
                    body.put("moneyAccountId", account);
                }
                call(post(FINANCE + "expenses"), body, 201);
                return;
            }
        }
        throw new AssertionError("No category " + category);
    }

    private static BigDecimal named(JsonNode amounts, String name) {
        for (JsonNode a : amounts) {
            if (a.get("name").asText().equals(name)) {
                return a.get("amount").decimalValue();
            }
        }
        throw new AssertionError("No amount for " + name + " in " + amounts);
    }
}
