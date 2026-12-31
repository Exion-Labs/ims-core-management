package com.ims.common.audit.snapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class PurchasingSnapshots {

    private PurchasingSnapshots() {
    }

    public record PoLineSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            BigDecimal quantity,
            BigDecimal received,
            BigDecimal unitPrice,
            BigDecimal discountPercent,
            BigDecimal lineTotal,
            UUID destinationLocationId,
            String reference
    ) {}

    public record PoExtraLineSnapshot(
            UUID id,
            String description,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal lineTotal
    ) {}

    public record PoPaymentSnapshot(
            UUID id,
            BigDecimal amount,
            String currency,
            String paymentMethod,
            String reference,
            Instant paidAt,
            boolean voided,
            String voidReason
    ) {}

    public record PurchaseOrderSnapshot(
            UUID id,
            String reference,
            UUID supplierId,
            String supplierName,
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
            String supplierReference,
            String notes,
            List<PoLineSnapshot> lines,
            List<PoExtraLineSnapshot> extraLines,
            List<PoPaymentSnapshot> payments,
            String guestName,
            String guestPhone
    ) {}

    public record RtvLineSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            UUID stockItemId,
            BigDecimal quantity,
            BigDecimal returnedQuantity,
            BigDecimal replacementReceivedQuantity,
            BigDecimal unitCost,
            String returnReason,
            String resolutionType
    ) {}

    public record RtvSettlementSnapshot(
            UUID id,
            String settlementType,
            BigDecimal amount,
            BigDecimal remainingCreditAmount,
            String currency,
            String reference,
            boolean voided,
            String voidReason
    ) {}

    public record PurchaseReturnSnapshot(
            UUID id,
            String reference,
            UUID supplierId,
            String supplierName,
            UUID purchaseOrderId,
            String purchaseOrderReference,
            String status,
            String currency,
            BigDecimal totalAmount,
            LocalDate targetDate,
            String notes,
            List<RtvLineSnapshot> lines,
            List<RtvSettlementSnapshot> settlements
    ) {}
}
