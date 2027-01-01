package com.ims.stock.infrastructure.persistence;

import com.ims.stock.domain.model.*;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StockItemRepository extends JpaRepository<StockItem, UUID>, JpaSpecificationExecutor<StockItem> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from StockItem s where s.id = :id")
    Optional<StockItem> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from StockItem s where s.id in :ids order by s.id asc")
    List<StockItem> findAllByIdInForUpdateOrderByIdAsc(@Param("ids") Collection<UUID> ids);

    @Query("select s from StockItem s where s.purchasePrice is null and s.quantity > 0 order by s.createdAt asc, s.id asc")
    List<StockItem> findWithoutCost();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from StockItem s where s.partId = :partId and s.status in ('OK', 'ATTENTION') and s.building = false and s.customerId is null and s.installedInId is null and s.quantity > 0 order by s.createdAt asc, s.id asc")
    List<StockItem> findAvailableFifoByPartIdForUpdate(@Param("partId") UUID partId, Pageable pageable);

    @Query("select s.locationId, count(s) from StockItem s where s.locationId is not null group by s.locationId")
    List<Object[]> countItemsGroupedByLocation();

    boolean existsByPartIdAndCustomerIdIsNullAndQuantityGreaterThan(UUID partId, BigDecimal quantity);

    boolean existsByLocationId(UUID locationId);

    long countByLocationId(UUID locationId);

    boolean existsByPartIdAndSerialNumber(UUID partId, String serialNumber);

    boolean existsByPartIdAndSerialNumberIgnoreCase(UUID partId, String serialNumber);

    Optional<StockItem> findByPartIdAndSerialNumber(UUID partId, String serialNumber);

    Optional<StockItem> findByCustomBarcode(String customBarcode);

    List<StockItem> findTop2ByCustomBarcodeIgnoreCase(String customBarcode);

    List<StockItem> findByPartIdOrderByCreatedAtDesc(UUID partId);

    List<StockItem> findByParentItemIdOrderByCreatedAtAsc(UUID parentItemId);

    List<StockItem> findByInstalledInIdOrderByCreatedAtAsc(UUID installedInId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update StockItem s set s.locationId = :newLocationId where s.locationId = :oldLocationId")
    int reassignLocation(@Param("oldLocationId") UUID oldLocationId, @Param("newLocationId") UUID newLocationId);

    @Query("select coalesce(sum(s.quantity), 0) from StockItem s where s.partId = :partId and s.status in ('OK', 'ATTENTION') and s.building = false and s.customerId is null and s.installedInId is null")
    BigDecimal computeActualInStockForPart(@Param("partId") UUID partId);

    @Query("select coalesce(sum(s.quantity), 0) from StockItem s where s.partId = :partId and s.building = true")
    BigDecimal computeActualInProductionOutputsForPart(@Param("partId") UUID partId);

    @Query("""
            select s.locationId, coalesce(sum(s.quantity), 0), count(s)
            from StockItem s
            where s.partId = :partId
              and s.locationId is not null
              and s.status in ('OK', 'ATTENTION')
              and s.building = false
              and s.customerId is null
              and s.installedInId is null
              and s.quantity > 0
            group by s.locationId
            order by sum(s.quantity) desc
            """)
    List<Object[]> aggregateWarehouseLocationsByPartId(@Param("partId") UUID partId, Pageable pageable);

    interface OwnedStockTotals {
        BigDecimal getTotalValue();
        BigDecimal getTotalUnits();
        long getLotCount();
        long getValuedLotCount();
    }

    /**
     * Stock that the business owns, including quarantined and damaged lots. Components installed in an assembly and
     * unfinished build outputs are not separate stock.
     */
    @Query("""
            select sum(s.bookValue) as totalValue, sum(s.quantity) as totalUnits,
                   count(s) as lotCount, count(s.bookValue) as valuedLotCount
            from StockItem s
            where s.quantity > 0
              and s.customerId is null
              and s.installedInId is null
              and s.building = false
              and s.status not in ('RETURNED', 'LOST', 'DESTROYED')
            """)
    OwnedStockTotals sumOwnedStock();

    record PartStockValue(UUID partId, BigDecimal units, BigDecimal value, long lotCount, long valuedLotCount) {
    }

    /** The same stock as sumOwnedStock, for each item. */
    @Query("""
            select new com.ims.stock.infrastructure.persistence.StockItemRepository$PartStockValue(
                s.partId, sum(s.quantity), sum(s.bookValue), count(s), count(s.bookValue))
            from StockItem s
            where s.quantity > 0
              and s.customerId is null
              and s.installedInId is null
              and s.building = false
              and s.status not in ('RETURNED', 'LOST', 'DESTROYED')
            group by s.partId
            """)
    List<PartStockValue> sumOwnedStockByPart();

    interface PartCostTotals {
        BigDecimal getValue();
        BigDecimal getUnitsWithCost();
        BigDecimal getUnitsWithoutCost();
    }

    /** The same stock as sumOwnedStock, for one item. Units without a cost are separate, because they would lower the average. */
    @Query("""
            select sum(s.bookValue) as value,
                   sum(case when s.bookValue is not null then s.quantity end) as unitsWithCost,
                   sum(case when s.bookValue is null then s.quantity end) as unitsWithoutCost
            from StockItem s
            where s.partId = :partId
              and s.quantity > 0
              and s.customerId is null
              and s.installedInId is null
              and s.building = false
              and s.status not in ('RETURNED', 'LOST', 'DESTROYED')
            """)
    PartCostTotals sumOwnedCostOfPart(@Param("partId") UUID partId);

    @Query("""
            select s from StockItem s
            where s.id in :ids
              and s.quantity > 0
              and s.customerId is null
              and s.installedInId is null
              and s.building = false
              and s.status not in ('RETURNED', 'LOST', 'DESTROYED')
            order by s.partId, s.createdAt
            """)
    List<StockItem> findOwnedByIdIn(@Param("ids") Collection<UUID> ids);
}
