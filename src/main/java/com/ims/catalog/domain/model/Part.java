package com.ims.catalog.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Core Part master record supporting variants (variantOfId), revisions (revisionOfId), and engineering flags.
 */
@Entity
@Table(name = "parts")
public class Part extends VersionedTenantEntity {

    @Column(name = "ipn", nullable = false, length = 100)
    private String ipn;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "category_id")
    private UUID categoryId;

    @Column(name = "revision", nullable = false, length = 32)
    private String revision = "A";

    @Column(name = "revision_of_id")
    private UUID revisionOfId;

    @Column(name = "variant_of_id")
    private UUID variantOfId;

    @Column(name = "unit", nullable = false, length = 32)
    private String unit = "pcs";

    @Column(name = "minimum_stock", nullable = false, precision = 19, scale = 4)
    private BigDecimal minimumStock = BigDecimal.ZERO;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "locked", nullable = false)
    private boolean locked = false;

    @Column(name = "assembly", nullable = false)
    private boolean assembly = false;

    @Column(name = "component", nullable = false)
    private boolean component = true;

    @Column(name = "trackable", nullable = false)
    private boolean trackable = false;

    @Column(name = "purchaseable", nullable = false)
    private boolean purchaseable = true;

    @Column(name = "salable", nullable = false)
    private boolean salable = false;

    @Column(name = "virtual", nullable = false)
    private boolean virtual = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "item_type", nullable = false, length = 16)
    private ItemType itemType = ItemType.GOODS;

    @Column(name = "service_duration_mins")
    private Integer serviceDurationMins;

    @Column(name = "service_buffer_mins", nullable = false)
    private int serviceBufferMins = 0;

    public String getIpn() {
        return ipn;
    }

    public void setIpn(String ipn) {
        this.ipn = ipn;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public UUID getCategoryId() {
        return categoryId;
    }

    public void setCategoryId(UUID categoryId) {
        this.categoryId = categoryId;
    }

    public String getRevision() {
        return revision;
    }

    public void setRevision(String revision) {
        this.revision = revision;
    }

    public UUID getRevisionOfId() {
        return revisionOfId;
    }

    public void setRevisionOfId(UUID revisionOfId) {
        this.revisionOfId = revisionOfId;
    }

    public UUID getVariantOfId() {
        return variantOfId;
    }

    public void setVariantOfId(UUID variantOfId) {
        this.variantOfId = variantOfId;
    }

    public String getUnit() {
        return unit;
    }

    public void setUnit(String unit) {
        this.unit = unit;
    }

    public BigDecimal getMinimumStock() {
        return minimumStock;
    }

    public void setMinimumStock(BigDecimal minimumStock) {
        this.minimumStock = minimumStock;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
    }

    public boolean isAssembly() {
        return assembly;
    }

    public void setAssembly(boolean assembly) {
        this.assembly = assembly;
    }

    public boolean isComponent() {
        return component;
    }

    public void setComponent(boolean component) {
        this.component = component;
    }

    public boolean isTrackable() {
        return trackable;
    }

    public void setTrackable(boolean trackable) {
        this.trackable = trackable;
    }

    public boolean isPurchaseable() {
        return purchaseable;
    }

    public void setPurchaseable(boolean purchaseable) {
        this.purchaseable = purchaseable;
    }

    public boolean isSalable() {
        return salable;
    }

    public void setSalable(boolean salable) {
        this.salable = salable;
    }

    public boolean isVirtual() {
        return virtual;
    }

    public ItemType getItemType() {
        return itemType;
    }

    /** Keeps the legacy virtual flag in step with the item type. */
    public void setItemType(ItemType itemType) {
        this.itemType = itemType;
        this.virtual = itemType == ItemType.SERVICE;
    }

    public boolean isService() {
        return itemType == ItemType.SERVICE;
    }

    public Integer getServiceDurationMins() {
        return serviceDurationMins;
    }

    public void setServiceDurationMins(Integer serviceDurationMins) {
        this.serviceDurationMins = serviceDurationMins;
    }

    public int getServiceBufferMins() {
        return serviceBufferMins;
    }

    public void setServiceBufferMins(int serviceBufferMins) {
        this.serviceBufferMins = serviceBufferMins;
    }
}
