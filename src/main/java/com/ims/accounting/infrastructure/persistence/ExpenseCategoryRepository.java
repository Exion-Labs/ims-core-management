package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.ExpenseCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ExpenseCategoryRepository extends JpaRepository<ExpenseCategory, UUID> {

    List<ExpenseCategory> findAllByOrderByNameAsc();

    boolean existsByNameIgnoreCaseAndIdNot(String name, UUID id);
}
