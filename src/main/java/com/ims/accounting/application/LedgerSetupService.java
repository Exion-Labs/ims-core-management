package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.domain.model.LedgerAccount;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class LedgerSetupService {

    private final AccountingSettingsRepository settingsRepository;
    private final LedgerAccountRepository accountRepository;

    public LedgerSetupService(AccountingSettingsRepository settingsRepository, LedgerAccountRepository accountRepository) {
        this.settingsRepository = settingsRepository;
        this.accountRepository = accountRepository;
    }

    /** Creates the settings and the system accounts that do not exist yet. It does not start the books. */
    @Transactional
    public void prepare() {
        if (settingsRepository.count() == 0) {
            settingsRepository.save(new AccountingSettings());
        }
        Set<AccountRole> existing = accountRepository.findByRoleIsNotNull().stream()
                .map(LedgerAccount::getRole).collect(Collectors.toSet());
        accountRepository.saveAll(Arrays.stream(AccountRole.values())
                .filter(role -> !existing.contains(role)).map(LedgerAccount::new).toList());
    }
}
