package com.ims.stock.infrastructure.persistence;

import com.ims.stock.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface StockItemTrackingRepository extends JpaRepository<StockItemTracking, UUID> {

    List<StockItemTracking> findByStockItemIdOrderByCreatedAtDesc(UUID stockItemId);

    Page<StockItemTracking> findByStockItemIdOrderByCreatedAtDesc(UUID stockItemId, Pageable pageable);

    Page<StockItemTracking> findByPartIdOrderByCreatedAtDesc(UUID partId, Pageable pageable);

    @Query("""
            select t from StockItemTracking t
            where t.createdAt >= :from and t.createdAt < :before and (:partId is null or t.partId = :partId)
            """)
    Page<StockItemTracking> findMovements(@Param("from") Instant from, @Param("before") Instant before, @Param("partId") UUID partId, Pageable pageable);

    List<StockItemTracking> findTop50ByPartIdOrderByCreatedAtDesc(UUID partId);
}
