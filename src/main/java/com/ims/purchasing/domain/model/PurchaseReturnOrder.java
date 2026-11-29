package com.ims.purchasing.domain.model;

import com.ims.common.VersionedTenantEntity;
import com.ims.common.audit.Audited;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "purchase_return_orders")
@Audited
public class PurchaseReturnOrder extends VersionedTenantEntity {

    public enum Status {
        PENDING,
        SHIPPED,
        IN_PROGRESS,
        COMPLETE,
        CANCELLED
    }

    public enum ResolutionType {
        REPLACEMENT,
        REFUND,
        CREDIT_NOTE,
        MIXED
    }

    @Column(name = "reference", nullable = false, length = 64)
    private String reference;

    @Column(name = "supplier_id", nullable = false)
    private UUID supplierId;

    @Column(name = "purchase_order_id")
    private UUID purchaseOrderId;

    @Column(name = "status", nullable = false, length = 32)
    private String status = Status.PENDING.name();

    @Column(name = "resolution_type", nullable = false, length = 24)
    private String resolutionType = ResolutionType.REPLACEMENT.name();

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "USD";

    @Column(name = "shipped_date")
    private LocalDate shippedDate;

    @Column(name = "target_date")
    private LocalDate targetDate;

    @Column(name = "completion_date")
    private LocalDate completionDate;

    @Column(name = "tracking_number", length = 128)
    private String trackingNumber;

    @Column(name = "carrier", length = 128)
    private String carrier;

    @Column(name = "debit_note_reference", length = 128)
    private String debitNoteReference;

    @Column(name = "description", length = 500)
    private String description;

    @Column(name = "notes", columnDefinition = "text")
    private String notes;

    public String getReference() { return reference; }
    public void setReference(String reference) { this.reference = reference; }
    public UUID getSupplierId() { return supplierId; }
    public void setSupplierId(UUID supplierId) { this.supplierId = supplierId; }
    public UUID getPurchaseOrderId() { return purchaseOrderId; }
    public void setPurchaseOrderId(UUID purchaseOrderId) { this.purchaseOrderId = purchaseOrderId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getResolutionType() { return resolutionType; }
    public void setResolutionType(String resolutionType) { this.resolutionType = resolutionType; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public LocalDate getShippedDate() { return shippedDate; }
    public void setShippedDate(LocalDate shippedDate) { this.shippedDate = shippedDate; }
    public LocalDate getTargetDate() { return targetDate; }
    public void setTargetDate(LocalDate targetDate) { this.targetDate = targetDate; }
    public LocalDate getCompletionDate() { return completionDate; }
    public void setCompletionDate(LocalDate completionDate) { this.completionDate = completionDate; }
    public String getTrackingNumber() { return trackingNumber; }
    public void setTrackingNumber(String trackingNumber) { this.trackingNumber = trackingNumber; }
    public String getCarrier() { return carrier; }
    public void setCarrier(String carrier) { this.carrier = carrier; }
    public String getDebitNoteReference() { return debitNoteReference; }
    public void setDebitNoteReference(String debitNoteReference) { this.debitNoteReference = debitNoteReference; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
}
