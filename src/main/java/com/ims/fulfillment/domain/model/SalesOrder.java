package com.ims.fulfillment.domain.model;

import com.ims.common.VersionedTenantEntity;
import com.ims.shared.PaymentTermsUtils;
import com.ims.shared.WalkInGuest;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "sales_orders")
public class SalesOrder extends VersionedTenantEntity {

    @Column(nullable = false, length = 64)
    private String reference;

    @Column(name = "customer_id", nullable = false)
    private UUID customerId;

    /** Set only on a walk-in order, where the customer is the shared record of the tenant. */
    @Column(name = "guest_name", length = 150)
    private String guestName;

    @Column(name = "guest_phone", length = 40)
    private String guestPhone;

    /** The user who created the order, kept as it was at that time. */
    @Column(name = "salesperson_name", length = 200)
    private String salespersonName;

    @Column(name = "customer_reference", length = 128)
    private String customerReference;

    @Column(length = 500)
    private String description;

    @Column(nullable = false, length = 32)
    private String status = "PENDING";

    @Column(nullable = false, length = 3)
    private String currency = "LKR";

    @Column(name = "discount_type", nullable = false, length = 16)
    private String discountType = "NONE";

    @Column(name = "discount_value", nullable = false, precision = 19, scale = 6)
    private BigDecimal discountValue = BigDecimal.ZERO;

    @Column(name = "order_date")
    private LocalDate orderDate;

    @Column(name = "target_date")
    private LocalDate targetDate;

    @Column(name = "shipment_date")
    private LocalDate shipmentDate;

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

    /** The highest unpaid balance that was approved above the customer's credit limit. */
    @Column(name = "credit_approved_amount", precision = 19, scale = 2)
    private BigDecimal creditApprovedAmount;

    @Column(name = "credit_approved_by")
    private UUID creditApprovedBy;

    @Column(name = "credit_approved_by_name")
    private String creditApprovedByName;

    @Column(name = "credit_approved_at")
    private Instant creditApprovedAt;

    @Column(name = "credit_approval_reason", length = 500)
    private String creditApprovalReason;

    @Column(columnDefinition = "text")
    private String notes;

    public String getReference() { return reference; }
    public void setReference(String reference) { this.reference = reference; }
    public UUID getCustomerId() { return customerId; }
    public void setCustomerId(UUID customerId) { this.customerId = customerId; }
    public String getGuestName() { return guestName; }
    public String getGuestPhone() { return guestPhone; }
    public String getSalespersonName() { return salespersonName; }
    public void setSalespersonName(String salespersonName) { this.salespersonName = salespersonName; }
    public boolean isWalkIn() { return guestName != null; }

    public void setGuest(WalkInGuest guest) {
        guestName = guest.name();
        guestPhone = guest.phone();
    }

    public String getCustomerReference() { return customerReference; }
    public void setCustomerReference(String customerReference) { this.customerReference = customerReference; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public String getDiscountType() { return discountType; }
    public void setDiscountType(String discountType) { this.discountType = discountType; }
    public BigDecimal getDiscountValue() { return discountValue; }
    public void setDiscountValue(BigDecimal discountValue) { this.discountValue = discountValue; }
    public LocalDate getOrderDate() { return orderDate; }
    public void setOrderDate(LocalDate orderDate) { this.orderDate = orderDate; }
    public LocalDate getTargetDate() { return targetDate; }
    public void setTargetDate(LocalDate targetDate) { this.targetDate = targetDate; }
    public LocalDate getShipmentDate() { return shipmentDate; }
    public void setShipmentDate(LocalDate shipmentDate) { this.shipmentDate = shipmentDate; }
    public String getPaymentStatus() { return paymentStatus; }
    public void setPaymentStatus(String paymentStatus) { this.paymentStatus = paymentStatus; }
    public String getPaymentTerms() { return paymentTerms; }
    public void setPaymentTerms(String paymentTerms) { this.paymentTerms = paymentTerms; }
    public LocalDate getDueDate() { return dueDate; }
    public void setDueDate(LocalDate dueDate) { this.dueDate = dueDate; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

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

    /** Used when a delivery is undone; null when nothing remains delivered. */
    public void resetLastDelivery(LocalDate deliveredOn) {
        lastDeliveryDate = deliveredOn;
        if (dueFromDelivery) {
            dueDate = PaymentTermsUtils.dueAfterDelivery(paymentTerms, deliveredOn);
        }
    }

    public LocalDate getLastDeliveryDate() {
        return lastDeliveryDate;
    }

    public void approveCredit(BigDecimal amount, UUID approvedBy, String approvedByName, Instant approvedAt, String reason) {
        creditApprovedAmount = amount;
        creditApprovedBy = approvedBy;
        creditApprovedByName = approvedByName;
        creditApprovedAt = approvedAt;
        creditApprovalReason = reason;
    }

    public BigDecimal getCreditApprovedAmount() { return creditApprovedAmount; }
    public UUID getCreditApprovedBy() { return creditApprovedBy; }
    public String getCreditApprovedByName() { return creditApprovedByName; }
    public Instant getCreditApprovedAt() { return creditApprovedAt; }
    public String getCreditApprovalReason() { return creditApprovalReason; }
}
