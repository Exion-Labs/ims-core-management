package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.CustomerPaymentReceipt;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomerPaymentReceiptRepository extends JpaRepository<CustomerPaymentReceipt, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CustomerPaymentReceipt r where r.id = :id")
    Optional<CustomerPaymentReceipt> findByIdForUpdate(@Param("id") UUID id);

    @Query("select coalesce(sum(r.amount), 0) from CustomerPaymentReceipt r where r.creditNoteOrderId = :salesOrderId and r.voided = false")
    BigDecimal sumCreditNotes(@Param("salesOrderId") UUID salesOrderId);

    List<CustomerPaymentReceipt> findByCustomerIdOrderByReceivedAtDesc(UUID customerId);

    Page<CustomerPaymentReceipt> findByCustomerId(UUID customerId, Pageable pageable);

    List<CustomerPaymentReceipt> findByVoidedFalseAndUnappliedAmountGreaterThanOrderByReceivedAtAsc(BigDecimal threshold);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select r from CustomerPaymentReceipt r
            where r.customerId = :customerId
              and upper(r.currency) = upper(:currency)
              and r.voided = false
              and r.unappliedAmount > 0
            order by r.receivedAt asc, r.id asc
            """)
    List<CustomerPaymentReceipt> findAvailableAdvancesForCustomerForUpdate(
            @Param("customerId") UUID customerId,
            @Param("currency") String currency
    );

    @Query("""
            select r from CustomerPaymentReceipt r
            where r.customerId = :customerId
              and r.voided = false
              and r.unappliedAmount > 0
            order by r.receivedAt asc, r.id asc
            """)
    List<CustomerPaymentReceipt> findAvailableAdvancesForCustomer(@Param("customerId") UUID customerId);
}

