package com.ims.purchasing.infrastructure.persistence;

import com.ims.purchasing.domain.model.PurchaseReturnSettlement;
import com.ims.shared.AmountById;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PurchaseReturnSettlementRepository extends JpaRepository<PurchaseReturnSettlement, UUID> {

    List<PurchaseReturnSettlement> findByPurchaseReturnOrderIdOrderBySettledAtAsc(UUID purchaseReturnOrderId);

    List<PurchaseReturnSettlement> findByPurchaseReturnOrderIdInOrderBySettledAtAsc(Collection<UUID> purchaseReturnOrderIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from PurchaseReturnSettlement s where s.id = :id")
    Optional<PurchaseReturnSettlement> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from PurchaseReturnSettlement s, PurchaseReturnOrder rtv
            where s.purchaseReturnOrderId = rtv.id
              and rtv.supplierId = :supplierId
              and rtv.status <> 'CANCELLED'
              and upper(s.currency) = upper(:currency)
              and s.settlementType = 'SUPPLIER_CREDIT_NOTE'
              and s.voided = false
              and s.remainingCreditAmount > 0
            order by s.settledAt asc, s.id asc
            """)
    List<PurchaseReturnSettlement> findAvailableCreditNotesForSupplierForUpdate(
            @Param("supplierId") UUID supplierId,
            @Param("currency") String currency
    );

    @Query("""
            select s from PurchaseReturnSettlement s, PurchaseReturnOrder rtv
            where s.purchaseReturnOrderId = rtv.id
              and rtv.supplierId = :supplierId
              and rtv.status <> 'CANCELLED'
              and s.settlementType = 'SUPPLIER_CREDIT_NOTE'
              and s.voided = false
              and s.remainingCreditAmount > 0
            order by s.settledAt asc, s.id asc
            """)
    List<PurchaseReturnSettlement> findAvailableCreditNotesForSupplier(@Param("supplierId") UUID supplierId);

    @Query("""
            select s from PurchaseReturnSettlement s, PurchaseReturnOrder rtv
            where s.purchaseReturnOrderId = rtv.id
              and rtv.purchaseOrderId = :purchaseOrderId
              and rtv.status <> 'CANCELLED'
              and s.voided = false
            """)
    List<PurchaseReturnSettlement> findActiveByLinkedPurchaseOrderId(@Param("purchaseOrderId") UUID purchaseOrderId);

    /** How settlements changed the credit of each return. A credit note counts only as far as it has been used. */
    @Query("""
            select new com.ims.shared.AmountById(s.purchaseReturnOrderId, sum(case s.settlementType
                when 'SUPPLIER_CREDIT_NOTE' then coalesce(s.remainingCreditAmount, 0) - s.amount
                else -s.amount end))
            from PurchaseReturnSettlement s where s.voided = false group by s.purchaseReturnOrderId
            """)
    List<AmountById> sumCreditChangeByReturn();

    @Query("""
            select rtv.purchaseOrderId, s from PurchaseReturnSettlement s, PurchaseReturnOrder rtv
            where s.purchaseReturnOrderId = rtv.id
              and rtv.purchaseOrderId in :purchaseOrderIds
              and rtv.status <> 'CANCELLED'
              and s.voided = false
            """)
    List<Object[]> findActiveByLinkedPurchaseOrderIdIn(@Param("purchaseOrderIds") Collection<UUID> purchaseOrderIds);
}
