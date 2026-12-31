package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.LedgerAccount;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LedgerAccountRepository extends JpaRepository<LedgerAccount, UUID> {

    List<LedgerAccount> findByRoleIsNotNull();

    Optional<LedgerAccount> findByRole(AccountRole role);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from LedgerAccount a where a.role = :role")
    Optional<LedgerAccount> findForUpdate(@Param("role") AccountRole role);

    List<LedgerAccount> findAllByOrderByCodeAsc();
}
