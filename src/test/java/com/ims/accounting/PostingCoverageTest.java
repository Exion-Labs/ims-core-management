package com.ims.accounting;

import com.ims.fulfillment.application.AppointmentCheckoutService;
import com.ims.fulfillment.application.AppointmentService;
import com.ims.fulfillment.application.ReturnOrderService;
import com.ims.fulfillment.application.SalesOrderService;
import com.ims.fulfillment.application.TransferOrderService;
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

    private static final Map<Class<?>, Map<String, String>> DECISIONS = Map.of(
            SalesOrderService.class, Map.ofEntries(
                    entry("createSalesOrder", NOTHING_MOVED),
                    entry("updatePaymentTerms", NOTHING_MOVED),
                    entry("addLineItem", NOTHING_MOVED),
                    entry("addBookedServiceLine", NOTHING_MOVED),
                    entry("updateLineItem", "None: the value of shipped units cannot change"),
                    entry("updateOrderDiscount", "None: rejected after goods have shipped"),
                    entry("deleteLineItem", "None: rejected after goods have shipped"),
                    entry("deallocateAllocation", NOTHING_MOVED),
                    entry("issueSalesOrder", NOTHING_MOVED),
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
                    entry("recordPayment", "CUSTOMER_PAYMENT, CUSTOMER_ADVANCE_APPLIED, or CUSTOMER_CREDIT_APPLIED"),
                    entry("voidPayment", "CUSTOMER_PAYMENT_VOIDED"),
                    entry("createCustomerPaymentReceipt", "CUSTOMER_PAYMENT"),
                    entry("voidCustomerPaymentReceipt", "CUSTOMER_PAYMENT_VOIDED"),
                    entry("onExchangeRateUpdated", "None: other currencies are rejected before the books start")),
            ReturnOrderService.class, Map.ofEntries(
                    entry("createReturnOrder", NOTHING_MOVED),
                    entry("updateReturnOrder", "None: the fee is locked once it has been recorded"),
                    entry("addLineItem", NOTHING_MOVED),
                    entry("updateLineItem", NOTHING_MOVED),
                    entry("deleteLineItem", NOTHING_MOVED),
                    entry("enterMissingLinePrice", "None: Data Review must be empty before the books start"),
                    entry("receiveLineItem", "CUSTOMER_RETURN_RECEIVED and RESTOCKING_FEE"),
                    entry("createOrLinkReplacementOrder", "None: the replacement order posts its own shipment"),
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
                    "receiveTransfer", "None: the total stock value does not change"));

    @Test
    void everyMethodThatChangesDataHasAPostingDecision() {
        DECISIONS.forEach((service, decisions) -> assertThat(changingMethods(service))
                .as("Methods of %s", service.getSimpleName())
                .isEqualTo(new TreeSet<>(decisions.keySet())));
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
