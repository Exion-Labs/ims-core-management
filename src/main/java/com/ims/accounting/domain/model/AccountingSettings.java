package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** One row for each tenant, created when setup begins. The books are started when activatedAt is set. */
@Entity
@Table(name = "accounting_settings")
public class AccountingSettings extends VersionedTenantEntity {

    @Column(name = "financial_year_start_month", nullable = false)
    private int financialYearStartMonth = 4;

    /** Null until the user answers. */
    @Column(name = "vat_registered")
    private Boolean vatRegistered;

    @Column(name = "books_start_date")
    private LocalDate booksStartDate;

    @Column(name = "closed_through_date")
    private LocalDate closedThroughDate;

    @Column(name = "activated_at")
    private Instant activatedAt;

    @Column(name = "activated_by")
    private UUID activatedBy;

    /** Entered during setup. Null when the user has not entered it. */
    @Column(name = "opening_loans", precision = 19, scale = 2)
    private BigDecimal openingLoans;

    @Column(name = "opening_equipment", precision = 19, scale = 2)
    private BigDecimal openingEquipment;

    public void enterSetup(Boolean vatRegistered, BigDecimal openingLoans, BigDecimal openingEquipment) {
        this.vatRegistered = vatRegistered;
        this.openingLoans = openingLoans;
        this.openingEquipment = openingEquipment;
    }

    public void start(LocalDate date, UUID startedBy) {
        this.booksStartDate = date;
        this.activatedAt = Instant.now();
        this.activatedBy = startedBy;
    }

    public void setFinancialYearStartMonth(int month) { this.financialYearStartMonth = month; }
    public void setClosedThroughDate(LocalDate date) { this.closedThroughDate = date; }
    public BigDecimal getOpeningLoans() { return openingLoans; }
    public BigDecimal getOpeningEquipment() { return openingEquipment; }
    public int getFinancialYearStartMonth() { return financialYearStartMonth; }
    public Boolean getVatRegistered() { return vatRegistered; }
    public LocalDate getBooksStartDate() { return booksStartDate; }
    public LocalDate getClosedThroughDate() { return closedThroughDate; }
    public Instant getActivatedAt() { return activatedAt; }
    public UUID getActivatedBy() { return activatedBy; }

    public boolean isStarted() {
        return activatedAt != null;
    }
}
