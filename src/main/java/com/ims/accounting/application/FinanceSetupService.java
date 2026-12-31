package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.accounting.domain.model.MoneyAccount;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountRepository;
import com.ims.accounting.spi.BalanceSource;
import com.ims.accounting.spi.BalanceSource.Blocker;
import com.ims.common.audit.AccountingAuditEntry;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditContext;
import com.ims.common.audit.AuditEntityType;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.time.BusinessDateService;
import com.ims.shared.Money;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ValidationException;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Opening balances, the start of the books, and the date through which the books are closed. */
@Service
public class FinanceSetupService {

    /** @param openingBalance null when the user has not entered it */
    public record MoneyAccountOpening(UUID id, String name, MoneyAccount.Kind kind, BigDecimal openingBalance) {}

    public record SetupView(
            boolean begun, boolean started, LocalDate booksStartDate, LocalDate closedThroughDate, int financialYearStartMonth,
            Boolean vatRegistered, BigDecimal openingLoans, BigDecimal openingEquipment, List<MoneyAccountOpening> moneyAccounts
    ) {}

    /** Replaces all answers. A value left out means that the user has not answered yet. */
    public record UpdateSetupCommand(
            Boolean vatRegistered,
            @PositiveOrZero(message = "openingLoans must be >= 0") @Digits(integer = 15, fraction = 2) BigDecimal openingLoans,
            @PositiveOrZero(message = "openingEquipment must be >= 0") @Digits(integer = 15, fraction = 2) BigDecimal openingEquipment,
            Map<UUID, @Digits(integer = 15, fraction = 2) BigDecimal> moneyAccountBalances
    ) {}

    /** @param amount positive for something the business has or is owed, and negative for something it owes */
    public record OpeningItem(BalanceSource.Kind kind, UUID documentId, String reference, UUID partnerId, String partnerName, BigDecimal amount) {}

    public record OpeningFigure(String account, BigDecimal amount, List<OpeningItem> items) {}

    /** @param confirmation returned to the server when the user confirms these figures */
    public record OpeningPreview(LocalDate startDate, List<OpeningFigure> figures, BigDecimal openingEquity, List<Blocker> blockers, String confirmation) {}

    public record StartBooksCommand(@NotBlank(message = "confirmation is required") String confirmation) {}

    public record CloseBooksCommand(LocalDate closedThrough, @Size(max = 250) String reason) {}

    public record FinancialYearCommand(@Min(1) @Max(12) int startMonth) {}

    private record Opening(LocalDate date, JournalDraft draft, OpeningPreview preview) {}

    private final AccountingSettingsRepository settingsRepository;
    private final MoneyAccountRepository moneyAccountRepository;
    private final LedgerSetupService ledgerSetup;
    private final CurrentBalances currentBalances;
    private final DataReviewService dataReview;
    private final PartnerNames partnerNames;
    private final JournalPostingService journals;
    private final BusinessDateService businessDates;
    private final AuditRecorder auditRecorder;
    private final TransactionTemplate transaction;

    FinanceSetupService(AccountingSettingsRepository settingsRepository, MoneyAccountRepository moneyAccountRepository,
                        LedgerSetupService ledgerSetup, CurrentBalances currentBalances, DataReviewService dataReview,
                        PartnerNames partnerNames, JournalPostingService journals, BusinessDateService businessDates,
                        AuditRecorder auditRecorder, PlatformTransactionManager transactionManager) {
        this.settingsRepository = settingsRepository;
        this.moneyAccountRepository = moneyAccountRepository;
        this.ledgerSetup = ledgerSetup;
        this.currentBalances = currentBalances;
        this.dataReview = dataReview;
        this.partnerNames = partnerNames;
        this.journals = journals;
        this.businessDates = businessDates;
        this.auditRecorder = auditRecorder;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public SetupView get() {
        AccountingSettings saved = settingsRepository.findAll().stream().findFirst().orElse(null);
        AccountingSettings s = saved != null ? saved : new AccountingSettings();
        return new SetupView(saved != null, s.isStarted(), s.getBooksStartDate(), s.getClosedThroughDate(), s.getFinancialYearStartMonth(),
                s.getVatRegistered(), s.getOpeningLoans(), s.getOpeningEquipment(), moneyAccounts()
                .map(a -> new MoneyAccountOpening(a.getId(), a.getName(), a.getKind(), a.getOpeningBalance())).toList());
    }

    /** Creates the accounts that setup needs. It can be repeated. */
    @Transactional
    public SetupView begin() {
        ledgerSetup.prepare();
        return get();
    }

    @Transactional
    public SetupView update(UpdateSetupCommand cmd) {
        AccountingSettings settings = requireSettings();
        requireNotStarted(settings);
        settings.enterSetup(cmd.vatRegistered(), cmd.openingLoans(), cmd.openingEquipment());
        Map<UUID, BigDecimal> balances = cmd.moneyAccountBalances() == null ? Map.of() : cmd.moneyAccountBalances();
        List<MoneyAccount> accounts = moneyAccounts().toList();
        if (!accounts.stream().map(MoneyAccount::getId).toList().containsAll(balances.keySet())) {
            throw new ValidationException("A cash or bank account does not exist or is not active");
        }
        accounts.forEach(a -> a.setOpeningBalance(balances.get(a.getId())));
        moneyAccountRepository.saveAllAndFlush(accounts);
        settingsRepository.saveAndFlush(settings);
        audit(AuditAction.EDIT, "Finance setup", null, Map.of("vatRegistered", String.valueOf(cmd.vatRegistered()),
                "openingLoans", String.valueOf(cmd.openingLoans()), "openingEquipment", String.valueOf(cmd.openingEquipment()),
                "moneyAccountBalances", String.valueOf(balances)));
        return get();
    }

    @Transactional
    public SetupView setFinancialYear(FinancialYearCommand cmd) {
        AccountingSettings settings = requireSettings();
        settings.setFinancialYearStartMonth(cmd.startMonth());
        settingsRepository.saveAndFlush(settings);
        audit(AuditAction.EDIT, "Financial year", null, Map.of("startMonth", cmd.startMonth()));
        return get();
    }

    /** Calculates what {@link #start} would post. The amounts that it records on older orders are rolled back. */
    public OpeningPreview preview() {
        return transaction.execute(status -> {
            status.setRollbackOnly();
            AccountingSettings settings = requireSettings();
            requireNotStarted(settings);
            return calculate(settings).preview();
        });
    }

    /** Posts the opening balances. It cannot be undone. */
    @Transactional
    public SetupView start(StartBooksCommand cmd) {
        AccountingSettings settings = requireSettings();
        requireNotStarted(settings);
        Opening opening = calculate(settings);
        if (!opening.preview().blockers().isEmpty()) {
            throw new BusinessRuleException("The books cannot start yet. " + opening.preview().blockers().getFirst().message());
        }
        if (!opening.preview().confirmation().equals(cmd.confirmation())) {
            throw new ConflictException("The figures have changed since they were reviewed. Review them again.");
        }
        settings.start(opening.date(), AuditContext.currentActorId());
        settingsRepository.saveAndFlush(settings);
        journals.post(opening.draft());
        audit(AuditAction.START_BOOKS, "Books started", null, Map.of("startDate", opening.date().toString(),
                "openingEquity", opening.preview().openingEquity().toPlainString()));
        return get();
    }

    /** Entries can no longer be dated on or before the closed date. Moving the date back needs a reason. */
    @Transactional
    public SetupView close(CloseBooksCommand cmd) {
        AccountingSettings settings = requireSettings();
        if (!settings.isStarted()) {
            throw new BusinessRuleException("The books have not started");
        }
        LocalDate date = cmd.closedThrough();
        LocalDate current = settings.getClosedThroughDate();
        String reason = cmd.reason() == null || cmd.reason().isBlank() ? null : cmd.reason().trim();
        if (date != null && (date.isBefore(settings.getBooksStartDate()) || !date.isBefore(businessDates.today()))) {
            throw new ValidationException("closedThrough must be from " + settings.getBooksStartDate() + " to yesterday");
        }
        if (current != null && (date == null || date.isBefore(current)) && reason == null) {
            throw new ValidationException("reason is required when a closed period is opened again");
        }
        settings.setClosedThroughDate(date);
        settingsRepository.saveAndFlush(settings);
        audit(AuditAction.CLOSE_PERIOD, "Books closed through", reason, Map.of("from", String.valueOf(current), "to", String.valueOf(date)));
        return get();
    }

    private Opening calculate(AccountingSettings settings) {
        currentBalances.prepare();
        LocalDate date = businessDates.today();
        JournalDraft draft = new JournalDraft(date, LedgerEvent.OPENING_BALANCES, "ACCOUNTING_SETTINGS", settings.getId(),
                "opening-balances", "Opening balances");
        List<OpeningFigure> figures = new ArrayList<>();
        BigDecimal total = Money.ZERO;

        List<MoneyAccount> moneyAccounts = moneyAccounts().toList();
        for (MoneyAccount account : moneyAccounts) {
            BigDecimal amount = Money.round(account.getOpeningBalance());
            draft.addAccount(account.getLedgerAccountId(), amount);
            figures.add(new OpeningFigure(account.getName(), amount, List.of()));
            total = total.add(amount);
        }
        List<CurrentBalances.Item> items = currentBalances.items();
        Map<UUID, String> names = partnerNames.of(items.stream().map(CurrentBalances.Item::partnerId));
        for (AccountRole role : List.of(AccountRole.INVENTORY, AccountRole.ACCOUNTS_RECEIVABLE, AccountRole.SUPPLIER_ADVANCES,
                AccountRole.SUPPLIER_CREDIT, AccountRole.ACCOUNTS_PAYABLE, AccountRole.CUSTOMER_ADVANCES, AccountRole.CUSTOMER_CREDIT)) {
            List<CurrentBalances.Item> own = items.stream().filter(i -> i.account() == role).toList();
            own.forEach(i -> draft.add(role, i.amount(), i.partnerId(), i.orderId()));
            BigDecimal amount = own.stream().map(CurrentBalances.Item::amount).reduce(Money.ZERO, BigDecimal::add);
            figures.add(new OpeningFigure(role.accountName(), amount, own.stream().map(i -> new OpeningItem(i.kind(), i.documentId(),
                    i.reference(), i.partnerId(), names.get(i.partnerId()), i.amount())).toList()));
            total = total.add(amount);
        }
        BigDecimal equipment = Money.round(settings.getOpeningEquipment());
        BigDecimal loans = Money.round(settings.getOpeningLoans()).negate();
        draft.add(AccountRole.EQUIPMENT, equipment, null, null).add(AccountRole.LOANS, loans, null, null);
        figures.add(new OpeningFigure(AccountRole.EQUIPMENT.accountName(), equipment, List.of()));
        figures.add(new OpeningFigure(AccountRole.LOANS.accountName(), loans, List.of()));
        total = total.add(equipment).add(loans);
        draft.add(AccountRole.OPENING_EQUITY, total.negate(), null, null);

        return new Opening(date, draft, new OpeningPreview(date, figures, total, blockers(settings, moneyAccounts), confirmation(date, figures)));
    }

    private List<Blocker> blockers(AccountingSettings settings, List<MoneyAccount> moneyAccounts) {
        List<Blocker> result = new ArrayList<>();
        if (settings.getVatRegistered() == null) {
            result.add(blocker("VAT_NOT_ANSWERED", "Answer whether the business is registered for VAT."));
        } else if (settings.getVatRegistered()) {
            result.add(blocker("VAT_REGISTERED", "A business that is registered for VAT cannot start its books in this version."));
        }
        if (moneyAccounts.stream().allMatch(a -> a.getKind() == MoneyAccount.Kind.CLEARING)) {
            result.add(blocker("NO_MONEY_ACCOUNT", "Add at least one cash or bank account."));
        }
        List<String> missing = moneyAccounts.stream().filter(a -> a.getOpeningBalance() == null).map(MoneyAccount::getName).toList();
        if (!missing.isEmpty()) {
            result.add(new Blocker("BALANCE_NOT_ENTERED", "Enter the balance of these accounts. Enter 0 when an account is empty.", missing));
        }
        if (settings.getOpeningLoans() == null || settings.getOpeningEquipment() == null) {
            result.add(blocker("LOANS_OR_EQUIPMENT_NOT_ENTERED", "Enter the loans still owed and the value of equipment. Enter 0 when there are none."));
        }
        int reviews = dataReview.listOpen().size();
        if (reviews > 0) {
            result.add(blocker("DATA_REVIEW_OPEN", "Decide on the entries in Data Review. Entries left: " + reviews + "."));
        }
        result.addAll(currentBalances.blockers());
        return result;
    }

    private static Blocker blocker(String code, String message) {
        return new Blocker(code, message, List.of());
    }

    /** Identifies the date and every figure, so that the user confirms exactly what is posted. */
    private static String confirmation(LocalDate date, List<OpeningFigure> figures) {
        String text = date + figures.stream().map(f -> f.account() + "=" + f.amount().toPlainString() + f.items().stream()
                .map(i -> i.kind() + ":" + i.documentId() + "=" + i.amount().toPlainString()).sorted()
                .collect(Collectors.joining(",", "[", "]"))).collect(Collectors.joining(";"));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Stream<MoneyAccount> moneyAccounts() {
        return moneyAccountRepository.findAll().stream().filter(MoneyAccount::isActive)
                .sorted(Comparator.comparing(MoneyAccount::getKind).thenComparing(MoneyAccount::getName));
    }

    /** The exclusive lock waits for business actions in progress, so each one is either in the opening balances or posted. */
    private AccountingSettings requireSettings() {
        return settingsRepository.findForUpdate().orElseThrow(() -> new BusinessRuleException("Begin the finance setup first"));
    }

    private static void requireNotStarted(AccountingSettings settings) {
        if (settings.isStarted()) {
            throw new ConflictException("The books have already started");
        }
    }

    private void audit(AuditAction action, String label, String reason, Map<String, Object> details) {
        auditRecorder.record(AccountingAuditEntry.action(action, AuditEntityType.ACCOUNTING_SETTING, null, label, reason, details));
    }
}
