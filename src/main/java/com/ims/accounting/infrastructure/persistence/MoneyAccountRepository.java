package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.MoneyAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface MoneyAccountRepository extends JpaRepository<MoneyAccount, UUID> {
}
