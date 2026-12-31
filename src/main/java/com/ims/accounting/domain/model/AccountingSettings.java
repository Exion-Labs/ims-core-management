package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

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
