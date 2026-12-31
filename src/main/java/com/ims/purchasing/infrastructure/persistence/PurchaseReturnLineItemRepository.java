package com.ims.purchasing.infrastructure.persistence;

import com.ims.purchasing.domain.model.PurchaseReturnLineItem;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PurchaseReturnLineItemRepository extends JpaRepository<PurchaseReturnLineItem, UUID> {

    List<PurchaseReturnLineItem> findByPurchaseReturnOrderIdOrderByCreatedAtAsc(UUID purchaseReturnOrderId);

    List<PurchaseReturnLineItem> findByPurchaseReturnOrderIdInOrderByCreatedAtAsc(Collection<UUID> purchaseReturnOrderIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from PurchaseReturnLineItem l where l.id = :id and l.purchaseReturnOrderId = :rtvId")
    Optional<PurchaseReturnLineItem> findByIdAndPurchaseReturnOrderIdForUpdate(
            @Param("id") UUID id,
            @Param("rtvId") UUID rtvId
    );

    @Query("select l from PurchaseReturnLineItem l, PurchaseReturnOrder r " +
            "where r.id = l.purchaseReturnOrderId and r.status not in ('PENDING', 'CANCELLED')")
    List<PurchaseReturnLineItem> findSent();

    List<PurchaseReturnLineItem> findBySourceReturnOrderLineIdIn(Collection<UUID> sourceReturnOrderLineIds);

    @Query("select coalesce(sum(l.quantity), 0) from PurchaseReturnLineItem l, PurchaseReturnOrder r " +
            "where l.purchaseReturnOrderId = r.id and l.stockItemId = :stockItemId and r.status = 'PENDING'")
    BigDecimal sumPendingQuantityByStockItemId(@Param("stockItemId") UUID stockItemId);

    @Query("select count(l) from PurchaseReturnLineItem l, PurchaseReturnOrder r " +
            "where l.purchaseReturnOrderId = r.id and l.stockItemId in :stockItemIds and r.status = 'PENDING'")
    long countPendingByStockItemIds(@Param("stockItemIds") Collection<UUID> stockItemIds);
}
