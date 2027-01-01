package com.ims.purchasing.domain.model;

import com.ims.common.VersionedTenantEntity;
import com.ims.shared.PaymentTermsUtils;
import com.ims.shared.WalkInGuest;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Inbound Purchase Order with state machine:
 * PENDING -> PLACED -> IN_PROGRESS -> COMPLETE (or ON_HOLD / CANCELLED).
 */
@Entity
@Table(name = "purchase_orders")
public class PurchaseOrder extends VersionedTenantEntity {

    public enum Status {
        PENDING,
        PLACED,
        IN_PROGRESS,
        COMPLETE,
        ON_HOLD,
        CANCELLED
    }

    @Column(name = "reference", nullable = false, length = 64)
    private String reference;

    @Column(name = "description", length = 500)
    private String description;

    @Column(name = "supplier_id", nullable = false)
    private UUID supplierId;

    /** Set only on a walk-in purchase, where the supplier is the shared record of the tenant. */
    @Column(name = "guest_name", length = 150)
    private String guestName;

    @Column(name = "guest_phone", length = 40)
    private String guestPhone;

    @Column(name = "supplier_reference", length = 120)
    private String supplierReference;

    @Column(name = "status", nullable = false, length = 32)
    private String status = Status.PENDING.name();

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "LKR";

    @Column(name = "discount_type", nullable = false, length = 16)
    private String discountType = "NONE";

    @Column(name = "discount_value", nullable = false, precision = 19, scale = 6)
    private BigDecimal discountValue = BigDecimal.ZERO;

    @Column(name = "destination_location_id")
    private UUID destinationLocationId;

    @Column(name = "issue_date")
    private LocalDate issueDate;

    @Column(name = "target_date")
    private LocalDate targetDate;

    @Column(name = "complete_date")
    private LocalDate completeDate;

    @Column(name = "payment_status", nullable = false, length = 24)
    private String paymentStatus = "UNPAID";

    @Column(name = "payment_terms", nullable = false, length = 24)
    private String paymentTerms = "DUE_ON_RECEIPT";

    @Column(name = "due_date")
    private LocalDate dueDate;

    /** Date of the latest shipment, service delivery or receipt. */
    @Column(name = "last_delivery_date")
    private LocalDate lastDeliveryDate;

    /** The due date is set from the latest delivery. False when the date was entered or the order has no credit days. */
    @Column(name = "due_from_delivery", nullable = false)
    private boolean dueFromDelivery;

    @Column(name = "notes", columnDefinition = "text")
    private String notes;

    public String getGuestName() { return guestName; }
    public String getGuestPhone() { return guestPhone; }
    public boolean isWalkIn() { return guestName != null; }

    public void setGuest(WalkInGuest guest) {
        guestName = guest.name();
        guestPhone = guest.phone();
    }

    public String getReference() {
        return reference;
    }

    public void setReference(String reference) {
        this.reference = reference;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public UUID getSupplierId() {
        return supplierId;
    }

    public void setSupplierId(UUID supplierId) {
        this.supplierId = supplierId;
    }

    public String getSupplierReference() {
        return supplierReference;
    }

    public void setSupplierReference(String supplierReference) {
        this.supplierReference = supplierReference;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getDiscountType() {
        return discountType;
    }

    public void setDiscountType(String discountType) {
        this.discountType = discountType;
    }

    public BigDecimal getDiscountValue() {
        return discountValue;
    }

    public void setDiscountValue(BigDecimal discountValue) {
        this.discountValue = discountValue;
    }

    public UUID getDestinationLocationId() {
        return destinationLocationId;
    }

    public void setDestinationLocationId(UUID destinationLocationId) {
        this.destinationLocationId = destinationLocationId;
    }

    public LocalDate getIssueDate() {
        return issueDate;
    }

    public void setIssueDate(LocalDate issueDate) {
        this.issueDate = issueDate;
    }

    public LocalDate getTargetDate() {
        return targetDate;
    }

    public void setTargetDate(LocalDate targetDate) {
        this.targetDate = targetDate;
    }

    public LocalDate getCompleteDate() {
        return completeDate;
    }

    public void setCompleteDate(LocalDate completeDate) {
        this.completeDate = completeDate;
    }

    public String getPaymentStatus() {
        return paymentStatus;
    }

    public void setPaymentStatus(String paymentStatus) {
        this.paymentStatus = paymentStatus;
    }

    public String getPaymentTerms() {
        return paymentTerms;
    }

    public void setPaymentTerms(String paymentTerms) {
        this.paymentTerms = paymentTerms;
    }

    public LocalDate getDueDate() {
        return dueDate;
    }

    public void setDueDate(LocalDate dueDate) {
        this.dueDate = dueDate;
    }

    public void applyTerms(PaymentTermsUtils.ResolvedTerms resolved) {
        paymentTerms = resolved.terms().name();
        dueDate = resolved.dueDate();
        dueFromDelivery = resolved.dueFromDelivery();
    }

    /** A delivery entered late does not move the date back. */
    public void recordDelivery(LocalDate deliveredOn) {
        if (lastDeliveryDate == null || deliveredOn.isAfter(lastDeliveryDate)) {
            resetLastDelivery(deliveredOn);
        }
    }

    private void resetLastDelivery(LocalDate deliveredOn) {
        lastDeliveryDate = deliveredOn;
        if (dueFromDelivery) {
            dueDate = PaymentTermsUtils.dueAfterDelivery(paymentTerms, deliveredOn);
        }
    }

    public LocalDate getLastDeliveryDate() {
        return lastDeliveryDate;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }
}
