package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.CashFlowCategory;
import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.accounting.domain.model.MoneyAccount;
import com.ims.accounting.domain.model.MoneyMovement;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import com.ims.accounting.infrastructure.persistence.MoneyMovementRepository;
import com.ims.common.audit.AccountingAuditEntry;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditEntityType;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.time.BusinessDateService;
import com.ims.shared.Money;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/** Records transfers, cleared checks, owner money, loans, and other income. */
@Service
public class MoneyMovementService {

    public record MoneyMovementView(
            UUID id, MoneyMovement.Type type, LocalDate date, BigDecimal amount, BigDecimal interestAmount, UUID moneyAccountId,
            UUID toAccountId, String description, boolean voided, Instant voidedAt, String voidReason
    ) {}

    /**
     * @param amount         for a loan repayment, the part that reduces the loan
     * @param interestAmount the interest paid with a loan repayment
     * @param toAccountId    the receiving account of a transfer or a cleared check
     */
    public record RecordMoneyMovementCommand(
            @NotNull(message = "type is required") MoneyMovement.Type type,
            LocalDate date,
            @NotNull(message = "amount is required") @PositiveOrZero(message = "amount must be >= 0")
            @Digits(integer = 15, fraction = 2) BigDecimal amount,
            @PositiveOrZero(message = "interestAmount must be >= 0") @Digits(integer = 15, fraction = 2) BigDecimal interestAmount,
            @NotNull(message = "moneyAccountId is required") UUID moneyAccountId,
            UUID toAccountId,
            @Size(max = 500) String description
    ) {}

    private final MoneyMovementRepository movementRepository;
    private final LedgerAccountRepository accountRepository;
    private final JournalLineRepository lineRepository;
    private final MoneyAccountService moneyAccounts;
    private final BooksService books;
    private final JournalPostingService journals;
    private final BusinessDateService businessDates;
    private final AuditRecorder auditRecorder;

    public MoneyMovementService(MoneyMovementRepository movementRepository, LedgerAccountRepository accountRepository,
                                JournalLineRepository lineRepository, MoneyAccountService moneyAccounts, BooksService books,
                                JournalPostingService journals, BusinessDateService businessDates, AuditRecorder auditRecorder) {
        this.movementRepository = movementRepository;
        this.accountRepository = accountRepository;
        this.lineRepository = lineRepository;
        this.moneyAccounts = moneyAccounts;
        this.books = books;
        this.journals = journals;
        this.businessDates = businessDates;
        this.auditRecorder = auditRecorder;
    }

    @Transactional(readOnly = true)
    public Page<MoneyMovementView> search(LocalDate from, LocalDate to, Pageable pageable) {
        return movementRepository.findByDateBetween(from, to, pageable).map(MoneyMovementService::toView);
    }

    @Transactional
    public MoneyMovementView record(RecordMoneyMovementCommand cmd) {
        if (!books.isStartedForUpdate()) {
            throw new BusinessRuleException("The books have not started. Enter the current balances in the finance setup instead.");
        }
        BigDecimal interest = cmd.interestAmount() == null ? Money.ZERO : cmd.interestAmount();
        if (cmd.amount().add(interest).signum() == 0) {
            throw new ValidationException("Enter an amount greater than zero");
        }
        if (interest.signum() != 0 && cmd.type() != MoneyMovement.Type.LOAN_REPAID) {
            throw new ValidationException("interestAmount applies only to a loan repayment");
        }
        MoneyAccount account = moneyAccounts.requireActive(cmd.moneyAccountId());
        MoneyAccount receiver = receiver(cmd, account);
        if (cmd.type() == MoneyMovement.Type.LOAN_REPAID) {
            requireLoanBalance(cmd.amount(), "The repayment is more than the loans still owed");
        }
        LocalDate date = businessDates.resolveDate(cmd.date(), "date");
        String description = cmd.description() == null || cmd.description().isBlank() ? null : cmd.description().trim();
        MoneyMovement movement = movementRepository.saveAndFlush(new MoneyMovement(cmd.type(), date, cmd.amount(), interest,
                account.getId(), receiver == null ? null : receiver.getId(), description));
        post(movement, account.getLedgerAccountId(), receiver == null ? null : receiver.getLedgerAccountId());
        audit(movement, AuditAction.CREATE, null);
        return toView(movement);
    }

    @Transactional
    public MoneyMovementView voidMovement(UUID id, ExpenseService.VoidCommand cmd) {
        MoneyMovement movement = movementRepository.findForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Entry not found"));
        if (movement.isVoided()) {
            throw new ConflictException("This entry is voided");
        }
        if (movement.getType() == MoneyMovement.Type.LOAN_RECEIVED) {
            requireLoanBalance(movement.getAmount(), "Part of this loan has been repaid. Void the repayments first.");
        }
        String reason = cmd.reason().trim();
        movement.markVoided(reason);
        movementRepository.saveAndFlush(movement);
        journals.reverse("movement:" + id, "movement-void:" + id, businessDates.today(), "Voided: " + describe(movement));
        audit(movement, AuditAction.VOID_PAYMENT, reason);
        return toView(movement);
    }

    private MoneyAccount receiver(RecordMoneyMovementCommand cmd, MoneyAccount payer) {
        boolean transfer = cmd.type() == MoneyMovement.Type.TRANSFER || cmd.type() == MoneyMovement.Type.CHECK_CLEARED;
        if (transfer != (cmd.toAccountId() != null)) {
            throw new ValidationException(transfer ? "toAccountId is required: select the receiving account"
                    : "toAccountId applies only to a transfer or a cleared check");
        }
        if (!transfer) {
            return null;
        }
        MoneyAccount receiver = moneyAccounts.requireActive(cmd.toAccountId());
        if (receiver.getId().equals(payer.getId())) {
            throw new ValidationException("The two accounts must be different");
        }
        if (cmd.type() == MoneyMovement.Type.CHECK_CLEARED
                && (payer.getKind() != MoneyAccount.Kind.CLEARING || receiver.getKind() != MoneyAccount.Kind.BANK)) {
            throw new ValidationException("A cleared check moves from checks not yet cleared to a bank account");
        }
        return receiver;
    }

    /** The settings row is locked in shared mode only, so the loan account row is locked to keep two entries apart. */
    private void requireLoanBalance(BigDecimal amount, String message) {
        UUID loans = accountRepository.findForUpdate(AccountRole.LOANS).orElseThrow().getId();
        if (amount.compareTo(lineRepository.balance(loans).negate()) > 0) {
            throw new BusinessRuleException(message);
        }
    }

    private void post(MoneyMovement m, UUID account, UUID receiver) {
        JournalDraft draft = new JournalDraft(m.getDate(), LedgerEvent.valueOf(m.getType().name()), "MONEY_MOVEMENT", m.getId(),
                "movement:" + m.getId(), describe(m));
        BigDecimal amount = m.getAmount();
        switch (m.getType()) {
            case TRANSFER, CHECK_CLEARED -> draft.addAccount(receiver, amount).addAccount(account, amount.negate());
            case OWNER_IN -> draft.addMoney(account, amount, null, null, CashFlowCategory.FINANCING)
                    .add(AccountRole.OWNER_CAPITAL, amount.negate(), null, null);
            case OWNER_OUT -> draft.add(AccountRole.OWNER_DRAWINGS, amount, null, null)
                    .addMoney(account, amount.negate(), null, null, CashFlowCategory.FINANCING);
            case LOAN_RECEIVED -> draft.addMoney(account, amount, null, null, CashFlowCategory.FINANCING)
                    .add(AccountRole.LOANS, amount.negate(), null, null);
            case LOAN_REPAID -> draft.add(AccountRole.LOANS, amount, null, null)
                    .add(AccountRole.INTEREST_EXPENSE, m.getInterestAmount(), null, null)
                    .addMoney(account, amount.negate(), null, null, CashFlowCategory.FINANCING)
                    .addMoney(account, m.getInterestAmount().negate(), null, null, CashFlowCategory.OPERATING);
            case OTHER_INCOME -> draft.addMoney(account, amount, null, null, CashFlowCategory.OPERATING)
                    .add(AccountRole.OTHER_INCOME, amount.negate(), null, null);
        }
        journals.post(draft);
    }

    private static String describe(MoneyMovement m) {
        String name = switch (m.getType()) {
            case TRANSFER -> "Transfer";
            case CHECK_CLEARED -> "Check cleared";
            case OWNER_IN -> "Owner money in";
            case OWNER_OUT -> "Owner money out";
            case LOAN_RECEIVED -> "Loan received";
            case LOAN_REPAID -> "Loan repaid";
            case OTHER_INCOME -> "Other income";
        };
        String text = m.getDescription() == null ? name : name + ": " + m.getDescription();
        return text.length() > 480 ? text.substring(0, 480) : text;
    }

    private static MoneyMovementView toView(MoneyMovement m) {
        return new MoneyMovementView(m.getId(), m.getType(), m.getDate(), m.getAmount(), m.getInterestAmount(), m.getMoneyAccountId(),
                m.getToAccountId(), m.getDescription(), m.isVoided(), m.getVoidedAt(), m.getVoidReason());
    }

    private void audit(MoneyMovement m, AuditAction action, String reason) {
        auditRecorder.record(AccountingAuditEntry.action(action, AuditEntityType.MONEY_MOVEMENT, m.getId(), m.getType().name(), reason,
                Map.of("amount", m.getAmount().toPlainString(), "interestAmount", m.getInterestAmount().toPlainString(),
                        "date", m.getDate().toString(), "moneyAccountId", m.getMoneyAccountId().toString())));
    }
}
