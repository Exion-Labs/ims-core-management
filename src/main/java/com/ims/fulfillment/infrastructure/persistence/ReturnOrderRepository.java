package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.*;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReturnOrderRepository extends JpaRepository<ReturnOrder, UUID>, JpaSpecificationExecutor<ReturnOrder> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ReturnOrder r where r.id = :id")
    Optional<ReturnOrder> findByIdForUpdate(@Param("id") UUID id);

    List<ReturnOrder> findByReplacementSalesOrderIdOrderByCreatedAtAsc(UUID salesOrderId);

    List<ReturnOrder> findByStatusNot(String status);

    /** Returns received by an earlier version, which did not record the credit or the fee. */
    @Query("""
            select r.id from ReturnOrder r
            where r.status <> 'CANCELLED' and (r.recognizedFee is null or exists (
                select 1 from ReturnOrderLineItem l where l.returnOrderId = r.id and l.outcome <> 'PENDING' and l.creditAmount is null))
            order by r.id
            """)
    List<UUID> findWithMissingAmounts();

    @Query("""
            select distinct r.replacementSalesOrderId from ReturnOrder r
            where r.replacementSalesOrderId is not null and r.status <> 'CANCELLED' order by r.replacementSalesOrderId
            """)
    List<UUID> findReplacementOrderIds();
}
