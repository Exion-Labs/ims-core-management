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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Purchases, supplier returns, and stock changes post to the ledger, which then agrees with the operational records. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class PurchaseAndStockPostingIntegrationTest extends LedgerTestBase {

    private static final String STOCK = "/api/v1/stock-items/";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void advanceIsUsedAsGoodsArriveAndExtraCostsGoToProfit() throws Exception {
        startBooks();
        UUID order = purchase("10", "100");
        call(post(PO + order + "/extra-lines"), Map.of("description", "Delivery", "unitPrice", 50), 200, 201);
        assertThat(total("PURCHASE_COSTS")).as("nothing is payable before the goods arrive").isEqualByComparingTo("0");
        UUID payment = paySupplier(order, "600");
        assertThat(balance("SUPPLIER_ADVANCES", order)).isEqualByComparingTo("600");
        receivePacks(order, "4");
        assertThat(balance("SUPPLIER_ADVANCES", order)).isEqualByComparingTo("150");
        assertThat(total("PURCHASE_COSTS")).isEqualByComparingTo("50");
        receivePacks(order, "6");
        assertThat(balance("ACCOUNTS_PAYABLE", order)).isEqualByComparingTo("-450");
        call(post(PO + order + "/extra-lines"), Map.of("description", "Late charge", "unitPrice", "9.995"), 200, 201);
        assertThat(balance("ACCOUNTS_PAYABLE", order)).isEqualByComparingTo("-460");
        call(post(PO + order + "/payments/" + payment + "/void"), Map.of("reason", "x"), 200);
        assertThat(balance("ACCOUNTS_PAYABLE", order)).isEqualByComparingTo("-1060");
        assertThat(cashBalance()).isEqualByComparingTo("0");
    }

    @Test
    void receiptsOfAnUnevenPriceAddUpToTheOrderTotal() throws Exception {
        startBooks();
        UUID order = purchase("3", "33.335");
        receivePacks(order, "1");
        receivePacks(order, "1");
        receivePacks(order, "1");
        assertThat(balance("ACCOUNTS_PAYABLE", order)).isEqualByComparingTo("-100.01");
        assertThat(ownedStock()).isEqualByComparingTo("100.01");
        call(post(PO + order + "/payments"), Map.of("amount", 1, "paymentMethod", "CASH"), 400, 422);
    }

    @Test
    void supplierReturnIsReplacedRefundedAndUsedAsCredit() throws Exception {
        startBooks();
        UUID order = purchase("10", "30");
        paySupplier(order, "300");
        UUID lot = receivePacks(order, "10");
        // The lot cost is 10 for each unit; the supplier takes the goods back at 9.
        UUID rtv = id(call(post("/api/v1/purchase-return-orders"), Map.of("supplierId", supplier, "purchaseOrderId", order, "resolutionType", "MIXED",
                "lines", List.of(Map.of("stockItemId", lot, "quantity", 10, "unitDebitPrice", 9, "expectedReplacementQty", 4))), 201));
        call(post(RTV + rtv + "/ship"), Map.of(), 200);
        assertThat(total("SUPPLIER_CREDIT")).isEqualByComparingTo("90");
        assertThat(total("PURCHASE_COSTS")).as("loss on the price").isEqualByComparingTo("10");
        UUID line = UUID.fromString(call(get(RTV + rtv), null, 200).get("lines").get(0).get("id").asText());
        call(post(RTV + rtv + "/receive-replacements"), Map.of("lines", List.of(Map.of("lineItemId", line, "quantity", 4, "locationId", location))), 200);
        assertThat(total("SUPPLIER_CREDIT")).isEqualByComparingTo("54");
        assertLedgerAgrees("replaced");

        UUID refund = settleRtv(rtv, "SUPPLIER_REFUND", "24", true);
        assertThat(cashBalance()).isEqualByComparingTo("-276");
        call(post(RTV + rtv + "/settlements/" + refund + "/void"), Map.of("reason", "x"), 200);
        settleRtv(rtv, "SUPPLIER_CREDIT_NOTE", "54", false);
        assertThat(total("SUPPLIER_CREDIT")).as("an unused credit note is still owed to us").isEqualByComparingTo("54");
        UUID next = purchase("1", "60");
        receivePacks(next, "1");
        call(post(PO + next + "/payments"), Map.of("amount", 54, "paymentMethod", "SUPPLIER_CREDIT_NOTE"), 200, 201);
        assertThat(total("SUPPLIER_CREDIT")).isEqualByComparingTo("0");
        assertThat(balance("ACCOUNTS_PAYABLE", next)).isEqualByComparingTo("-6");
    }

    @Test
    void returnAgainstAnUnpaidOrderReducesWhatIsOwed() throws Exception {
        startBooks();
        UUID order = purchase("2", "30");
        UUID lot = receivePacks(order, "2");
        UUID rtv = id(call(post("/api/v1/purchase-return-orders"), Map.of("supplierId", supplier, "purchaseOrderId", order, "resolutionType", "REFUND",
                "lines", List.of(Map.of("stockItemId", lot, "quantity", 3))), 201));
        call(post(RTV + rtv + "/ship"), Map.of(), 200);
        UUID offset = settleRtv(rtv, "PO_BALANCE_OFFSET", "30", false);
        assertThat(balance("ACCOUNTS_PAYABLE", order)).isEqualByComparingTo("-30");
        assertThat(total("SUPPLIER_CREDIT")).isEqualByComparingTo("0");
        call(post(RTV + rtv + "/settlements/" + offset + "/void"), Map.of("reason", "x"), 200);
        assertThat(balance("ACCOUNTS_PAYABLE", order)).isEqualByComparingTo("-60");
    }

    @Test
    void stockChangesPostByReason() throws Exception {
        startBooks();
        UUID found = lot("10", "5");
        assertThat(total("INVENTORY_LOSSES")).isEqualByComparingTo("-50");
        call(post("/api/v1/stock-items"), Map.of("partId", part, "locationId", location, "quantity", 4, "purchasePrice", 5,
                "suppliedByOwner", true), 201);
        assertThat(total("OWNER_CAPITAL")).isEqualByComparingTo("-20");
        call(post(STOCK + found + "/count"), Map.of("quantity", 8), 200);
        assertThat(total("INVENTORY_LOSSES")).isEqualByComparingTo("-40");
        call(post(STOCK + found + "/write-down"), Map.of("unitCost", 4, "reason", "Dusty"), 200);
        assertThat(total("INVENTORY_LOSSES")).isEqualByComparingTo("-32");
        call(post(STOCK + found + "/correct-cost"), Map.of("unitCost", 6, "reason", "Typing error"), 200);
        assertThat(total("STOCK_COST_CORRECTIONS")).isEqualByComparingTo("-16");
        call(post(STOCK + found + "/status"), Map.of("status", "LOST"), 200);
        assertThat(total("INVENTORY")).isEqualByComparingTo("20");
        assertLedgerAgrees("lost");
        call(post(STOCK + found + "/status"), Map.of("status", "OK"), 200);
        assertThat(total("INVENTORY")).isEqualByComparingTo("68");
        call(post(STOCK + found + "/remove"), Map.of("quantity", 8), 200);
    }

    @Test
    void aMissingCostIsPostedWhenItIsEnteredAlsoForGoodsAlreadySold() throws Exception {
        startBooks();
        UUID lot = id(call(post("/api/v1/stock-items"), Map.of("partId", part, "locationId", location, "quantity", 10, "suppliedByOwner", true), 201));
        assertThat(total("INVENTORY")).isEqualByComparingTo("0");
        UUID order = order(line(part, "4", "20"));
        ship(order, lot, "4");
        UUID sold = jdbc.queryForObject("select id from stock_items where customer_id = ?", UUID.class, customer);
        call(post(STOCK + lot + "/correct-cost"), Map.of("unitCost", 7, "reason", "Bill found"), 200);
        call(post(STOCK + sold + "/correct-cost"), Map.of("unitCost", 7, "reason", "Bill found"), 200);
        assertThat(total("INVENTORY")).isEqualByComparingTo("42");
        assertThat(total("COST_OF_GOODS_SOLD")).isEqualByComparingTo("28");
        assertThat(total("OWNER_CAPITAL")).isEqualByComparingTo("-70");
        call(post(STOCK + sold + "/split"), Map.of("splitQuantity", 1), 400, 409, 422);
    }

    @Test
    void lostStockCannotBeSoldAndBuildsAreBlocked() throws Exception {
        startBooks();
        UUID lot = lot("10", "5");
        UUID order = order(line(part, "2", "20"));
        UUID shipment = allocate(order, lot, "2");
        call(post(STOCK + lot + "/status"), Map.of("status", "LOST"), 200);
        call(post(SO + order + "/shipments/" + shipment + "/complete"), null, 400, 409, 422);
        call(post("/api/v1/builds"), Map.of("partId", part, "quantity", 1), 400, 403, 409, 422);
    }

    /** Uneven prices, pack sizes, and percentage discounts are used on purpose, so that rounding differences occur. */
    @Test
    void ledgerAgreesAfterEveryStepOfRandomSequences() throws Exception {
        for (long seed = 11; seed <= 12; seed++) {
            Random random = new Random(seed);
            if (seed > 11) {
                setUp();
            }
            startBooks();
            List<UUID> orders = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                UUID order = id(call(post("/api/v1/purchase-orders"), Map.of("supplierId", supplier, "currency", "LKR"), 201));
                call(post(PO + order + "/lines"), purchaseLine("7", "9.999333"), 200, 201);
                call(post(PO + order + "/lines"), purchaseLine("5", "33.335"), 200, 201);
                call(patch(PO + order + "/discount"), Map.of("discountType", "PERCENT", "discountValue", 7.5), 200);
                call(post(PO + order + "/place"), null, 200);
                receiveLine(order, 0, "1");
                orders.add(order);
            }
            int done = 0;
            for (int step = 0; step < 45; step++) {
                String action = step(random, orders.get(random.nextInt(orders.size())));
                done += action.endsWith("ok") ? 1 : 0;
                assertLedgerAgrees("seed " + seed + ", step " + step + ", " + action);
            }
            assertThat(done).as("steps accepted with seed " + seed).isGreaterThan(22);
        }
    }

    private String step(Random random, UUID order) throws Exception {
        String amount = (1 + random.nextInt(60)) + "." + (10 + random.nextInt(90));
        List<Map<String, Object>> lots = jdbc.queryForList("select id, quantity from stock_items where tenant_id = ? and customer_id is null "
                + "and quantity > 0 and status in ('OK', 'LOST') order by id", tenant.tenantId());
        Map<String, Object> lot = lots.isEmpty() ? null : lots.get(random.nextInt(lots.size()));
        String stock = lot == null ? null : STOCK + lot.get("id");
        BigDecimal quantity = lot == null ? null : (BigDecimal) lot.get("quantity");
        int action = random.nextInt(16);
        if (lot == null && action > 6) {
            return "no stock";
        }
        return switch (action) {
            case 0, 1, 2 -> "receive " + attempt(post(PO + order + "/receive"), Map.of("lines", List.of(Map.of(
                    "lineItemId", lineId(order, random.nextInt(2)), "quantityPacks", 1 + random.nextInt(3), "locationId", location))));
            case 3 -> "pay " + attempt(post(PO + order + "/payments"), Map.of("amount", amount, "paymentMethod", "CASH", "moneyAccountId", cash));
            case 4 -> {
                List<UUID> payments = jdbc.queryForList("select id from purchase_order_payments where purchase_order_id = ? and not voided", UUID.class, order);
                yield payments.isEmpty() ? "nothing to void" : "void " + attempt(
                        post(PO + order + "/payments/" + payments.get(random.nextInt(payments.size())) + "/void"), Map.of("reason", "Random"));
            }
            case 5 -> "extra " + attempt(post(PO + order + "/extra-lines"), Map.of("description", "Extra", "unitPrice", "3.335", "quantity", 3));
            case 6 -> random.nextInt(3) == 0 ? "close " + attempt(post(PO + order + "/close-remaining"), null)
                    : "add lot " + attempt(post("/api/v1/stock-items"), Map.of("partId", part, "locationId", location, "quantity", "2.5", "purchasePrice", "3.333333"));
            case 7 -> "count " + attempt(post(stock + "/count"), Map.of("quantity", random.nextInt(12)));
            case 8 -> "add " + attempt(post(stock + "/add"), Map.of("quantity", "1.5", "unitCost", "4.444444"));
            case 9 -> "remove " + attempt(post(stock + "/remove"), Map.of("quantity", 1));
            case 10 -> "status " + attempt(post(stock + "/status"), Map.of("status", random.nextBoolean() ? "LOST" : "OK"));
            case 11 -> "cost " + attempt(post(stock + (random.nextBoolean() ? "/correct-cost" : "/write-down")),
                    Map.of("unitCost", "2.777777", "reason", "Random"));
            case 12 -> "split " + attempt(post(stock + "/split"), Map.of("splitQuantity", "0.7"));
            case 13 -> "merge " + attempt(post("/api/v1/stock-items/merge"), Map.of("stockItemIds",
                    List.of(lot.get("id"), lots.get(random.nextInt(lots.size())).get("id"))));
            case 14 -> {
                UUID rtv = id(call(post("/api/v1/purchase-return-orders"), Map.of("supplierId", supplier, "purchaseOrderId", order, "resolutionType", "REFUND"), 201));
                Map<String, Object> line = new HashMap<>(Map.of("stockItemId", lot.get("id"), "quantity", quantity.min(BigDecimal.valueOf(2)),
                        "unitDebitPrice", "3.335", "expectedReplacementQty", quantity.min(BigDecimal.ONE)));
                String added = attempt(post(RTV + rtv + "/lines"), line);
                yield "return " + (added.equals("ok") ? attempt(post(RTV + rtv + "/ship"), Map.of()) : added);
            }
            default -> settleRandomReturn(random);
        };
    }

    private String settleRandomReturn(Random random) throws Exception {
        List<UUID> returns = jdbc.queryForList("select id from purchase_return_orders where tenant_id = ? and status in ('SHIPPED', 'IN_PROGRESS') order by id",
                UUID.class, tenant.tenantId());
        if (returns.isEmpty()) {
            return "no return";
        }
        UUID rtv = returns.get(random.nextInt(returns.size()));
        JsonNode view = call(get(RTV + rtv), null, 200);
        return switch (random.nextInt(3)) {
            case 0 -> "replacement " + attempt(post(RTV + rtv + "/receive-replacements"), Map.of("lines", List.of(Map.of(
                    "lineItemId", view.get("lines").get(0).get("id").asText(), "quantity", "0.3", "locationId", location))));
            case 1 -> "offset " + attempt(post(RTV + rtv + "/settlements"), Map.of("settlementType", "PO_BALANCE_OFFSET", "amount", "1.11"));
            default -> "refund " + attempt(post(RTV + rtv + "/settlements"),
                    Map.of("settlementType", "SUPPLIER_REFUND", "amount", "1.13", "moneyAccountId", cash));
        };
    }
}
