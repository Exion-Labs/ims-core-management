package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.domain.model.Journal;
import com.ims.accounting.domain.model.JournalLine;
import com.ims.accounting.domain.model.LedgerAccount;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository;
import com.ims.accounting.infrastructure.persistence.JournalRepository;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import com.ims.shared.Money;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ValidationException;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The only writer of journals. It runs inside the transaction of the business action, so a failed posting cancels
 * that action. Errors in a posting rule are IllegalStateException; errors the user can correct are not.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class JournalPostingService {

    private final AccountingSettingsRepository settingsRepository;
    private final LedgerAccountRepository accountRepository;
    private final JournalRepository journalRepository;
    private final JournalLineRepository lineRepository;
    private final EntityManager entityManager;

    public JournalPostingService(AccountingSettingsRepository settingsRepository, LedgerAccountRepository accountRepository,
                                 JournalRepository journalRepository, JournalLineRepository lineRepository,
                                 EntityManager entityManager) {
        this.settingsRepository = settingsRepository;
        this.accountRepository = accountRepository;
        this.journalRepository = journalRepository;
        this.lineRepository = lineRepository;
        this.entityManager = entityManager;
    }

    /** Returns the journal identifier, or empty when the books have not started or every amount is zero. */
    public Optional<UUID> post(JournalDraft draft) {
        if (!isOpenFor(draft.date)) {
            return Optional.empty();
        }
        BigDecimal debits = BigDecimal.ZERO;
        BigDecimal credits = BigDecimal.ZERO;
        for (JournalDraft.Line line : draft.lines) {
            debits = debits.add(checked(line.debit(), draft));
            credits = credits.add(checked(line.credit(), draft));
        }
        if (debits.compareTo(credits) != 0) {
            throw new IllegalStateException("Posting " + draft.eventKey + " is not balanced: debits " + debits + ", credits " + credits);
        }
        if (debits.signum() == 0) {
            return Optional.empty();
        }
        if (journalRepository.existsByEventKey(draft.eventKey)) {
            throw new IllegalStateException("Event " + draft.eventKey + " has already been posted");
        }

        List<JournalDraft.Line> lines = draft.lines.stream()
                .filter(l -> l.debit().signum() != 0 || l.credit().signum() != 0).toList();
        Map<AccountRole, UUID> accounts = accountRepository.findByRoleIsNotNull().stream()
                .collect(Collectors.toMap(LedgerAccount::getRole, LedgerAccount::getId));
        UUID reversedId = draft.reversesEventKey == null ? null
                : journalRepository.findByEventKey(draft.reversesEventKey).map(Journal::getId).orElse(null);
        if (reversedId != null && journalRepository.existsByReversesJournalId(reversedId)) {
            throw new ConflictException("This entry has already been reversed");
        }
        Journal journal = new Journal(draft.date, draft.eventType, draft.sourceType, draft.sourceId, draft.eventKey,
                draft.description, lines.size(), Money.round(debits), reversedId);
        return save(journal, lines, l -> new JournalLine(journal.getId(), accountId(l, accounts),
                Money.round(l.debit()), Money.round(l.credit()), l.partnerId(), l.orderId(), l.partId(), l.cashFlowCategory()));
    }

    /**
     * Posts the opposite of an earlier journal on the given date. Returns empty when the books have not started.
     * It does not suit entries on an order balance, because the split between receivable and advance may have changed.
     * The caller must handle events from before the start date, because they have no journal to reverse.
     */
    public Optional<UUID> reverse(String originalEventKey, String eventKey, LocalDate date, String description) {
        if (!isOpenFor(date)) {
            return Optional.empty();
        }
        Journal original = journalRepository.findByEventKey(originalEventKey)
                .orElseThrow(() -> new IllegalStateException("Event " + originalEventKey + " has no journal to reverse"));
        if (original.getReversesJournalId() != null) {
            throw new IllegalStateException("Journal " + original.getId() + " is a reversal and cannot be reversed");
        }
        if (journalRepository.existsByReversesJournalId(original.getId())) {
            throw new ConflictException("This entry has already been reversed");
        }
        if (date.isBefore(original.getAccountingDate())) {
            throw new ValidationException("The reversal date (" + date + ") cannot be earlier than the original entry ("
                    + original.getAccountingDate() + ")");
        }
        Journal reversal = new Journal(date, original.getEventType(), original.getSourceType(), original.getSourceId(),
                eventKey, description, original.getLineCount(), original.getTotalAmount(), original.getId());
        return save(reversal, lineRepository.findByJournalIdOrderByIdAsc(original.getId()), l -> l.reversedFor(reversal.getId()));
    }

    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public boolean isPosted(String eventKey) {
        return journalRepository.existsByEventKey(eventKey);
    }

    /** A new key for an event that can occur several times on one record. The caller must hold the lock on that record. */
    public String nextKey(String prefix) {
        return prefix + ":" + (journalRepository.countByEventKeyStartingWith(prefix + ":") + 1);
    }

    /**
     * Returns false when the books have not started. Otherwise it rejects a date outside the open period, and holds a
     * shared lock so that the period cannot change until the transaction ends.
     */
    public boolean isOpenFor(LocalDate date) {
        AccountingSettings settings = settingsRepository.findForPosting().orElse(null);
        if (settings == null || !settings.isStarted()) {
            return false;
        }
        if (date.isBefore(settings.getBooksStartDate())) {
            throw new ValidationException("The date (" + date + ") is earlier than the start of the books ("
                    + settings.getBooksStartDate() + "). Enter a later date.");
        }
        LocalDate closed = settings.getClosedThroughDate();
        if (closed != null && !date.isAfter(closed)) {
            throw new ValidationException("The books are closed through " + closed + ". Enter a later date than " + date
                    + ", or ask an administrator to reopen the period.");
        }
        return true;
    }

    private <T> Optional<UUID> save(Journal journal, List<T> lines, Function<T, JournalLine> toLine) {
        entityManager.persist(journal);
        entityManager.flush();
        lines.forEach(line -> entityManager.persist(toLine.apply(line)));
        entityManager.flush();
        return Optional.of(journal.getId());
    }

    private static BigDecimal checked(BigDecimal amount, JournalDraft draft) {
        if (amount == null || amount.signum() < 0 || amount.stripTrailingZeros().scale() > Money.SCALE) {
            throw new IllegalStateException("Posting " + draft.eventKey + " has an invalid amount: " + amount);
        }
        return amount;
    }

    private static UUID accountId(JournalDraft.Line line, Map<AccountRole, UUID> accounts) {
        UUID id = line.role() == null ? line.accountId() : accounts.get(line.role());
        if (id == null) {
            throw new IllegalStateException("No ledger account exists for " + line.role());
        }
        return id;
    }
}
