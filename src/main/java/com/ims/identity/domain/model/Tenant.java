package com.ims.identity.domain.model;

import com.ims.common.GlobalEntity;
import com.ims.common.UuidV7;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@GlobalEntity
@Table(name = "tenants")
public class Tenant {

    public enum Status {
        ACTIVE,
        SUSPENDED,
        DELETED
    }

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id = UuidV7.generate();

    @Column(name = "slug", nullable = false, unique = true, length = 80)
    private String slug;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "status", nullable = false, length = 32)
    private String status = Status.ACTIVE.name();

    @Column(name = "base_currency", nullable = false, length = 3)
    private String baseCurrency = "LKR";

    @Column(name = "timezone", nullable = false, length = 64)
    private String timezone = "UTC";

    @Column(name = "logo_url", length = 500)
    private String logoUrl;

    @Column(name = "business_vertical", nullable = false, length = 32)
    private String businessVertical = BusinessVertical.TRADE_SPAREPARTS.name();

    @Column(name = "address", length = 500)
    private String address;

    @Column(name = "phone", length = 80)
    private String phone;

    /** Terms and conditions printed on the bill. */
    @Column(name = "bill_terms", length = 2000)
    private String billTerms;

    @Column(name = "bill_style", nullable = false, length = 32)
    private String billStyle = BillStyle.STANDARD.name();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getSlug() {
        return slug;
    }

    public void setSlug(String slug) {
        this.slug = slug;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getBaseCurrency() {
        return baseCurrency;
    }

    public void setBaseCurrency(String baseCurrency) {
        this.baseCurrency = baseCurrency;
    }

    public String getTimezone() {
        return timezone;
    }

    public void setTimezone(String timezone) {
        this.timezone = timezone;
    }

    public String getLogoUrl() {
        return logoUrl;
    }

    public void setLogoUrl(String logoUrl) {
        this.logoUrl = logoUrl;
    }

    public String getBusinessVertical() {
        return businessVertical;
    }

    public void setBusinessVertical(String businessVertical) {
        this.businessVertical = BusinessVertical.fromString(businessVertical).name();
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = trimToNull(address);
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = trimToNull(phone);
    }

    public String getBillTerms() {
        return billTerms;
    }

    public void setBillTerms(String billTerms) {
        this.billTerms = trimToNull(billTerms);
    }

    public String getBillStyle() {
        return billStyle;
    }

    public void setBillStyle(String billStyle) {
        this.billStyle = BillStyle.fromString(billStyle).name();
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
