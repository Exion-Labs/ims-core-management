package com.ims.fulfillment.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "return_orders")
public class ReturnOrder extends VersionedTenantEntity {

    public enum ResolutionType {
        REFUND,
        EXCHANGE,
        MIXED,
        STORE_CREDIT
    }

    @Column(nullable = false, length = 64)
    private String reference;

    @Column(name = "customer_id", nullable = false)
    private UUID customerId;

    @Column(name = "sales_order_id")
    private UUID salesOrderId;

    @Column(nullable = false, length = 32)
    private String status = "PENDING";

    @Column(nullable = false, length = 3)
    private String currency = "LKR";

    @Column(name = "resolution_type", nullable = false, length = 24)
    private String resolutionType = ResolutionType.REFUND.name();

    @Column(name = "replacement_sales_order_id")
    private UUID replacementSalesOrderId;

    @Column(name = "restocking_fee", nullable = false, precision = 19, scale = 4)
    private BigDecimal restockingFee = BigDecimal.ZERO;

    /** The fee already recorded as income. Null on returns completed or settled by earlier versions. */
    @Column(name = "recognized_fee", precision = 19, scale = 2)
    private BigDecimal recognizedFee = BigDecimal.ZERO;

    @Column(length = 500)
    private String description;

    @Column(name = "target_date")
    private LocalDate targetDate;

    @Column(name = "completion_date")
    private LocalDate completionDate;

    @Column(columnDefinition = "text")
    private String notes;

    public String getReference() { return reference; }
    public void setReference(String reference) { this.reference = reference; }
    public UUID getCustomerId() { return customerId; }
    public void setCustomerId(UUID customerId) { this.customerId = customerId; }
    public UUID getSalesOrderId() { return salesOrderId; }
    public void setSalesOrderId(UUID salesOrderId) { this.salesOrderId = salesOrderId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public String getResolutionType() { return resolutionType; }
    public void setResolutionType(String resolutionType) { this.resolutionType = resolutionType; }
    public UUID getReplacementSalesOrderId() { return replacementSalesOrderId; }
    public void setReplacementSalesOrderId(UUID replacementSalesOrderId) { this.replacementSalesOrderId = replacementSalesOrderId; }
    public BigDecimal getRestockingFee() { return restockingFee; }
    public void setRestockingFee(BigDecimal restockingFee) { this.restockingFee = restockingFee; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public LocalDate getTargetDate() { return targetDate; }
    public void setTargetDate(LocalDate targetDate) { this.targetDate = targetDate; }
    public LocalDate getCompletionDate() { return completionDate; }
    public void setCompletionDate(LocalDate completionDate) { this.completionDate = completionDate; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    public BigDecimal getRecognizedFee() { return recognizedFee; }
    public void setRecognizedFee(BigDecimal recognizedFee) { this.recognizedFee = recognizedFee; }
}
