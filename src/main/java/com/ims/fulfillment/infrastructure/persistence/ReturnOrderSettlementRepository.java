package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.ReturnOrderSettlement;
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

public interface ReturnOrderSettlementRepository extends JpaRepository<ReturnOrderSettlement, UUID> {

    List<ReturnOrderSettlement> findByReturnOrderIdOrderBySettledAtAsc(UUID returnOrderId);

    List<ReturnOrderSettlement> findByReturnOrderIdInOrderBySettledAtAsc(Collection<UUID> returnOrderIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ReturnOrderSettlement s where s.id = :id")
    Optional<ReturnOrderSettlement> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from ReturnOrderSettlement s, ReturnOrder ro
            where s.returnOrderId = ro.id
              and ro.customerId = :customerId
              and ro.status <> 'CANCELLED'
              and upper(s.currency) = upper(:currency)
              and s.settlementType = 'STORE_CREDIT'
              and s.voided = false
              and s.remainingCreditAmount > 0
            order by s.settledAt asc, s.id asc
            """)
    List<ReturnOrderSettlement> findAvailableStoreCreditsForCustomerForUpdate(
            @Param("customerId") UUID customerId,
            @Param("currency") String currency
    );

    @Query("""
            select s from ReturnOrderSettlement s, ReturnOrder ro
            where s.returnOrderId = ro.id
              and ro.customerId = :customerId
              and ro.status <> 'CANCELLED'
              and s.settlementType = 'STORE_CREDIT'
              and s.voided = false
              and s.remainingCreditAmount > 0
            order by s.settledAt asc, s.id asc
            """)
    List<ReturnOrderSettlement> findAvailableStoreCreditsForCustomer(@Param("customerId") UUID customerId);

    @Query("""
            select s from ReturnOrderSettlement s, ReturnOrder ro
            where s.returnOrderId = ro.id
              and ro.status <> 'CANCELLED'
              and s.settlementType = 'STORE_CREDIT'
              and s.voided = false
              and s.remainingCreditAmount > 0
            order by s.settledAt asc, s.id asc
            """)
    List<ReturnOrderSettlement> findAllAvailableStoreCredits();

    /** How settlements changed the credit of each return. Store credit counts only as far as it has been used. */
    @Query("""
            select new com.ims.shared.AmountById(s.returnOrderId, sum(case s.settlementType
                when 'CUSTOMER_PAYMENT' then s.amount
                when 'STORE_CREDIT' then coalesce(s.remainingCreditAmount, 0) - s.amount
                else -s.amount end))
            from ReturnOrderSettlement s where s.voided = false group by s.returnOrderId
            """)
    List<AmountById> sumCreditChangeByReturn();

    @Query("""
            select s from ReturnOrderSettlement s, ReturnOrder ro
            where s.returnOrderId = ro.id
              and ro.salesOrderId = :salesOrderId
              and ro.status <> 'CANCELLED'
              and s.voided = false
            """)
    List<ReturnOrderSettlement> findActiveByLinkedSalesOrderId(@Param("salesOrderId") UUID salesOrderId);
}
