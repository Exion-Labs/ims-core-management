package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.AccountingSettings;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.UUID;

public interface AccountingSettingsRepository extends JpaRepository<AccountingSettings, UUID> {

    /** Shared lock: postings run side by side, but the start date and closed date cannot change until they finish. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select s from AccountingSettings s")
    Optional<AccountingSettings> findForPosting();
}
