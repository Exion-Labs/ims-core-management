package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.*;

import com.ims.shared.AmountById;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SalesOrderLineItemRepository extends JpaRepository<SalesOrderLineItem, UUID> {
    List<SalesOrderLineItem> findBySalesOrderIdOrderByCreatedAtAsc(UUID salesOrderId);
    List<SalesOrderLineItem> findBySalesOrderIdInOrderByCreatedAtAsc(Collection<UUID> salesOrderIds);

    @Query("select new com.ims.shared.AmountById(l.salesOrderId, sum(l.deliveredRevenue)) from SalesOrderLineItem l "
            + "where l.deliveredRevenue is not null group by l.salesOrderId")
    List<AmountById> sumDeliveredByOrder();

    /** Lines shipped by an earlier version, which did not record the revenue. */
    @Query("select distinct l.salesOrderId from SalesOrderLineItem l where l.shipped > 0 and l.deliveredRevenue is null")
    List<UUID> findOrdersWithoutDeliveredRevenue();
}
