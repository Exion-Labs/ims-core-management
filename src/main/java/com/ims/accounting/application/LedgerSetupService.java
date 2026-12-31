package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.domain.model.ExpenseCategory;
import com.ims.accounting.domain.model.LedgerAccount;
import com.ims.accounting.domain.model.MoneyAccount;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.ExpenseCategoryRepository;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class LedgerSetupService {

    /** A starting list of names. The user can rename, add, and switch off categories. */
    private static final List<String> EXPENSE_CATEGORIES = List.of(
            "Rent", "Salaries and wages", "Electricity and water", "Telephone and internet", "Transport and delivery",
            "Repairs and maintenance", "Bank charges", "Other expenses");

    private final AccountingSettingsRepository settingsRepository;
    private final LedgerAccountRepository accountRepository;
    private final MoneyAccountRepository moneyAccountRepository;
    private final ExpenseCategoryRepository categoryRepository;
    private final LedgerAccountCreator accountCreator;

    public LedgerSetupService(AccountingSettingsRepository settingsRepository, LedgerAccountRepository accountRepository,
                              MoneyAccountRepository moneyAccountRepository, ExpenseCategoryRepository categoryRepository,
                              LedgerAccountCreator accountCreator) {
        this.settingsRepository = settingsRepository;
        this.accountRepository = accountRepository;
        this.moneyAccountRepository = moneyAccountRepository;
        this.categoryRepository = categoryRepository;
        this.accountCreator = accountCreator;
    }

    /** Creates the settings, the system accounts, and the first expense categories that do not exist yet. It does not start the books. */
    @Transactional
    public void prepare() {
        if (settingsRepository.count() == 0) {
            settingsRepository.saveAndFlush(new AccountingSettings());
        }
        Set<AccountRole> existing = accountRepository.findByRoleIsNotNull().stream()
                .map(LedgerAccount::getRole).collect(Collectors.toSet());
        for (LedgerAccount account : accountRepository.saveAllAndFlush(Arrays.stream(AccountRole.values())
                .filter(role -> !existing.contains(role)).map(LedgerAccount::new).toList())) {
            if (account.getRole() == AccountRole.CHECKS_NOT_CLEARED) {
                moneyAccountRepository.save(new MoneyAccount(account.getName(), MoneyAccount.Kind.CLEARING, account.getId()));
            } else if (account.getRole() == AccountRole.EQUIPMENT) {
                categoryRepository.save(new ExpenseCategory(account.getName(), account.getId()));
                EXPENSE_CATEGORIES.forEach(name -> categoryRepository.save(new ExpenseCategory(name,
                        accountCreator.create(name, LedgerAccountCreator.Range.EXPENSE).getId())));
            }
        }
    }
}
