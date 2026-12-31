package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.Expense;
import com.ims.accounting.infrastructure.persistence.ExpenseRepository;
import com.ims.accounting.spi.BalanceSource;
import com.ims.accounting.spi.BalanceSource.Balance;
import com.ims.accounting.spi.BalanceSource.Blocker;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** What each ledger account should hold according to the orders, returns, receipts, stock, and unpaid expenses. */
@Component
class CurrentBalances {

    /**
     * @param amount     positive for a debit balance and negative for a credit balance
     * @param orderId    set only for the balance of a sales or purchase order
     * @param documentId the record behind the balance, or null for stock
     */
    record Item(AccountRole account, BigDecimal amount, UUID partnerId, UUID orderId, BalanceSource.Kind kind, UUID documentId,
                String reference, LocalDate dueDate) {}

    private final List<BalanceSource> sources;
    private final ExpenseRepository expenseRepository;

    CurrentBalances(List<BalanceSource> sources, ExpenseRepository expenseRepository) {
        this.sources = sources;
        this.expenseRepository = expenseRepository;
    }

    void prepare() {
        sources.forEach(BalanceSource::prepare);
    }

    List<Blocker> blockers() {
        return sources.stream().flatMap(s -> s.blockers().stream()).toList();
    }

    List<Item> items() {
        List<Item> result = new ArrayList<>();
        sources.forEach(source -> source.balances().forEach(b -> result.add(toItem(b))));
        for (Expense e : expenseRepository.findUnpaid()) {
            result.add(new Item(AccountRole.ACCOUNTS_PAYABLE, e.getAmount().negate(), null, null, null, e.getId(),
                    e.getPayee() != null ? e.getPayee() : e.getDescription(), e.getExpenseDate()));
        }
        return result;
    }

    private static Item toItem(Balance b) {
        boolean owedToUs = b.amount().signum() > 0;
        AccountRole account = switch (b.kind()) {
            case SALES_ORDER -> owedToUs ? AccountRole.ACCOUNTS_RECEIVABLE : AccountRole.CUSTOMER_ADVANCES;
            case PURCHASE_ORDER -> owedToUs ? AccountRole.SUPPLIER_ADVANCES : AccountRole.ACCOUNTS_PAYABLE;
            case CUSTOMER_RECEIPT -> AccountRole.CUSTOMER_ADVANCES;
            case CUSTOMER_RETURN -> AccountRole.CUSTOMER_CREDIT;
            case SUPPLIER_RETURN -> AccountRole.SUPPLIER_CREDIT;
            case STOCK -> AccountRole.INVENTORY;
        };
        boolean order = b.kind() == BalanceSource.Kind.SALES_ORDER || b.kind() == BalanceSource.Kind.PURCHASE_ORDER;
        return new Item(account, b.amount(), b.partnerId(), order ? b.documentId() : null, b.kind(), b.documentId(), b.reference(), b.dueDate());
    }
}
