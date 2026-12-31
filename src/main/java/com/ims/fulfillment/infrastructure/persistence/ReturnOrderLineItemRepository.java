package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.*;

import com.ims.shared.AmountById;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ReturnOrderLineItemRepository extends JpaRepository<ReturnOrderLineItem, UUID> {
    List<ReturnOrderLineItem> findByReturnOrderIdOrderByCreatedAtAsc(UUID returnOrderId);
    List<ReturnOrderLineItem> findByReturnOrderIdInOrderByCreatedAtAsc(Collection<UUID> returnOrderIds);

    /** Lines received back from the order, whether the return or only the line names the order. */
    @Query("""
            select l from ReturnOrderLineItem l, ReturnOrder r
            where r.id = l.returnOrderId and l.outcome not in ('PENDING', 'REJECTED')
              and (l.salesOrderLineItemId in (select s.id from SalesOrderLineItem s where s.salesOrderId = :salesOrderId)
                   or (l.salesOrderLineItemId is null and r.salesOrderId = :salesOrderId))
            """)
    List<ReturnOrderLineItem> findReceivedBySalesOrderId(@Param("salesOrderId") UUID salesOrderId);

    @Query("select new com.ims.shared.AmountById(l.returnOrderId, sum(l.creditAmount)) from ReturnOrderLineItem l "
            + "where l.creditAmount is not null group by l.returnOrderId")
    List<AmountById> sumCreditByReturn();

    @Query("select coalesce(sum(l.quantity), 0) from ReturnOrderLineItem l, ReturnOrder r " +
            "where l.returnOrderId = r.id and l.stockItemId = :stockItemId and l.outcome = 'PENDING' and r.status <> 'CANCELLED'")
    BigDecimal sumPendingQuantityByStockItemId(@Param("stockItemId") UUID stockItemId);
}
