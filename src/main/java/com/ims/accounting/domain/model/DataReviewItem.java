package com.ims.accounting.domain.model;

import com.ims.accounting.spi.DataReviewType;
import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** An entry saved before the calculation rules changed. Rows are created by migration V33 only. */
@Entity
@Table(name = "data_review_items")
public class DataReviewItem extends VersionedTenantEntity {

    public enum Resolution {
        CORRECT,
        KEEP
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "review_type", nullable = false, updatable = false, length = 40)
    private DataReviewType reviewType;

    @Column(name = "entity_id", nullable = false, updatable = false)
    private UUID entityId;

    /** The recalculated cost of a merged lot. Null when the cost of a merged part is unknown, and for other types. */
    @Column(name = "suggested_price", updatable = false, precision = 19, scale = 6)
    private BigDecimal suggestedPrice;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private Resolution resolution;

    @Column(length = 500)
    private String note;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by")
    private UUID resolvedBy;

    public DataReviewType getReviewType() { return reviewType; }
    public UUID getEntityId() { return entityId; }
    public BigDecimal getSuggestedPrice() { return suggestedPrice; }
    public boolean isResolved() { return resolution != null; }

    public void resolve(Resolution resolution, String note, UUID userId) {
        this.resolution = resolution;
        this.note = note;
        this.resolvedAt = Instant.now();
        this.resolvedBy = userId;
    }
}
