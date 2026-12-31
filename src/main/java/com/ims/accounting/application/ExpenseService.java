package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.CashFlowCategory;
import com.ims.accounting.domain.model.Expense;
import com.ims.accounting.domain.model.ExpenseCategory;
import com.ims.accounting.domain.model.LedgerAccount;
import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.accounting.infrastructure.persistence.ExpenseCategoryRepository;
import com.ims.accounting.infrastructure.persistence.ExpenseRepository;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import com.ims.common.audit.AccountingAuditEntry;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditEntityType;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.time.BusinessDateService;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Records expenses and equipment, paid at once or later. */
@Service
public class ExpenseService {

    private static final String SOURCE = "EXPENSE";

    /** @param asset true for equipment, which is kept on the balance sheet and is not a cost in the profit and loss */
    public record ExpenseCategoryView(UUID id, String name, boolean asset, boolean active) {}

    public record SaveExpenseCategoryCommand(@NotBlank(message = "name is required") @Size(max = 150) String name, Boolean active) {}

    public record ExpenseView(
            UUID id, UUID categoryId, String categoryName, LocalDate expenseDate, BigDecimal amount, String payee, String description,
            boolean opening, UUID moneyAccountId, LocalDate paidOn, boolean voided, Instant voidedAt, String voidReason
    ) {}

    /** @param moneyAccountId the account that paid it, or null when it is not paid yet */
    public record RecordExpenseCommand(
            @NotNull(message = "categoryId is required") UUID categoryId,
            LocalDate expenseDate,
            @NotNull(message = "amount is required") @Positive(message = "amount must be > 0") @Digits(integer = 15, fraction = 2) BigDecimal amount,
            @Size(max = 150) String payee,
            @Size(max = 500) String description,
            UUID moneyAccountId
    ) {}

    public record PayExpenseCommand(@NotNull(message = "moneyAccountId is required") UUID moneyAccountId, LocalDate paidOn) {}

    public record VoidCommand(@NotBlank(message = "reason is required") @Size(max = 250) String reason) {}

    private final ExpenseRepository expenseRepository;
    private final ExpenseCategoryRepository categoryRepository;
    private final LedgerAccountRepository accountRepository;
    private final LedgerAccountCreator accountCreator;
    private final MoneyAccountService moneyAccounts;
    private final BooksService books;
    private final JournalPostingService journals;
    private final BusinessDateService businessDates;
    private final AuditRecorder auditRecorder;

    public ExpenseService(ExpenseRepository expenseRepository, ExpenseCategoryRepository categoryRepository,
                          LedgerAccountRepository accountRepository, LedgerAccountCreator accountCreator,
                          MoneyAccountService moneyAccounts, BooksService books, JournalPostingService journals,
                          BusinessDateService businessDates, AuditRecorder auditRecorder) {
        this.expenseRepository = expenseRepository;
        this.categoryRepository = categoryRepository;
        this.accountRepository = accountRepository;
        this.accountCreator = accountCreator;
        this.moneyAccounts = moneyAccounts;
        this.books = books;
        this.journals = journals;
        this.businessDates = businessDates;
        this.auditRecorder = auditRecorder;
    }

    @Transactional(readOnly = true)
    public List<ExpenseCategoryView> listCategories() {
        UUID equipment = accountRepository.findByRole(AccountRole.EQUIPMENT).map(LedgerAccount::getId).orElse(null);
        return categoryRepository.findAllByOrderByNameAsc().stream()
                .map(c -> new ExpenseCategoryView(c.getId(), c.getName(), c.getLedgerAccountId().equals(equipment), c.isActive())).toList();
    }

    @Transactional
    public List<ExpenseCategoryView> createCategory(SaveExpenseCategoryCommand cmd) {
        String name = cmd.name().trim();
        requireUnusedName(name, new UUID(0, 0));
        ExpenseCategory category = categoryRepository.saveAndFlush(new ExpenseCategory(name,
                accountCreator.create(name, LedgerAccountCreator.Range.EXPENSE).getId()));
        auditCategory(category, AuditAction.CREATE);
        return listCategories();
    }

    @Transactional
    public List<ExpenseCategoryView> updateCategory(UUID id, SaveExpenseCategoryCommand cmd) {
        ExpenseCategory category = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Expense category not found"));
        LedgerAccount account = accountRepository.findById(category.getLedgerAccountId()).orElseThrow();
        String name = cmd.name().trim();
        requireUnusedName(name, id);
        if (account.getRole() != null && !name.equals(category.getName())) {
            throw new BusinessRuleException("The equipment category cannot be renamed");
        }
        category.update(name, cmd.active() == null ? category.isActive() : cmd.active());
        account.rename(name);
        categoryRepository.saveAndFlush(category);
        auditCategory(category, AuditAction.EDIT);
        return listCategories();
    }

    @Transactional(readOnly = true)
    public Page<ExpenseView> search(LocalDate from, LocalDate to, UUID categoryId, boolean unpaidOnly, Pageable pageable) {
        Map<UUID, ExpenseCategory> categories = categoryRepository.findAll().stream()
                .collect(Collectors.toMap(ExpenseCategory::getId, Function.identity()));
        return expenseRepository.search(from, to, categoryId, unpaidOnly, pageable)
                .map(e -> toView(e, categories.get(e.getCategoryId())));
    }

    /** Before the books start, only amounts still owed can be entered. They become part of the opening balances. */
    @Transactional
    public ExpenseView record(RecordExpenseCommand cmd) {
        ExpenseCategory category = categoryRepository.findById(cmd.categoryId()).filter(ExpenseCategory::isActive)
                .orElseThrow(() -> new ValidationException("The expense category does not exist or is not active"));
        LocalDate date = businessDates.resolveDate(cmd.expenseDate(), "expenseDate");
        boolean started = books.isStartedForUpdate();
        if (!started && cmd.moneyAccountId() != null) {
            throw new BusinessRuleException("Before the books start, enter only expenses that are not paid yet");
        }
        Expense expense = new Expense(category.getId(), date, cmd.amount(), blankToNull(cmd.payee()), blankToNull(cmd.description()), !started);
        UUID moneyLedgerAccount = null;
        if (cmd.moneyAccountId() != null) {
            moneyLedgerAccount = moneyAccounts.requireActive(cmd.moneyAccountId()).getLedgerAccountId();
            expense.markPaid(cmd.moneyAccountId(), date);
        }
        expenseRepository.saveAndFlush(expense);
        if (started) {
            JournalDraft draft = new JournalDraft(date, LedgerEvent.EXPENSE, SOURCE, expense.getId(), expenseKey(expense),
                    describe(category, expense)).addAccount(category.getLedgerAccountId(), expense.getAmount());
            if (moneyLedgerAccount == null) {
                draft.add(AccountRole.ACCOUNTS_PAYABLE, expense.getAmount().negate(), null, null);
            } else {
                draft.addMoney(moneyLedgerAccount, expense.getAmount().negate(), null, null, cashFlow(category));
            }
            journals.post(draft);
        }
        audit(expense, category, AuditAction.CREATE, null);
        return toView(expense, category);
    }

    @Transactional
    public ExpenseView pay(UUID id, PayExpenseCommand cmd) {
        Expense expense = requireForUpdate(id);
        if (expense.isPaid()) {
            throw new ConflictException("This expense is already paid");
        }
        if (!books.isStartedForUpdate()) {
            throw new BusinessRuleException("Before the books start, void an expense that has been paid; it is then left out of the opening balances");
        }
        LocalDate date = businessDates.resolveDate(cmd.paidOn(), "paidOn");
        if (date.isBefore(expense.getExpenseDate())) {
            throw new ValidationException("paidOn cannot be earlier than the date of the expense");
        }
        ExpenseCategory category = category(expense);
        UUID moneyLedgerAccount = moneyAccounts.requireActive(cmd.moneyAccountId()).getLedgerAccountId();
        expense.markPaid(cmd.moneyAccountId(), date);
        expenseRepository.saveAndFlush(expense);
        journals.post(new JournalDraft(date, LedgerEvent.EXPENSE_PAID, SOURCE, expense.getId(), paymentKey(expense),
                "Paid: " + describe(category, expense))
                .add(AccountRole.ACCOUNTS_PAYABLE, expense.getAmount(), null, null)
                .addMoney(moneyLedgerAccount, expense.getAmount().negate(), null, null, cashFlow(category)));
        audit(expense, category, AuditAction.RECORD_PAYMENT, null);
        return toView(expense, category);
    }

    /** Takes back the expense and its payment. An amount owed before the start date corrects opening equity. */
    @Transactional
    public ExpenseView voidExpense(UUID id, VoidCommand cmd) {
        Expense expense = requireForUpdate(id);
        ExpenseCategory category = category(expense);
        String reason = cmd.reason().trim();
        expense.markVoided(reason);
        expenseRepository.saveAndFlush(expense);
        if (books.isStartedForUpdate()) {
            LocalDate today = businessDates.today();
            String description = "Voided: " + describe(category, expense);
            if (journals.isPosted(paymentKey(expense))) {
                journals.reverse(paymentKey(expense), "expense-payment-void:" + id, today, description);
            }
            if (expense.isOpening()) {
                journals.post(new JournalDraft(today, LedgerEvent.EXPENSE_VOIDED, SOURCE, id, "expense-void:" + id, description)
                        .add(AccountRole.ACCOUNTS_PAYABLE, expense.getAmount(), null, null)
                        .add(AccountRole.OPENING_EQUITY, expense.getAmount().negate(), null, null));
            } else {
                journals.reverse(expenseKey(expense), "expense-void:" + id, today, description);
            }
        }
        audit(expense, category, AuditAction.VOID_PAYMENT, reason);
        return toView(expense, category);
    }

    private Expense requireForUpdate(UUID id) {
        Expense expense = expenseRepository.findForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Expense not found"));
        if (expense.isVoided()) {
            throw new ConflictException("This expense is voided");
        }
        return expense;
    }

    private ExpenseCategory category(Expense expense) {
        return categoryRepository.findById(expense.getCategoryId()).orElseThrow();
    }

    private CashFlowCategory cashFlow(ExpenseCategory category) {
        return accountRepository.findById(category.getLedgerAccountId()).orElseThrow().getRole() == AccountRole.EQUIPMENT
                ? CashFlowCategory.INVESTING : CashFlowCategory.OPERATING;
    }

    private void requireUnusedName(String name, UUID ownId) {
        if (categoryRepository.existsByNameIgnoreCaseAndIdNot(name, ownId)) {
            throw new ConflictException("A category with this name already exists");
        }
    }

    private static String describe(ExpenseCategory category, Expense expense) {
        return expense.getPayee() == null ? category.getName() : category.getName() + ", " + expense.getPayee();
    }

    private static String expenseKey(Expense expense) {
        return "expense:" + expense.getId();
    }

    private static String paymentKey(Expense expense) {
        return "expense-payment:" + expense.getId();
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static ExpenseView toView(Expense e, ExpenseCategory category) {
        return new ExpenseView(e.getId(), e.getCategoryId(), category.getName(), e.getExpenseDate(), e.getAmount(), e.getPayee(),
                e.getDescription(), e.isOpening(), e.getMoneyAccountId(), e.getPaidOn(), e.isVoided(), e.getVoidedAt(), e.getVoidReason());
    }

    private void audit(Expense expense, ExpenseCategory category, AuditAction action, String reason) {
        auditRecorder.record(AccountingAuditEntry.action(action, AuditEntityType.EXPENSE, expense.getId(), describe(category, expense), reason,
                Map.of("amount", expense.getAmount().toPlainString(), "expenseDate", expense.getExpenseDate().toString(),
                        "paidOn", expense.isPaid() ? expense.getPaidOn().toString() : "")));
    }

    private void auditCategory(ExpenseCategory category, AuditAction action) {
        auditRecorder.record(AccountingAuditEntry.action(action, AuditEntityType.EXPENSE_CATEGORY, category.getId(), category.getName(),
                null, Map.of("active", category.isActive())));
    }
}
