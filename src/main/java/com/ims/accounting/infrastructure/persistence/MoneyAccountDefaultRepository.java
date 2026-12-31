package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.MoneyAccountDefault;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface MoneyAccountDefaultRepository extends JpaRepository<MoneyAccountDefault, UUID> {
}
