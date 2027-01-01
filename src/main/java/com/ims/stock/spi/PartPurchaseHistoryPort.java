package com.ims.stock.spi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Outbound read port from stock to purchasing for recent non-cancelled PO lines of a part.
 * Implemented by com.ims.purchasing.infrastructure.adapter.PurchasingPartHistoryAdapter
 * so the module dependency stays acyclic (purchasing -> stock.spi).
 */
public interface PartPurchaseHistoryPort {

    record RecentPurchaseRecord(
            UUID purchaseOrderId,
            String poReference,
            String poStatus,
            LocalDate orderDate,
            UUID supplierId,
            String supplierName,
            String supplierSku,
            BigDecimal orderedPacks,
            BigDecimal packQuantity,
            BigDecimal unitPrice,
            BigDecimal discountPercent,
            BigDecimal netPackPrice,
            BigDecimal internalUnitCost,
            String currency
    ) {}

    List<RecentPurchaseRecord> findRecentPurchasesForPart(UUID partId, int limit);

    /** @param unitCost cost of one stock unit after line and order discounts, as recorded on the received lot */
    record ReceivedPurchase(UUID purchaseOrderId, String poReference, LocalDate receivedOn, BigDecimal unitCost) {}

    /** The latest purchase of which at least a part was received. */
    Optional<ReceivedPurchase> findLastReceivedPurchase(UUID partId);
}
