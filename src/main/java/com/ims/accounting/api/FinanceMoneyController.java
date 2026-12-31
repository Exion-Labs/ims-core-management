package com.ims.accounting.api;

import com.ims.accounting.application.ExpenseService;
import com.ims.accounting.application.MoneyAccountService;
import com.ims.accounting.application.MoneyMovementService;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.shared.PaginationUtils;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Cash and bank accounts, expenses, and money that moves without an order. */
@RestController
@RequestMapping("/api/v1/finance")
@RequiresFeature(Feature.ACCOUNTING)
public class FinanceMoneyController {

    private static final LocalDate EARLIEST = LocalDate.of(2000, 1, 1);
    private static final LocalDate LATEST = LocalDate.of(2999, 12, 31);

    private final MoneyAccountService moneyAccounts;
    private final ExpenseService expenses;
    private final MoneyMovementService movements;

    public FinanceMoneyController(MoneyAccountService moneyAccounts, ExpenseService expenses, MoneyMovementService movements) {
        this.moneyAccounts = moneyAccounts;
        this.expenses = expenses;
        this.movements = movements;
    }

    @GetMapping("/money-accounts")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public List<MoneyAccountService.MoneyAccountView> listMoneyAccounts() {
        return moneyAccounts.list();
    }

    /** Names only, for payment forms used by staff without access to finance. */
    @GetMapping("/payment-accounts")
    @PreAuthorize("hasAnyAuthority('ORDER:VIEW', 'FINANCE:VIEW')")
    public List<MoneyAccountService.PaymentAccountView> listPaymentAccounts() {
        return moneyAccounts.listForPayments();
    }

    @PostMapping("/money-accounts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public MoneyAccountService.MoneyAccountView createMoneyAccount(@Valid @RequestBody MoneyAccountService.CreateMoneyAccountCommand cmd) {
        return moneyAccounts.create(cmd);
    }

    @PutMapping("/money-accounts/{id}")
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public MoneyAccountService.MoneyAccountView updateMoneyAccount(
            @PathVariable UUID id, @Valid @RequestBody MoneyAccountService.UpdateMoneyAccountCommand cmd) {
        return moneyAccounts.update(id, cmd);
    }

    @PutMapping("/payment-accounts")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public List<MoneyAccountService.PaymentAccountView> setUsualAccounts(@RequestBody Map<String, UUID> accountsByMethod) {
        return moneyAccounts.setUsualAccounts(accountsByMethod);
    }

    @GetMapping("/money-movements")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public Page<MoneyMovementService.MoneyMovementView> listMovements(
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return movements.search(from == null ? EARLIEST : from, to == null ? LATEST : to,
                PaginationUtils.pageable(page, size, Sort.by(Sort.Direction.DESC, "date", "createdAt")));
    }

    @PostMapping("/money-movements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public MoneyMovementService.MoneyMovementView recordMovement(@Valid @RequestBody MoneyMovementService.RecordMoneyMovementCommand cmd) {
        return movements.record(cmd);
    }

    @PostMapping("/money-movements/{id}/void")
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public MoneyMovementService.MoneyMovementView voidMovement(@PathVariable UUID id, @Valid @RequestBody ExpenseService.VoidCommand cmd) {
        return movements.voidMovement(id, cmd);
    }

    @GetMapping("/expense-categories")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public List<ExpenseService.ExpenseCategoryView> listCategories() {
        return expenses.listCategories();
    }

    @PostMapping("/expense-categories")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public List<ExpenseService.ExpenseCategoryView> createCategory(@Valid @RequestBody ExpenseService.SaveExpenseCategoryCommand cmd) {
        return expenses.createCategory(cmd);
    }

    @PutMapping("/expense-categories/{id}")
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public List<ExpenseService.ExpenseCategoryView> updateCategory(
            @PathVariable UUID id, @Valid @RequestBody ExpenseService.SaveExpenseCategoryCommand cmd) {
        return expenses.updateCategory(id, cmd);
    }

    @GetMapping("/expenses")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public Page<ExpenseService.ExpenseView> listExpenses(
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(defaultValue = "false") boolean unpaidOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return expenses.search(from == null ? EARLIEST : from, to == null ? LATEST : to, categoryId, unpaidOnly,
                PaginationUtils.pageable(page, size, Sort.by(Sort.Direction.DESC, "expenseDate", "createdAt")));
    }

    @PostMapping("/expenses")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public ExpenseService.ExpenseView recordExpense(@Valid @RequestBody ExpenseService.RecordExpenseCommand cmd) {
        return expenses.record(cmd);
    }

    @PostMapping("/expenses/{id}/pay")
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public ExpenseService.ExpenseView payExpense(@PathVariable UUID id, @Valid @RequestBody ExpenseService.PayExpenseCommand cmd) {
        return expenses.pay(id, cmd);
    }

    @PostMapping("/expenses/{id}/void")
    @PreAuthorize("hasAuthority('FINANCE:POST')")
    public ExpenseService.ExpenseView voidExpense(@PathVariable UUID id, @Valid @RequestBody ExpenseService.VoidCommand cmd) {
        return expenses.voidExpense(id, cmd);
    }
}
