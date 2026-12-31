package com.ims.accounting.spi;

import com.ims.common.audit.AuditCategory;
import com.ims.common.audit.AuditEntityType;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Implemented by each module that owns records listed for review. */
public interface DataReviewSource {

    /**
     * @param documentId   the order, return, or stock lot to open
     * @param description  the item, customer, or supplier
     * @param currentPrice null when no price or cost is saved
     * @param amount       the value of the goods that moved, or null
     */
    record Details(
            AuditCategory auditCategory,
            AuditEntityType documentType,
            UUID documentId,
            String reference,
            String description,
            BigDecimal quantity,
            BigDecimal currentPrice,
            BigDecimal amount,
            String currency
    ) {}

    Set<DataReviewType> types();

    /** The permission needed to decide, matching the screens that make the same changes. */
    String requiredPermission();

    /** Details of the entries that still need a decision. Entries that no longer apply are left out. */
    Map<UUID, Details> describe(DataReviewType type, Collection<UUID> entityIds);

    /** Entries of the RECALCULATE kind, found by comparing saved and calculated values. */
    default List<UUID> detect(DataReviewType type) {
        return List.of();
    }

    /** @param price the price or cost entered by the user; null unless the type needs one */
    void correct(DataReviewType type, UUID entityId, BigDecimal price, String reason);

    /** Called when the user confirms the entry as it is. */
    default void keep(DataReviewType type, UUID entityId, String reason) {
    }
}
