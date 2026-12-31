package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.domain.model.LedgerAccount;
import com.ims.accounting.domain.model.MoneyAccount;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class LedgerSetupService {

    private final AccountingSettingsRepository settingsRepository;
    private final LedgerAccountRepository accountRepository;
    private final MoneyAccountRepository moneyAccountRepository;

    public LedgerSetupService(AccountingSettingsRepository settingsRepository, LedgerAccountRepository accountRepository,
                              MoneyAccountRepository moneyAccountRepository) {
        this.settingsRepository = settingsRepository;
        this.accountRepository = accountRepository;
        this.moneyAccountRepository = moneyAccountRepository;
    }

    /** Creates the settings and the system accounts that do not exist yet, with the account for uncleared checks. It does not start the books. */
    @Transactional
    public void prepare() {
        if (settingsRepository.count() == 0) {
            settingsRepository.save(new AccountingSettings());
        }
        Set<AccountRole> existing = accountRepository.findByRoleIsNotNull().stream()
                .map(LedgerAccount::getRole).collect(Collectors.toSet());
        accountRepository.saveAllAndFlush(Arrays.stream(AccountRole.values())
                .filter(role -> !existing.contains(role)).map(LedgerAccount::new).toList()).stream()
                .filter(account -> account.getRole() == AccountRole.CHECKS_NOT_CLEARED)
                .forEach(account -> moneyAccountRepository.save(
                        new MoneyAccount(account.getName(), MoneyAccount.Kind.CLEARING, account.getId())));
    }
}
