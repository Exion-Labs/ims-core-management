package com.ims.purchasing.infrastructure.persistence;

import com.ims.purchasing.domain.model.PurchaseReturnOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PurchaseReturnOrderRepository extends JpaRepository<PurchaseReturnOrder, UUID>, JpaSpecificationExecutor<PurchaseReturnOrder> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from PurchaseReturnOrder r where r.id = :id")
    Optional<PurchaseReturnOrder> findByIdForUpdate(@Param("id") UUID id);

    List<PurchaseReturnOrder> findByStatusNot(String status);
}
