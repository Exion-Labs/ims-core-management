package com.ims.purchasing.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "purchase_return_line_items")
public class PurchaseReturnLineItem extends VersionedTenantEntity {

    @Column(name = "purchase_return_order_id", nullable = false)
    private UUID purchaseReturnOrderId;

    @Column(name = "stock_item_id", nullable = false)
    private UUID stockItemId;

    @Column(name = "part_id", nullable = false)
    private UUID partId;

    @Column(name = "supplier_part_id")
    private UUID supplierPartId;

    @Column(name = "purchase_order_line_item_id")
    private UUID purchaseOrderLineItemId;

    @Column(name = "source_return_order_line_id")
    private UUID sourceReturnOrderLineId;

    @Column(name = "quantity", nullable = false, precision = 19, scale = 4)
    private BigDecimal quantity;

    @Column(name = "unit_debit_price", nullable = false, precision = 19, scale = 6)
    private BigDecimal unitDebitPrice = BigDecimal.ZERO;

    @Column(name = "expected_replacement_qty", nullable = false, precision = 19, scale = 4)
    private BigDecimal expectedReplacementQty = BigDecimal.ZERO;

    @Column(name = "replacement_received_qty", nullable = false, precision = 19, scale = 4)
    private BigDecimal replacementReceivedQty = BigDecimal.ZERO;

    @Column(name = "reason", length = 250)
    private String reason;

    @Column(name = "notes", length = 500)
    private String notes;

    public BigDecimal remainingReplacementQty() {
        return expectedReplacementQty.subtract(replacementReceivedQty).max(BigDecimal.ZERO);
    }

    public UUID getPurchaseReturnOrderId() { return purchaseReturnOrderId; }
    public void setPurchaseReturnOrderId(UUID purchaseReturnOrderId) { this.purchaseReturnOrderId = purchaseReturnOrderId; }
    public UUID getStockItemId() { return stockItemId; }
    public void setStockItemId(UUID stockItemId) { this.stockItemId = stockItemId; }
    public UUID getPartId() { return partId; }
    public void setPartId(UUID partId) { this.partId = partId; }
    public UUID getSupplierPartId() { return supplierPartId; }
    public void setSupplierPartId(UUID supplierPartId) { this.supplierPartId = supplierPartId; }
    public UUID getPurchaseOrderLineItemId() { return purchaseOrderLineItemId; }
    public void setPurchaseOrderLineItemId(UUID purchaseOrderLineItemId) { this.purchaseOrderLineItemId = purchaseOrderLineItemId; }
    public UUID getSourceReturnOrderLineId() { return sourceReturnOrderLineId; }
    public void setSourceReturnOrderLineId(UUID sourceReturnOrderLineId) { this.sourceReturnOrderLineId = sourceReturnOrderLineId; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }
    public BigDecimal getUnitDebitPrice() { return unitDebitPrice; }
    public void setUnitDebitPrice(BigDecimal unitDebitPrice) { this.unitDebitPrice = unitDebitPrice; }
    public BigDecimal getExpectedReplacementQty() { return expectedReplacementQty; }
    public void setExpectedReplacementQty(BigDecimal expectedReplacementQty) { this.expectedReplacementQty = expectedReplacementQty; }
    public BigDecimal getReplacementReceivedQty() { return replacementReceivedQty; }
    public void setReplacementReceivedQty(BigDecimal replacementReceivedQty) { this.replacementReceivedQty = replacementReceivedQty; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
}
