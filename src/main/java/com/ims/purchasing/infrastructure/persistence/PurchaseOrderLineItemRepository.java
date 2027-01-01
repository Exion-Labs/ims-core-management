package com.ims.purchasing.infrastructure.persistence;

import com.ims.purchasing.domain.model.*;

import com.ims.shared.AmountById;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PurchaseOrderLineItemRepository extends JpaRepository<PurchaseOrderLineItem, UUID> {

    List<PurchaseOrderLineItem> findByPurchaseOrderIdOrderByCreatedAtAsc(UUID purchaseOrderId);

    List<PurchaseOrderLineItem> findByPurchaseOrderIdInOrderByCreatedAtAsc(Collection<UUID> purchaseOrderIds);

    @Query("select new com.ims.shared.AmountById(l.purchaseOrderId, sum(l.receivedValue)) from PurchaseOrderLineItem l "
            + "where l.receivedValue is not null group by l.purchaseOrderId")
    List<AmountById> sumReceivedByOrder();

    /** Orders received by an earlier version, which did not record the value. */
    @Query("select distinct l.purchaseOrderId from PurchaseOrderLineItem l where l.received > 0 and l.receivedValue is null")
    List<UUID> findOrdersWithoutReceivedValue();

    boolean existsBySupplierPartId(UUID supplierPartId);

    @Query("""
            select count(l) > 0 from PurchaseOrderLineItem l
            join PurchaseOrder po on po.id = l.purchaseOrderId
            where l.partId = :partId
              and l.received < l.quantity
              and po.status not in ('COMPLETE', 'CANCELLED')
            """)
    boolean existsUnreceivedOnOpenOrderByPartId(@Param("partId") UUID partId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from PurchaseOrderLineItem l where l.id = :id and l.purchaseOrderId = :poId")
    Optional<PurchaseOrderLineItem> findByIdAndPurchaseOrderIdForUpdate(
            @Param("id") UUID id,
            @Param("poId") UUID poId
    );

    @Query("""
            select l from PurchaseOrderLineItem l
            join PurchaseOrder po on po.id = l.purchaseOrderId
            where l.partId = :partId
              and po.status <> 'CANCELLED'
            order by coalesce(po.issueDate, cast(po.createdAt as LocalDate)) desc, po.createdAt desc, l.createdAt desc
            """)
    List<PurchaseOrderLineItem> findRecentNonCancelledByPartId(@Param("partId") UUID partId, Pageable pageable);

    /** Orders received by an earlier version may have no delivery date. */
    @Query("""
            select l from PurchaseOrderLineItem l
            join PurchaseOrder po on po.id = l.purchaseOrderId
            where l.partId = :partId
              and l.received > 0
              and po.status <> 'CANCELLED'
            order by coalesce(po.lastDeliveryDate, po.issueDate, cast(po.createdAt as LocalDate)) desc, po.createdAt desc, l.createdAt desc
            """)
    List<PurchaseOrderLineItem> findLastReceivedByPartId(@Param("partId") UUID partId, Pageable pageable);
}
