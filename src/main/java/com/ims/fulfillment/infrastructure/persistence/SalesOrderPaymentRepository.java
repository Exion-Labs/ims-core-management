package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.SalesOrderPayment;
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

public interface SalesOrderPaymentRepository extends JpaRepository<SalesOrderPayment, UUID> {

    List<SalesOrderPayment> findBySalesOrderIdOrderByPaidAtAsc(UUID salesOrderId);

    List<SalesOrderPayment> findBySalesOrderIdInOrderByPaidAtAsc(Collection<UUID> salesOrderIds);

    List<SalesOrderPayment> findByCustomerReceiptIdOrderByPaidAtAsc(UUID customerReceiptId);

    List<SalesOrderPayment> findByCustomerReceiptIdInOrderByPaidAtAsc(Collection<UUID> customerReceiptIds);

    Optional<SalesOrderPayment> findBySourceRmaSettlementIdAndVoidedFalse(UUID sourceRmaSettlementId);

    @Query("""
            select p from SalesOrderPayment p, ReturnOrderSettlement s
            where s.id = p.sourceRmaSettlementId and p.salesOrderId = :salesOrderId and p.voided = false
              and s.settlementType = :settlementType
            order by p.paidAt asc, p.id asc
            """)
    List<SalesOrderPayment> findActiveBySettlementType(
            @Param("salesOrderId") UUID salesOrderId,
            @Param("settlementType") String settlementType
    );

    @Query("select new com.ims.shared.AmountById(p.salesOrderId, sum(p.amount)) from SalesOrderPayment p where p.voided = false group by p.salesOrderId")
    List<AmountById> sumByOrder();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from SalesOrderPayment p where p.id = :id and p.salesOrderId = :salesOrderId")
    Optional<SalesOrderPayment> findByIdAndSalesOrderIdForUpdate(
            @Param("id") UUID id,
            @Param("salesOrderId") UUID salesOrderId
    );
}

