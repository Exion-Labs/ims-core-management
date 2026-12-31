package com.ims.fulfillment.domain.model;

import com.ims.common.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "return_order_line_items")
public class ReturnOrderLineItem extends BaseTenantEntity {

    @Column(name = "return_order_id", nullable = false)
    private UUID returnOrderId;

    @Column(name = "stock_item_id")
    private UUID stockItemId;

    @Column(name = "part_id", nullable = false)
    private UUID partId;

    @Column(name = "sales_order_line_item_id")
    private UUID salesOrderLineItemId;

    @Column(name = "serial_number", length = 100)
    private String serialNumber;

    @Column(nullable = false, precision = 19, scale = 6)
    private BigDecimal quantity = BigDecimal.ONE;

    @Column(name = "unit_credit_price", nullable = false, precision = 19, scale = 6)
    private BigDecimal unitCreditPrice = BigDecimal.ZERO;

    /** Total credit, fixed when the goods are received. Null before that and on lines received by earlier versions. */
    @Column(name = "credit_amount", precision = 19, scale = 2)
    private BigDecimal creditAmount;

    @Column(name = "price_overridden", nullable = false)
    private boolean priceOverridden = false;

    @Column(name = "received_location_id")
    private UUID receivedLocationId;

    @Column(nullable = false, length = 32)
    private String outcome = "PENDING";

    @Column(columnDefinition = "text")
    private String notes;

    public UUID getReturnOrderId() { return returnOrderId; }
    public void setReturnOrderId(UUID returnOrderId) { this.returnOrderId = returnOrderId; }
    public UUID getStockItemId() { return stockItemId; }
    public void setStockItemId(UUID stockItemId) { this.stockItemId = stockItemId; }
    public UUID getPartId() { return partId; }
    public void setPartId(UUID partId) { this.partId = partId; }
    public UUID getSalesOrderLineItemId() { return salesOrderLineItemId; }
    public void setSalesOrderLineItemId(UUID salesOrderLineItemId) { this.salesOrderLineItemId = salesOrderLineItemId; }
    public String getSerialNumber() { return serialNumber; }
    public void setSerialNumber(String serialNumber) { this.serialNumber = serialNumber; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }
    public BigDecimal getUnitCreditPrice() { return unitCreditPrice; }
    public void setUnitCreditPrice(BigDecimal unitCreditPrice) { this.unitCreditPrice = unitCreditPrice; }
    public boolean isPriceOverridden() { return priceOverridden; }
    public void setPriceOverridden(boolean priceOverridden) { this.priceOverridden = priceOverridden; }
    public UUID getReceivedLocationId() { return receivedLocationId; }
    public void setReceivedLocationId(UUID receivedLocationId) { this.receivedLocationId = receivedLocationId; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String outcome) { this.outcome = outcome; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    public BigDecimal getCreditAmount() { return creditAmount; }
    public void setCreditAmount(BigDecimal creditAmount) { this.creditAmount = creditAmount; }
}
