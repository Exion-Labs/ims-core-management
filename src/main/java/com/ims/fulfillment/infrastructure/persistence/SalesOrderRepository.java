package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.SalesOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SalesOrderRepository extends JpaRepository<SalesOrder, UUID>, JpaSpecificationExecutor<SalesOrder> {

    List<SalesOrder> findByCustomerIdAndStatusInAndPaymentStatusNot(
            UUID customerId, Collection<String> statuses, String paymentStatus);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select so from SalesOrder so where so.id = :id")
    Optional<SalesOrder> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select so from SalesOrder so where so.id in :ids order by so.id asc")
    List<SalesOrder> findAllByIdInForUpdate(@Param("ids") Collection<UUID> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select so from SalesOrder so
            where so.customerId = :customerId
              and upper(so.currency) = upper(:currency)
              and so.status <> 'CANCELLED'
              and so.paymentStatus <> 'PAID'
            order by coalesce(so.dueDate, so.orderDate) asc, so.createdAt asc
            """)
    List<SalesOrder> findOpenByCustomerIdForUpdate(
            @Param("customerId") UUID customerId,
            @Param("currency") String currency
    );

    @Query("""
            select so from SalesOrder so
            where so.customerId = :customerId
              and upper(so.currency) = upper(:currency)
              and so.status <> 'CANCELLED'
              and so.paymentStatus <> 'PAID'
            order by coalesce(so.dueDate, so.orderDate) asc, so.createdAt asc
            """)
    List<SalesOrder> findOpenByCustomerId(
            @Param("customerId") UUID customerId,
            @Param("currency") String currency
    );

    List<SalesOrder> findByCustomerIdAndStatusNot(UUID customerId, String status);

    List<SalesOrder> findByStatusNot(String status);

    List<SalesOrder> findByStatusNotAndPaymentStatusNot(String status, String paymentStatus);
}
