package com.ims.common.audit;

import com.ims.common.audit.snapshot.FulfillmentSnapshots.AppointmentSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.CustomerReceiptSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.ReturnOrderSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.SalesOrderSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.TransferOrderSnapshot;

import java.util.Map;

public final class FulfillmentAuditEntry {

    private FulfillmentAuditEntry() {
    }

    public static AuditEntry createSo(SalesOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.SALES_ORDER, after.id(), after.reference(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editSo(SalesOrderSnapshot before, SalesOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.SALES_ORDER, after.id(), after.reference(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry soAction(
            AuditAction action,
            SalesOrderSnapshot before,
            SalesOrderSnapshot after,
            String reason,
            String correlationId,
            Map<String, Object> details
    ) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.SALES_ORDER, after.id(), after.reference(),
                action, AuditOutcome.SUCCESS, reason, correlationId, null, before, after, details
        );
    }

    public static AuditEntry createReceipt(CustomerReceiptSnapshot after, Map<String, Object> details) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.CUSTOMER_PAYMENT_RECEIPT, after.id(), after.receiptNumber(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, after.receiptNumber(), null, null, after, details
        );
    }

    public static AuditEntry voidReceipt(CustomerReceiptSnapshot before, CustomerReceiptSnapshot after, String reason) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.CUSTOMER_PAYMENT_RECEIPT, after.id(), after.receiptNumber(),
                AuditAction.VOID_PAYMENT, AuditOutcome.SUCCESS, reason, after.receiptNumber(), null, before, after, Map.of()
        );
    }

    public static AuditEntry receiptRefund(
            AuditAction action, CustomerReceiptSnapshot before, CustomerReceiptSnapshot after, String reason, Map<String, Object> details
    ) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.CUSTOMER_PAYMENT_RECEIPT, after.id(), after.receiptNumber(),
                action, AuditOutcome.SUCCESS, reason, after.receiptNumber(), null, before, after, details
        );
    }

    public static AuditEntry createRma(ReturnOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.RETURN_ORDER, after.id(), after.reference(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editRma(ReturnOrderSnapshot before, ReturnOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.RETURN_ORDER, after.id(), after.reference(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry rmaAction(
            AuditAction action,
            ReturnOrderSnapshot before,
            ReturnOrderSnapshot after,
            String reason,
            Map<String, Object> details
    ) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.RETURN_ORDER, after.id(), after.reference(),
                action, AuditOutcome.SUCCESS, reason, after.reference(), null, before, after, details
        );
    }

    public static AuditEntry createTransfer(TransferOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.TRANSFER_ORDER, after.id(), after.reference(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editTransfer(TransferOrderSnapshot before, TransferOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.TRANSFER_ORDER, after.id(), after.reference(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry transferAction(AuditAction action, TransferOrderSnapshot before, TransferOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.TRANSFER_ORDER, after.id(), after.reference(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry createAppointment(AppointmentSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.APPOINTMENT, after.id(), after.reference(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editAppointment(AppointmentSnapshot before, AppointmentSnapshot after) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.APPOINTMENT, after.id(), after.reference(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry appointmentAction(AuditAction action, AppointmentSnapshot before, AppointmentSnapshot after, String reason) {
        return new AuditEntry(
                AuditCategory.FULFILLMENT, AuditEntityType.APPOINTMENT, after.id(), after.reference(),
                action, AuditOutcome.SUCCESS, reason, null, null, before, after, Map.of()
        );
    }
}
