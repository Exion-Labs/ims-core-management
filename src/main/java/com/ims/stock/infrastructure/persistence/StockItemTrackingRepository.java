package com.ims.stock.infrastructure.persistence;

import com.ims.stock.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface StockItemTrackingRepository extends JpaRepository<StockItemTracking, UUID> {

    List<StockItemTracking> findByStockItemIdOrderByCreatedAtDesc(UUID stockItemId);

    Page<StockItemTracking> findByStockItemIdOrderByCreatedAtDesc(UUID stockItemId, Pageable pageable);

    Page<StockItemTracking> findByPartIdOrderByCreatedAtDesc(UUID partId, Pageable pageable);

    List<StockItemTracking> findTop50ByPartIdOrderByCreatedAtDesc(UUID partId);
}
