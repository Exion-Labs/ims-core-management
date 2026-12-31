package com.ims.stock.domain.model;

import com.ims.common.VersionedTenantEntity;
import com.ims.shared.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Physical batch or serialized stock instance of a Part.
 * High-churn movements are recorded in StockItemTracking (not AuditEvent).
 */
@Entity
@Table(name = "stock_items")
public class StockItem extends VersionedTenantEntity {

    public enum Status {
        OK,
        ATTENTION,
        DAMAGED,
        DESTROYED,
        REJECTED,
        LOST,
        QUARANTINED,
        RETURNED,
        IN_TRANSIT
    }

    /** Where the lot came from, when no purchase explains it. */
    public enum Origin {
        FOUND,
        OWNER,
        CUSTOMER_RETURN
    }

    @Column(name = "part_id", nullable = false)
    private UUID partId;

    @Column(name = "location_id")
    private UUID locationId;

    @Column(name = "parent_item_id")
    private UUID parentItemId;

    @Column(name = "installed_in_id")
    private UUID installedInId;

    @Column(name = "customer_id")
    private UUID customerId;

    @Column(name = "quantity", nullable = false, precision = 19, scale = 4)
    private BigDecimal quantity = BigDecimal.ZERO;

    @Column(name = "serial_number", length = 100)
    private String serialNumber;

    @Column(name = "batch_code", length = 100)
    private String batchCode;

    @Column(name = "status", nullable = false, length = 32)
    private String status = Status.OK.name();

    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    @Column(name = "purchase_price", precision = 19, scale = 6)
    private BigDecimal purchasePrice;

    /** What the lot's units cost in total. Null when the unit cost is unknown. */
    @Column(name = "book_value", precision = 19, scale = 2)
    private BigDecimal bookValue;

    @Column(name = "currency", length = 3)
    private String currency;

    @Column(name = "packaging", length = 120)
    private String packaging;

    @Column(name = "is_building", nullable = false)
    private boolean building = false;

    @Column(name = "custom_barcode", length = 128)
    private String customBarcode;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", length = 24)
    private Origin origin;

    /** The part of this lot's value that counts as stock of the business. It must match StockItemRepository.sumOwnedStock. */
    public BigDecimal ownedValue() {
        return isOwned() ? Money.round(bookValue) : Money.ZERO;
    }

    public boolean isOwned() {
        return customerId == null && installedInId == null && !building && quantity.signum() > 0
                && !Status.RETURNED.name().equals(status) && !Status.LOST.name().equals(status) && !Status.DESTROYED.name().equals(status);
    }

    public boolean countsTowardInStock() {
        if (building || customerId != null || installedInId != null) {
            return false;
        }
        return Status.OK.name().equals(status) || Status.ATTENTION.name().equals(status);
    }

    public UUID getPartId() {
        return partId;
    }

    public void setPartId(UUID partId) {
        this.partId = partId;
    }

    public UUID getLocationId() {
        return locationId;
    }

    public void setLocationId(UUID locationId) {
        this.locationId = locationId;
    }

    public UUID getParentItemId() {
        return parentItemId;
    }

    public void setParentItemId(UUID parentItemId) {
        this.parentItemId = parentItemId;
    }

    public UUID getInstalledInId() {
        return installedInId;
    }

    public void setInstalledInId(UUID installedInId) {
        this.installedInId = installedInId;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public void setCustomerId(UUID customerId) {
        this.customerId = customerId;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }


    public String getSerialNumber() {
        return serialNumber;
    }

    public void setSerialNumber(String serialNumber) {
        this.serialNumber = serialNumber;
    }

    public String getBatchCode() {
        return batchCode;
    }

    public void setBatchCode(String batchCode) {
        this.batchCode = batchCode;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDate getExpiryDate() {
        return expiryDate;
    }

    public void setExpiryDate(LocalDate expiryDate) {
        this.expiryDate = expiryDate;
    }

    public BigDecimal getPurchasePrice() {
        return purchasePrice;
    }

    public BigDecimal getBookValue() {
        return bookValue;
    }

    /** Sets the quantity and unit cost of a new lot. A null cost means unknown. */
    public void open(BigDecimal quantity, BigDecimal unitCost) {
        this.quantity = quantity;
        changeUnitCost(unitCost);
    }

    /** Uses the value on the source document, which can differ by a cent from quantity multiplied by unit cost. */
    public void useDocumentValue(BigDecimal value) {
        this.bookValue = value;
    }

    public void changeUnitCost(BigDecimal unitCost) {
        this.purchasePrice = unitCost;
        this.bookValue = unitCost == null ? null : Money.amount(quantity, unitCost);
    }

    /**
     * Removes units and returns the value that leaves with them, or null when the cost is unknown.
     * The lot keeps the rounded value of the remaining units, so cents are never lost or created
     * however many times the lot is divided.
     */
    public BigDecimal deduct(BigDecimal units) {
        BigDecimal remaining = quantity.subtract(units);
        this.quantity = remaining;
        if (bookValue == null) {
            return null;
        }
        BigDecimal kept = remaining.signum() <= 0
                ? Money.ZERO
                : Money.amount(remaining, purchasePrice).min(bookValue);
        BigDecimal value = bookValue.subtract(kept);
        this.bookValue = kept;
        return value;
    }

    /** Moves units and their value from another lot into this new lot. */
    public void takeFrom(StockItem source, BigDecimal units) {
        this.bookValue = source.deduct(units);
        this.quantity = units;
        this.purchasePrice = source.purchasePrice;
        this.currency = source.currency;
        this.origin = source.origin;
    }

    /** Adds units at the given unit cost, or at the lot's own cost when it is null. */
    public void increase(BigDecimal units, BigDecimal unitCost) {
        if (unitCost != null && quantity.signum() == 0) {
            open(units, unitCost);
            return;
        }
        if (unitCost != null && unitCost.compareTo(purchasePrice) != 0) {
            absorb(units, Money.amount(units, unitCost), units.multiply(unitCost));
            return;
        }
        this.quantity = quantity.add(units);
        if (bookValue != null) {
            this.bookValue = bookValue.add(Money.amount(units, purchasePrice));
        }
    }

    /**
     * Adds units with a known cost to a lot with a known cost. The book values are added together. The unit cost
     * becomes the weighted average, calculated from the unrounded cost so that low-priced items stay accurate.
     */
    public void absorb(BigDecimal units, BigDecimal value, BigDecimal unroundedCost) {
        BigDecimal total = quantity.multiply(purchasePrice).add(unroundedCost);
        this.quantity = quantity.add(units);
        this.bookValue = bookValue.add(value);
        this.purchasePrice = Money.unitPrice(total, quantity);
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getPackaging() {
        return packaging;
    }

    public void setPackaging(String packaging) {
        this.packaging = packaging;
    }

    public boolean isBuilding() {
        return building;
    }

    public void setBuilding(boolean building) {
        this.building = building;
    }

    public Origin getOrigin() {
        return origin;
    }

    public void setOrigin(Origin origin) {
        this.origin = origin;
    }

    public String getCustomBarcode() {
        return customBarcode;
    }

    public void setCustomBarcode(String customBarcode) {
        this.customBarcode = customBarcode;
    }
}
