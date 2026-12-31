package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.Expense;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExpenseRepository extends JpaRepository<Expense, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Expense e where e.id = :id")
    Optional<Expense> findForUpdate(@Param("id") UUID id);

    @Query("""
            select e from Expense e
            where e.expenseDate between :from and :to
              and (:categoryId is null or e.categoryId = :categoryId)
              and (:unpaidOnly = false or (e.paidOn is null and e.voided = false))
            """)
    Page<Expense> search(@Param("from") LocalDate from, @Param("to") LocalDate to, @Param("categoryId") UUID categoryId,
                         @Param("unpaidOnly") boolean unpaidOnly, Pageable pageable);

    @Query("select e from Expense e where e.paidOn is null and e.voided = false order by e.expenseDate, e.id")
    List<Expense> findUnpaid();

    @Query("select coalesce(sum(e.amount), 0) from Expense e where e.paidOn is null and e.voided = false")
    BigDecimal sumUnpaid();
}
