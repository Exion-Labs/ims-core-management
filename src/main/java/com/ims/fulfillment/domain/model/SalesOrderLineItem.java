package com.ims.fulfillment.domain.model;

import com.ims.common.BaseTenantEntity;
import com.ims.shared.Money;
import com.ims.shared.OrderDiscountCalculator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "sales_order_line_items")
public class SalesOrderLineItem extends BaseTenantEntity {

    @Column(name = "sales_order_id", nullable = false)
    private UUID salesOrderId;

    @Column(name = "part_id", nullable = false)
    private UUID partId;

    @Column(nullable = false, precision = 19, scale = 6)
    private BigDecimal quantity;

    @Column(nullable = false, precision = 19, scale = 6)
    private BigDecimal shipped = BigDecimal.ZERO;

    @Column(name = "sale_price", precision = 19, scale = 6)
    private BigDecimal salePrice;

    @Column(name = "sale_price_currency", length = 3)
    private String salePriceCurrency;

    @Column(name = "discount_percent", nullable = false, precision = 7, scale = 4)
    private BigDecimal discountPercent = BigDecimal.ZERO;

    @Column(name = "order_discount_per_unit", precision = 24, scale = 10)
    private BigDecimal orderDiscountPerUnit;

    @Column(name = "order_discount_units", precision = 19, scale = 6)
    private BigDecimal orderDiscountUnits;

    /** Net sale value of the units shipped or delivered so far. Null when none, or when recorded before V32. */
    @Column(name = "delivered_revenue", precision = 19, scale = 2)
    private BigDecimal deliveredRevenue;

    @Column(length = 128)
    private String reference;

    @Column(columnDefinition = "text")
    private String notes;

    public UUID getSalesOrderId() { return salesOrderId; }
    public void setSalesOrderId(UUID salesOrderId) { this.salesOrderId = salesOrderId; }
    public UUID getPartId() { return partId; }
    public void setPartId(UUID partId) { this.partId = partId; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }
    public BigDecimal getShipped() { return shipped; }
    public BigDecimal getSalePrice() { return salePrice; }
    public void setSalePrice(BigDecimal salePrice) { this.salePrice = salePrice; }
    public String getSalePriceCurrency() { return salePriceCurrency; }
    public void setSalePriceCurrency(String salePriceCurrency) { this.salePriceCurrency = salePriceCurrency; }
    public BigDecimal getDiscountPercent() { return discountPercent; }
    public void setDiscountPercent(BigDecimal discountPercent) { this.discountPercent = discountPercent; }
    public String getReference() { return reference; }
    public void setReference(String reference) { this.reference = reference; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    public BigDecimal getOrderDiscountPerUnit() { return orderDiscountPerUnit; }
    public BigDecimal getOrderDiscountUnits() { return orderDiscountUnits; }

    public BigDecimal getDeliveredRevenue() { return deliveredRevenue; }

    /**
     * Records units as shipped or delivered and returns their share of the line total. The running value is
     * rounded, not each part, so that the parts always add up to the line total.
     */
    public BigDecimal deliver(BigDecimal units, BigDecimal lineTotal) {
        BigDecimal before = deliveredValue(lineTotal);
        shipped = shipped.add(units);
        deliveredRevenue = valueOfShipped(lineTotal);
        return deliveredRevenue.subtract(before);
    }

    public void recordMissingRevenue(BigDecimal lineTotal) {
        if (deliveredRevenue == null && shipped.signum() > 0) {
            deliveredRevenue = valueOfShipped(lineTotal);
        }
    }

    public void undoDelivery() {
        shipped = BigDecimal.ZERO;
        deliveredRevenue = null;
    }

    public void addDeliveredRevenue(BigDecimal amount) {
        deliveredRevenue = deliveredRevenue.add(amount);
    }

    /** Revenue recorded for the shipped units, or their calculated value when an earlier version did not record it. */
    public BigDecimal deliveredValue(BigDecimal lineTotal) {
        return deliveredRevenue != null ? deliveredRevenue : valueOfShipped(lineTotal);
    }

    private BigDecimal valueOfShipped(BigDecimal lineTotal) {
        return lineTotal.multiply(shipped).divide(quantity, Money.SCALE, Money.ROUNDING);
    }

    /** Saves this line's share of a fixed order discount, or clears it when null. */
    public void setOrderDiscountShare(OrderDiscountCalculator.DiscountShare share) {
        this.orderDiscountPerUnit = share != null ? share.perUnit() : null;
        this.orderDiscountUnits = share != null ? share.units() : null;
    }
}
