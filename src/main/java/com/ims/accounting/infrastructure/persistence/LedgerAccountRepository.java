package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.LedgerAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface LedgerAccountRepository extends JpaRepository<LedgerAccount, UUID> {

    List<LedgerAccount> findByRoleIsNotNull();
}
