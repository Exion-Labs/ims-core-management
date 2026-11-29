package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.*;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ReturnOrderLineItemRepository extends JpaRepository<ReturnOrderLineItem, UUID> {
    List<ReturnOrderLineItem> findByReturnOrderIdOrderByCreatedAtAsc(UUID returnOrderId);
    List<ReturnOrderLineItem> findByReturnOrderIdInOrderByCreatedAtAsc(Collection<UUID> returnOrderIds);

    @Query("select coalesce(sum(l.quantity), 0) from ReturnOrderLineItem l, ReturnOrder r " +
            "where l.returnOrderId = r.id and l.stockItemId = :stockItemId and l.outcome = 'PENDING' and r.status <> 'CANCELLED'")
    BigDecimal sumPendingQuantityByStockItemId(@Param("stockItemId") UUID stockItemId);
}
