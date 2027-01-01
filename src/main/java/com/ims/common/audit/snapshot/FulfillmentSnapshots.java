package com.ims.common.audit.snapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class FulfillmentSnapshots {

    private FulfillmentSnapshots() {
    }

    public record SoLineSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            BigDecimal quantity,
            BigDecimal shipped,
            BigDecimal allocated,
            BigDecimal salePrice,
            BigDecimal discountPercent,
            BigDecimal lineTotal,
            String reference
    ) {}

    public record SoShipmentSnapshot(
            UUID id,
            String reference,
            String trackingNumber,
            String invoiceNumber,
            String carrier,
            LocalDate shipmentDate,
            boolean shipped
    ) {}

    public record SoPaymentSnapshot(
            UUID id,
            BigDecimal amount,
            String currency,
            String paymentMethod,
            String receiptNumber,
            String reference,
            Instant paidAt,
            boolean voided,
            String voidReason
    ) {}

    public record SalesOrderSnapshot(
            UUID id,
            String reference,
            UUID customerId,
            String customerName,
            String status,
            String currency,
            String paymentTerms,
            LocalDate issueDate,
            LocalDate targetDate,
            LocalDate dueDate,
            String discountType,
            BigDecimal discountValue,
            BigDecimal subtotalAmount,
            BigDecimal totalAmount,
            BigDecimal paidAmount,
            BigDecimal balanceDue,
            String paymentStatus,
            String customerReference,
            String notes,
            List<SoLineSnapshot> lines,
            List<SoShipmentSnapshot> shipments,
            List<SoPaymentSnapshot> payments,
            String guestName,
            String guestPhone
    ) {}

    public record ReceiptAllocationSnapshot(
            UUID salesOrderPaymentId,
            UUID salesOrderId,
            String salesOrderReference,
            BigDecimal amount,
            boolean voided
    ) {}

    public record CustomerReceiptSnapshot(
            UUID id,
            String receiptNumber,
            UUID customerId,
            String customerName,
            BigDecimal amount,
            BigDecimal unappliedAmount,
            String currency,
            String paymentMethod,
            String reference,
            Instant receivedAt,
            String notes,
            boolean voided,
            String voidReason,
            List<ReceiptAllocationSnapshot> allocations
    ) {}

    public record RmaLineSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            UUID stockItemId,
            BigDecimal quantity,
            BigDecimal receivedQuantity,
            BigDecimal unitPrice,
            String returnReason,
            String disposition
    ) {}

    public record RmaSettlementSnapshot(
            UUID id,
            String settlementType,
            BigDecimal amount,
            BigDecimal remainingCreditAmount,
            String currency,
            String reference,
            boolean voided,
            String voidReason
    ) {}

    public record ReturnOrderSnapshot(
            UUID id,
            String reference,
            UUID customerId,
            String customerName,
            UUID salesOrderId,
            String salesOrderReference,
            UUID replacementSalesOrderId,
            String status,
            String currency,
            BigDecimal totalAmount,
            LocalDate targetDate,
            String notes,
            List<RmaLineSnapshot> lines,
            List<RmaSettlementSnapshot> settlements
    ) {}

    public record TransferLineSnapshot(
            UUID id,
            UUID stockItemId,
            UUID partId,
            String partIpn,
            BigDecimal quantity
    ) {}

    public record TransferOrderSnapshot(
            UUID id,
            String reference,
            UUID sourceLocationId,
            String sourceLocationName,
            UUID destinationLocationId,
            String destinationLocationName,
            String status,
            String notes,
            List<TransferLineSnapshot> lines
    ) {}

    public record AppointmentServiceSnapshot(
            UUID partId,
            String serviceName,
            int durationMins,
            int bufferMins,
            BigDecimal unitPrice
    ) {}

    public record AppointmentSnapshot(
            UUID id,
            String reference,
            UUID customerId,
            String customerName,
            String guestName,
            String guestPhone,
            String serviceTitle,
            UUID partId,
            UUID salesOrderId,
            Instant scheduledAt,
            int durationMins,
            String assignedLead,
            String location,
            String status,
            Instant arrivedAt,
            Instant completedAt,
            String notes,
            List<AppointmentServiceSnapshot> services
    ) {}
}
