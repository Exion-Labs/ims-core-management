package com.ims.accounting.domain.model;

import com.ims.common.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Header of a posted journal. The database rejects changes, deletions, and lines added later. */
@Entity
@Immutable
@Table(name = "gl_journals")
public class Journal extends BaseTenantEntity {

    @Column(name = "accounting_date", nullable = false)
    private LocalDate accountingDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 40)
    private LedgerEvent eventType;

    @Column(name = "source_type", nullable = false, length = 40)
    private String sourceType;

    @Column(name = "source_id", nullable = false)
    private UUID sourceId;

    @Column(name = "event_key", nullable = false, length = 200)
    private String eventKey;

    @Column(nullable = false, length = 500)
    private String description;

    @Column(name = "line_count", nullable = false)
    private int lineCount;

    @Column(name = "total_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "reverses_journal_id")
    private UUID reversesJournalId;

    protected Journal() {
    }

    public Journal(LocalDate accountingDate, LedgerEvent eventType, String sourceType, UUID sourceId, String eventKey,
                   String description, int lineCount, BigDecimal totalAmount, UUID reversesJournalId) {
        this.accountingDate = accountingDate;
        this.eventType = eventType;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.eventKey = eventKey;
        this.description = description;
        this.lineCount = lineCount;
        this.totalAmount = totalAmount;
        this.reversesJournalId = reversesJournalId;
    }

    public LocalDate getAccountingDate() { return accountingDate; }
    public LedgerEvent getEventType() { return eventType; }
    public String getSourceType() { return sourceType; }
    public UUID getSourceId() { return sourceId; }
    public String getEventKey() { return eventKey; }
    public String getDescription() { return description; }
    public int getLineCount() { return lineCount; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public UUID getReversesJournalId() { return reversesJournalId; }
}
