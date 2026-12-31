package com.ims.purchasing.infrastructure.persistence;

import com.ims.purchasing.domain.model.PurchaseOrderPayment;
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

public interface PurchaseOrderPaymentRepository extends JpaRepository<PurchaseOrderPayment, UUID> {

    List<PurchaseOrderPayment> findByPurchaseOrderIdOrderByPaidAtAsc(UUID purchaseOrderId);

    List<PurchaseOrderPayment> findByPurchaseOrderIdInOrderByPaidAtAsc(Collection<UUID> purchaseOrderIds);

    Optional<PurchaseOrderPayment> findBySourceRtvSettlementIdAndVoidedFalse(UUID sourceRtvSettlementId);

    @Query("select new com.ims.shared.AmountById(p.purchaseOrderId, sum(p.amount)) from PurchaseOrderPayment p where p.voided = false group by p.purchaseOrderId")
    List<AmountById> sumByOrder();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PurchaseOrderPayment p where p.id = :id and p.purchaseOrderId = :purchaseOrderId")
    Optional<PurchaseOrderPayment> findByIdAndPurchaseOrderIdForUpdate(
            @Param("id") UUID id,
            @Param("purchaseOrderId") UUID purchaseOrderId
    );
}

