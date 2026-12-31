package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountType;
import com.ims.accounting.domain.model.LedgerAccount;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import com.ims.shared.exception.BusinessRuleException;
import org.springframework.stereotype.Component;

/** Creates the ledger account behind a cash or bank account or an expense category. */
@Component
class LedgerAccountCreator {

    /** Ranges of account codes that do not overlap with the system accounts. */
    enum Range {
        MONEY(AccountType.ASSET, 1010, 1099),
        EXPENSE(AccountType.EXPENSE, 6100, 6899);

        private final AccountType type;
        private final int first;
        private final int last;

        Range(AccountType type, int first, int last) {
            this.type = type;
            this.first = first;
            this.last = last;
        }
    }

    private final AccountingSettingsRepository settingsRepository;
    private final LedgerAccountRepository accountRepository;

    LedgerAccountCreator(AccountingSettingsRepository settingsRepository, LedgerAccountRepository accountRepository) {
        this.settingsRepository = settingsRepository;
        this.accountRepository = accountRepository;
    }

    LedgerAccount create(String name, Range range) {
        // The lock gives two accounts created at the same time different codes.
        settingsRepository.findForUpdate()
                .orElseThrow(() -> new BusinessRuleException("Begin the finance setup before adding accounts"));
        int code = accountRepository.findAll().stream().map(LedgerAccount::getCode).mapToInt(Integer::parseInt)
                .filter(c -> c >= range.first && c <= range.last).max().orElse(range.first - 1) + 1;
        if (code > range.last) {
            throw new BusinessRuleException("No more accounts of this kind can be added");
        }
        return accountRepository.saveAndFlush(new LedgerAccount(String.valueOf(code), name, range.type));
    }
}
