package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.domain.model.MoneyAccount;
import com.ims.accounting.domain.model.MoneyAccountDefault;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountDefaultRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountRepository;
import com.ims.accounting.spi.MoneyAccountPort;
import com.ims.common.audit.AccountingAuditEntry;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditEntityType;
import com.ims.common.audit.AuditRecorder;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

@Service
public class MoneyAccountService implements MoneyAccountPort {

    private static final Set<String> PAYMENT_METHODS = Set.of("CASH", "CARD", "BANK_TRANSFER", "CHECK", "OTHER");

    public record MoneyAccountView(UUID id, String name, MoneyAccount.Kind kind, boolean active, BigDecimal balance, UUID ledgerAccountId) {}

    /** @param usualFor the payment methods that select this account first */
    public record PaymentAccountView(UUID id, String name, MoneyAccount.Kind kind, List<String> usualFor) {}

    /** @param booksStarted once true, every payment that moves money must name an account */
    public record PaymentAccountsView(boolean booksStarted, List<PaymentAccountView> accounts) {}

    public record CreateMoneyAccountCommand(
            @NotBlank(message = "name is required") @Size(max = 150) String name,
            @NotNull(message = "kind is required") MoneyAccount.Kind kind
    ) {}

    public record UpdateMoneyAccountCommand(@NotBlank(message = "name is required") @Size(max = 150) String name, boolean active) {}

    private final AccountingSettingsRepository settingsRepository;
    private final MoneyAccountRepository moneyAccountRepository;
    private final MoneyAccountDefaultRepository defaultRepository;
    private final LedgerAccountRepository accountRepository;
    private final JournalLineRepository lineRepository;
    private final LedgerAccountCreator accountCreator;
    private final AuditRecorder auditRecorder;

    public MoneyAccountService(AccountingSettingsRepository settingsRepository, MoneyAccountRepository moneyAccountRepository,
                               MoneyAccountDefaultRepository defaultRepository, LedgerAccountRepository accountRepository,
                               JournalLineRepository lineRepository, LedgerAccountCreator accountCreator, AuditRecorder auditRecorder) {
        this.settingsRepository = settingsRepository;
        this.moneyAccountRepository = moneyAccountRepository;
        this.defaultRepository = defaultRepository;
        this.accountRepository = accountRepository;
        this.lineRepository = lineRepository;
        this.accountCreator = accountCreator;
        this.auditRecorder = auditRecorder;
    }

    @Transactional(readOnly = true)
    public List<MoneyAccountView> list() {
        return sorted().map(this::toView).toList();
    }

    /** The accounts a payment form can offer, without balances. */
    @Transactional(readOnly = true)
    public PaymentAccountsView listForPayments() {
        List<MoneyAccountDefault> defaults = defaultRepository.findAll();
        boolean started = settingsRepository.findAll().stream().anyMatch(AccountingSettings::isStarted);
        return new PaymentAccountsView(started, sorted().filter(MoneyAccount::isActive).map(a -> new PaymentAccountView(a.getId(), a.getName(), a.getKind(),
                defaults.stream().filter(d -> d.getMoneyAccountId().equals(a.getId()))
                        .map(MoneyAccountDefault::getPaymentMethod).sorted().toList())).toList());
    }

    @Transactional
    public MoneyAccountView create(CreateMoneyAccountCommand cmd) {
        if (cmd.kind() == MoneyAccount.Kind.CLEARING) {
            throw new ValidationException("The account for checks not yet cleared already exists");
        }
        String name = cmd.name().trim();
        requireUnusedName(name, null);
        MoneyAccount account = moneyAccountRepository.saveAndFlush(new MoneyAccount(name, cmd.kind(),
                accountCreator.create(name, LedgerAccountCreator.Range.MONEY).getId()));
        audit(account, AuditAction.CREATE);
        return toView(account);
    }

    @Transactional
    public MoneyAccountView update(UUID id, UpdateMoneyAccountCommand cmd) {
        // Holds back postings, so the balance checked here cannot change before the account is switched off.
        settingsRepository.findForUpdate();
        MoneyAccount account = moneyAccountRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Cash or bank account not found"));
        String name = cmd.name().trim();
        requireUnusedName(name, id);
        if (account.isActive() && !cmd.active()) {
            if (account.getKind() == MoneyAccount.Kind.CLEARING) {
                throw new BusinessRuleException("The account for checks not yet cleared cannot be switched off");
            }
            if (lineRepository.balance(account.getLedgerAccountId()).signum() != 0) {
                throw new BusinessRuleException("Move the remaining balance to another account before switching this account off");
            }
            defaultRepository.deleteAll(defaultRepository.findAll().stream().filter(d -> d.getMoneyAccountId().equals(id)).toList());
        }
        account.update(name, cmd.active());
        accountRepository.findById(account.getLedgerAccountId()).orElseThrow().rename(name);
        moneyAccountRepository.saveAndFlush(account);
        audit(account, AuditAction.EDIT);
        return toView(account);
    }

    /** @param accountsByMethod the usual account for each payment method; methods left out have none */
    @Transactional
    public PaymentAccountsView setUsualAccounts(Map<String, UUID> accountsByMethod) {
        accountsByMethod.forEach((method, accountId) -> {
            if (!PAYMENT_METHODS.contains(method)) {
                throw new ValidationException("Unknown payment method: " + method);
            }
            requireActive(accountId);
        });
        defaultRepository.deleteAllInBatch(defaultRepository.findAll());
        defaultRepository.saveAllAndFlush(accountsByMethod.entrySet().stream()
                .map(e -> new MoneyAccountDefault(e.getKey(), e.getValue())).toList());
        auditRecorder.record(AccountingAuditEntry.action(AuditAction.EDIT, AuditEntityType.ACCOUNTING_SETTING, null,
                "Usual accounts", null, Map.copyOf(accountsByMethod)));
        return listForPayments();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void check(UUID moneyAccountId, boolean movesMoney) {
        if (moneyAccountId == null) {
            if (movesMoney && settingsRepository.findForPosting().filter(AccountingSettings::isStarted).isPresent()) {
                throw new ValidationException("moneyAccountId is required: select the cash or bank account");
            }
            return;
        }
        if (!movesMoney) {
            throw new ValidationException("moneyAccountId does not apply when credit or an advance is used");
        }
        requireActive(moneyAccountId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void checkVoid(UUID originalAccountId, UUID returnedThrough, boolean movedMoney) {
        if (returnedThrough != null) {
            check(returnedThrough, movedMoney);
        } else if (originalAccountId != null && moneyAccountRepository.findById(originalAccountId)
                .filter(a -> a.getKind() == MoneyAccount.Kind.CLEARING).isPresent()) {
            throw new ValidationException("moneyAccountId is required: select the bank if the check had cleared, "
                    + "or the account for checks not yet cleared if it had not");
        }
    }

    MoneyAccount requireActive(UUID id) {
        return moneyAccountRepository.findById(id).filter(MoneyAccount::isActive)
                .orElseThrow(() -> new ValidationException("The selected cash or bank account does not exist or is not active"));
    }

    private void requireUnusedName(String name, UUID ownId) {
        if (moneyAccountRepository.findAll().stream().anyMatch(a -> a.getName().equalsIgnoreCase(name) && !a.getId().equals(ownId))) {
            throw new ConflictException("An account with this name already exists");
        }
    }

    private Stream<MoneyAccount> sorted() {
        return moneyAccountRepository.findAll().stream()
                .sorted(Comparator.comparing(MoneyAccount::getKind).thenComparing(MoneyAccount::getName));
    }

    private MoneyAccountView toView(MoneyAccount a) {
        return new MoneyAccountView(a.getId(), a.getName(), a.getKind(), a.isActive(),
                lineRepository.balance(a.getLedgerAccountId()), a.getLedgerAccountId());
    }

    private void audit(MoneyAccount account, AuditAction action) {
        auditRecorder.record(AccountingAuditEntry.action(action, AuditEntityType.MONEY_ACCOUNT, account.getId(), account.getName(), null,
                Map.of("kind", account.getKind().name(), "active", account.isActive())));
    }
}
