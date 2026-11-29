package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.ReturnOrderSettlement;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ReturnOrderSettlementRepository extends JpaRepository<ReturnOrderSettlement, UUID> {
    List<ReturnOrderSettlement> findByReturnOrderIdOrderBySettledAtAsc(UUID returnOrderId);
    List<ReturnOrderSettlement> findByReturnOrderIdInOrderBySettledAtAsc(Collection<UUID> returnOrderIds);
}
