package com.ims.purchasing.infrastructure.persistence;

import com.ims.purchasing.domain.model.PurchaseReturnSettlement;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface PurchaseReturnSettlementRepository extends JpaRepository<PurchaseReturnSettlement, UUID> {

    List<PurchaseReturnSettlement> findByPurchaseReturnOrderIdOrderBySettledAtAsc(UUID purchaseReturnOrderId);

    List<PurchaseReturnSettlement> findByPurchaseReturnOrderIdInOrderBySettledAtAsc(Collection<UUID> purchaseReturnOrderIds);
}
