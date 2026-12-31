package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.MoneyMovement;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

public interface MoneyMovementRepository extends JpaRepository<MoneyMovement, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from MoneyMovement m where m.id = :id")
    Optional<MoneyMovement> findForUpdate(@Param("id") UUID id);

    Page<MoneyMovement> findByDateBetween(LocalDate from, LocalDate to, Pageable pageable);
}
