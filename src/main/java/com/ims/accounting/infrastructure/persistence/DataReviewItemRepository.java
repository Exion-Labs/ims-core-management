package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.DataReviewItem;
import com.ims.accounting.spi.DataReviewType;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DataReviewItemRepository extends JpaRepository<DataReviewItem, UUID> {

    List<DataReviewItem> findByResolutionIsNullOrderByEntityIdAsc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from DataReviewItem i where i.reviewType = :type and i.entityId = :entityId")
    Optional<DataReviewItem> findForUpdate(@Param("type") DataReviewType type, @Param("entityId") UUID entityId);
}
