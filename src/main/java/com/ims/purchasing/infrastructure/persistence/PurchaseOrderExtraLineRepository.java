package com.ims.purchasing.infrastructure.persistence;

import com.ims.purchasing.domain.model.*;

import com.ims.shared.AmountById;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface PurchaseOrderExtraLineRepository extends JpaRepository<PurchaseOrderExtraLine, UUID> {

    List<PurchaseOrderExtraLine> findByPurchaseOrderIdOrderByCreatedAtAsc(UUID purchaseOrderId);

    List<PurchaseOrderExtraLine> findByPurchaseOrderIdInOrderByCreatedAtAsc(Collection<UUID> purchaseOrderIds);

    @Query("select new com.ims.shared.AmountById(e.purchaseOrderId, sum(e.chargedAmount)) from PurchaseOrderExtraLine e "
            + "where e.chargedAmount is not null group by e.purchaseOrderId")
    List<AmountById> sumChargedByOrder();
}
