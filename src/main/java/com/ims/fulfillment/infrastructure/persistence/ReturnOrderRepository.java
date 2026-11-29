package com.ims.fulfillment.infrastructure.persistence;

import com.ims.fulfillment.domain.model.*;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ReturnOrderRepository extends JpaRepository<ReturnOrder, UUID>, JpaSpecificationExecutor<ReturnOrder> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ReturnOrder r where r.id = :id")
    Optional<ReturnOrder> findByIdForUpdate(@Param("id") UUID id);
}
