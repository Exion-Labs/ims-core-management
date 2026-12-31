package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.*;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface TransferOrderLineItemRepository extends JpaRepository<TransferOrderLineItem, UUID> {
    List<TransferOrderLineItem> findByTransferOrderIdOrderByCreatedAtAsc(UUID transferOrderId);

    @Query("select count(l) from TransferOrderLineItem l, TransferOrder t " +
            "where l.transferOrderId = t.id and l.stockItemId in :stockItemIds and l.received = false " +
            "and t.status in ('PENDING', 'IN_TRANSIT')")
    long countOpenByStockItemIds(@Param("stockItemIds") Collection<UUID> stockItemIds);
}
