package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.*;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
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

    record ShippedLot(UUID stockItemId, String orderReference) {
    }

    @Query("""
            select new com.ims.fulfillment.infrastructure.persistence.SalesOrderAllocationRepository$ShippedLot(a.stockItemId, so.reference)
            from SalesOrderAllocation a, SalesOrderShipment s, SalesOrder so
            where s.id = a.shipmentId and so.id = s.salesOrderId and a.shipped = true and a.costAmount is null
              and s.shipmentDate between :from and :to
            """)
    List<ShippedLot> findShippedWithoutCost(@Param("from") LocalDate from, @Param("to") LocalDate to);
}
