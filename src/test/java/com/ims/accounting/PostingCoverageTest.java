package com.ims.accounting;

import com.ims.fulfillment.application.AppointmentCheckoutService;
import com.ims.fulfillment.application.AppointmentService;
import com.ims.fulfillment.application.ReturnOrderService;
import com.ims.fulfillment.application.SalesOrderService;
import com.ims.fulfillment.application.TransferOrderService;
import com.ims.accounting.application.ExpenseService;
import com.ims.accounting.application.FinanceSetupService;
import com.ims.accounting.application.MoneyMovementService;
import com.ims.accounting.application.SeasonService;
import com.ims.manufacturing.application.BuildService;
import com.ims.purchasing.application.PurchaseOrderService;
import com.ims.purchasing.application.PurchaseReturnOrderService;
import com.ims.stock.application.StockService;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lists every method that changes data, with the ledger event it posts or the reason it posts none. A new method
 * fails this test until that decision is written here.
 */
class PostingCoverageTest {

    private static final String NOTHING_MOVED = "None: no goods or money move";
    private static final String THROUGH_ORDER = "Posted by SalesOrderService";

    private static final String BY_CALLER = "Posted by the order or return that calls it";
    private static final String SAME_VALUE = "None: the total stock value does not change";
    private static final String COUNTERS = "None: changes planning counters only";
    private static final String NO_REVIEW = "None: Data Review must be empty before the books start";
    private static final String BEFORE_START = "None: runs only when the books start, before the opening balances are calculated";
    private static final String BLOCKED = "None: rejected after the books start";

    private static final Map<Class<?>, Map<String, String>> DECISIONS = Map.of(
            SalesOrderService.class, Map.ofEntries(
                    entry("createSalesOrder", NOTHING_MOVED),
                    entry("createWalkInOrder", NOTHING_MOVED),
                    entry("updatePaymentTerms", NOTHING_MOVED),
                    entry("addLineItem", NOTHING_MOVED),
                    entry("addBookedServiceLine", NOTHING_MOVED),
                    entry("updateLineItem", "None: the value of shipped units cannot change"),
                    entry("updateOrderDiscount", "None: rejected after goods have shipped"),
                    entry("deleteLineItem", "None: rejected after goods have shipped"),
                    entry("deallocateAllocation", NOTHING_MOVED),
                    entry("issueSalesOrder", NOTHING_MOVED),
                    entry("approveCredit", NOTHING_MOVED),
                    entry("lockCustomerCredit", NOTHING_MOVED),
                    entry("checkCreditLimit", NOTHING_MOVED),
                    entry("createShipment", NOTHING_MOVED),
                    entry("allocateStock", NOTHING_MOVED),
                    entry("completeShipment", "GOODS_SHIPPED"),
                    entry("deliverServices", "SERVICES_DELIVERED"),
                    entry("undoServiceDelivery", "SERVICE_DELIVERY_UNDONE"),
                    entry("cancelSalesOrder", "None: rejected after goods or money have moved"),
                    entry("closeRemaining", "ORDER_ROUNDING when the total changes by a cent"),
                    entry("restoreCancelledOrder", "None: Data Review must be empty before the books start"),
                    entry("enterMissingLinePrice", "None: Data Review must be empty before the books start"),
                    entry("recalculatePaymentStatus", NOTHING_MOVED),
                    entry("recordMissingRevenue", BEFORE_START),
                    entry("refreshExchangeCredit", "CUSTOMER_CREDIT_APPLIED or CUSTOMER_PAYMENT_VOIDED"),
                    entry("recordPayment", "CUSTOMER_PAYMENT, CUSTOMER_ADVANCE_APPLIED, or CUSTOMER_CREDIT_APPLIED"),
                    entry("voidPayment", "CUSTOMER_PAYMENT_VOIDED"),
                    entry("createCustomerPaymentReceipt", "CUSTOMER_PAYMENT"),
                    entry("voidCustomerPaymentReceipt", "CUSTOMER_PAYMENT_VOIDED"),
                    entry("issueCreditNote", "PRICE_REDUCTION"),
                    entry("voidCreditNote", "PRICE_REDUCTION_VOIDED"),
                    entry("refundReceipt", "CUSTOMER_ADVANCE_REFUNDED"),
                    entry("voidReceiptRefund", "CUSTOMER_ADVANCE_REFUND_VOIDED"),
                    entry("onExchangeRateUpdated", "None: other currencies are rejected before the books start")),
            ReturnOrderService.class, Map.ofEntries(
                    entry("createReturnOrder", NOTHING_MOVED),
                    entry("updateReturnOrder", "None: the fee is locked once it has been recorded"),
                    entry("addLineItem", NOTHING_MOVED),
                    entry("updateLineItem", NOTHING_MOVED),
                    entry("deleteLineItem", NOTHING_MOVED),
                    entry("enterMissingLinePrice", "None: Data Review must be empty before the books start"),
                    entry("recordMissingAmounts", BEFORE_START),
                    entry("receiveLineItem", "CUSTOMER_RETURN_RECEIVED and RESTOCKING_FEE"),
                    entry("createOrLinkReplacementOrder", "CUSTOMER_CREDIT_APPLIED for credit already earned"),
                    entry("recordSettlement", "CUSTOMER_RETURN_SETTLED or CUSTOMER_CREDIT_APPLIED, and RESTOCKING_FEE"),
                    entry("voidSettlement", "CUSTOMER_RETURN_SETTLEMENT_VOIDED or CUSTOMER_PAYMENT_VOIDED, and RESTOCKING_FEE"),
                    entry("cancelReturnOrder", "None: rejected after goods or money have moved")),
            AppointmentCheckoutService.class, Map.of("checkout", THROUGH_ORDER),
            AppointmentService.class, Map.ofEntries(
                    entry("createAppointment", NOTHING_MOVED),
                    entry("updateAppointment", NOTHING_MOVED),
                    entry("updateStatus", NOTHING_MOVED),
                    entry("reopenAppointment", NOTHING_MOVED),
                    entry("lockForCheckout", NOTHING_MOVED),
                    entry("completeCheckout", THROUGH_ORDER)),
            TransferOrderService.class, Map.of(
                    "createTransferOrder", NOTHING_MOVED,
                    "addLineItem", NOTHING_MOVED,
                    "dispatchTransfer", "None: the total stock value does not change",
                    "receiveTransfer", "None: the total stock value does not change"),
            PurchaseOrderService.class, Map.ofEntries(
                    entry("createPurchaseOrder", NOTHING_MOVED),
                    entry("updatePaymentTerms", NOTHING_MOVED),
                    entry("addLineItem", NOTHING_MOVED),
                    entry("updateLineItem", "None: the value of received packs cannot change"),
                    entry("updateOrderDiscount", "None: rejected after goods were received"),
                    entry("removeLineItem", "None: rejected after goods were received"),
                    entry("addExtraLine", "PURCHASE_EXTRA_COST when goods have already been received"),
                    entry("placeOrder", NOTHING_MOVED),
                    entry("holdOrder", NOTHING_MOVED),
                    entry("cancelOrder", "None: rejected after goods or money have moved"),
                    entry("closeRemaining", "ORDER_ROUNDING when the total changes by a cent"),
                    entry("restoreCancelledOrder", NO_REVIEW),
                    entry("enterMissingLinePrice", NO_REVIEW),
                    entry("enterMissingExtraPrice", NO_REVIEW),
                    entry("recordMissingReceivedValue", BEFORE_START),
                    entry("recalculatePaymentStatus", NOTHING_MOVED),
                    entry("receiveLineItems", "GOODS_RECEIVED, with the extra costs"),
                    entry("recordPayment", "SUPPLIER_PAYMENT or SUPPLIER_CREDIT_APPLIED"),
                    entry("voidPayment", "SUPPLIER_PAYMENT_VOIDED")),
            PurchaseReturnOrderService.class, Map.ofEntries(
                    entry("createPurchaseReturnOrder", NOTHING_MOVED),
                    entry("addLineItem", NOTHING_MOVED),
                    entry("updateLineItem", NOTHING_MOVED),
                    entry("enterMissingLinePrice", NO_REVIEW),
                    entry("deleteLineItem", NOTHING_MOVED),
                    entry("shipToSupplier", "SUPPLIER_RETURN_SENT"),
                    entry("receiveReplacements", "SUPPLIER_REPLACEMENT_RECEIVED"),
                    entry("updateReplacementExpectation", NOTHING_MOVED),
                    entry("recordSettlement", "SUPPLIER_RETURN_SETTLED or SUPPLIER_CREDIT_APPLIED"),
                    entry("voidSettlement", "SUPPLIER_RETURN_SETTLEMENT_VOIDED or SUPPLIER_PAYMENT_VOIDED"),
                    entry("cancelOrder", NOTHING_MOVED)),
            StockService.class, Map.ofEntries(
                    entry("createStock", "STOCK_GAINED"),
                    entry("createStockForDocument", BY_CALLER),
                    entry("countStock", "STOCK_GAINED or STOCK_LOST"),
                    entry("addStock", "STOCK_GAINED"),
                    entry("removeStock", "STOCK_LOST"),
                    entry("transferStock", SAME_VALUE),
                    entry("splitStock", SAME_VALUE),
                    entry("mergeStock", SAME_VALUE),
                    entry("serializeStock", SAME_VALUE),
                    entry("correctCost", "STOCK_COST_CORRECTED or STOCK_GAINED"),
                    entry("writeDown", "STOCK_WRITTEN_DOWN"),
                    entry("updateStockStatus", "STOCK_LOST or STOCK_GAINED"),
                    entry("adjustOnOrderDelta", COUNTERS),
                    entry("adjustAllocatedToBuildsDelta", COUNTERS),
                    entry("adjustInProductionDelta", COUNTERS),
                    entry("adjustAllocatedToSalesDelta", COUNTERS),
                    entry("completeBuildOutputItem", BLOCKED),
                    entry("installStockItemIntoAssembly", BLOCKED),
                    entry("shipStockItemToCustomer", BY_CALLER),
                    entry("shipAllocatedStockToCustomer", BY_CALLER),
                    entry("returnStockItemFromCustomer", BY_CALLER),
                    entry("returnStockToSupplier", BY_CALLER),
                    entry("createTestTemplate", NOTHING_MOVED),
                    entry("recordTestResult", "Through updateStockStatus"),
                    entry("commitImportedStockRow", "Through createStock")),
            BuildService.class, Map.ofEntries(
                    entry("createBuildOrder", BLOCKED),
                    entry("startBuild", BLOCKED),
                    entry("allocateStock", BLOCKED),
                    entry("autoAllocateFifo", BLOCKED),
                    entry("createBuildOutput", BLOCKED),
                    entry("completeBuildOutput", BLOCKED),
                    entry("cancelBuild", COUNTERS)));

    private static final Map<Class<?>, Map<String, String>> FINANCE_DECISIONS = Map.of(
            ExpenseService.class, Map.of(
                    "createCategory", NOTHING_MOVED,
                    "updateCategory", NOTHING_MOVED,
                    "record", "EXPENSE",
                    "pay", "EXPENSE_PAID",
                    "voidExpense", "Reversal of EXPENSE and EXPENSE_PAID, or EXPENSE_VOIDED"),
            MoneyMovementService.class, Map.of(
                    "record", "The event named by the type of the entry",
                    "voidMovement", "Reversal of the entry"),
            FinanceSetupService.class, Map.of(
                    "begin", NOTHING_MOVED,
                    "update", NOTHING_MOVED,
                    "setFinancialYear", NOTHING_MOVED,
                    "start", "OPENING_BALANCES",
                    "close", NOTHING_MOVED),
            SeasonService.class, Map.of("create", NOTHING_MOVED, "update", NOTHING_MOVED, "delete", NOTHING_MOVED));

    @Test
    void everyMethodThatChangesDataHasAPostingDecision() {
        DECISIONS.forEach(PostingCoverageTest::assertComplete);
        FINANCE_DECISIONS.forEach(PostingCoverageTest::assertComplete);
    }

    private static void assertComplete(Class<?> service, Map<String, String> decisions) {
        assertThat(changingMethods(service)).as("Methods of %s", service.getSimpleName()).isEqualTo(new TreeSet<>(decisions.keySet()));
    }

    private static TreeSet<String> changingMethods(Class<?> service) {
        return Arrays.stream(service.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()) && !m.isSynthetic())
                .filter(m -> changesData(service, m))
                .map(Method::getName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static boolean changesData(Class<?> service, Method method) {
        Transactional tx = method.isAnnotationPresent(Transactional.class)
                ? method.getAnnotation(Transactional.class) : service.getAnnotation(Transactional.class);
        return tx != null && !tx.readOnly();
    }
}
