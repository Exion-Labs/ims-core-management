package com.ims.catalog.infrastructure.persistence;

import com.ims.catalog.domain.model.*;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BomItemRepository extends JpaRepository<BomItem, UUID> {

    List<BomItem> findByPartIdOrderByCreatedAtAsc(UUID partId);

    Page<BomItem> findByPartIdOrderByCreatedAtAsc(UUID partId, Pageable pageable);

    List<BomItem> findBySubPartIdOrderByCreatedAtAsc(UUID subPartId);

    Page<BomItem> findBySubPartIdOrderByCreatedAtAsc(UUID subPartId, Pageable pageable);

    Optional<BomItem> findByPartIdAndSubPartId(UUID partId, UUID subPartId);

    boolean existsByPartIdAndSubPartId(UUID partId, UUID subPartId);
}
