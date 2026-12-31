package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.*;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SalesOrderAllocationRepository extends JpaRepository<SalesOrderAllocation, UUID> {
    List<SalesOrderAllocation> findByLineItemIdOrderByCreatedAtAsc(UUID lineItemId);
    List<SalesOrderAllocation> findByLineItemIdIn(List<UUID> lineItemIds);
    List<SalesOrderAllocation> findByShipmentId(UUID shipmentId);
    List<SalesOrderAllocation> findByStockItemIdInAndShippedTrue(Collection<UUID> stockItemIds);
    List<SalesOrderAllocation> findByStockItemIdInAndShippedFalse(Collection<UUID> stockItemIds);
    boolean existsByStockItemIdInAndShippedFalse(Collection<UUID> stockItemIds);
}
