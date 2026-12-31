package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.CustomerReceiptRefund;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface CustomerReceiptRefundRepository extends JpaRepository<CustomerReceiptRefund, UUID> {

    List<CustomerReceiptRefund> findByReceiptIdInOrderByRefundedAtAsc(Collection<UUID> receiptIds);

    boolean existsByReceiptIdAndVoidedFalse(UUID receiptId);
}
