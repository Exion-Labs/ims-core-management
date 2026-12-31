package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.CashFlowCategory;
import com.ims.accounting.domain.model.Journal;
import com.ims.accounting.domain.model.JournalLine;
import com.ims.accounting.domain.model.LedgerEvent;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Read only. JournalPostingService is the only writer. */
public interface JournalLineRepository extends Repository<JournalLine, UUID> {

    List<JournalLine> findByJournalIdOrderByIdAsc(UUID journalId);

    record AccountTotal(UUID accountId, BigDecimal debit, BigDecimal credit) {
        public BigDecimal net() {
            return debit.subtract(credit);
        }
    }

    @Query("""
            select new com.ims.accounting.infrastructure.persistence.JournalLineRepository$AccountTotal(
                l.accountId, sum(l.debit), sum(l.credit))
            from JournalLine l, Journal j
            where j.id = l.journalId and j.accountingDate between :from and :to
            group by l.accountId
            """)
    List<AccountTotal> totals(@Param("from") LocalDate from, @Param("to") LocalDate to);

    record MoneyFlow(CashFlowCategory category, LedgerEvent event, BigDecimal net) {
    }

    /** Money received less money paid. Transfers between accounts and opening balances have no category and are left out. */
    @Query("""
            select new com.ims.accounting.infrastructure.persistence.JournalLineRepository$MoneyFlow(
                l.cashFlowCategory, j.eventType, sum(l.debit - l.credit))
            from JournalLine l, Journal j
            where j.id = l.journalId and l.cashFlowCategory is not null and j.accountingDate between :from and :to
            group by l.cashFlowCategory, j.eventType
            """)
    List<MoneyFlow> moneyFlows(@Param("from") LocalDate from, @Param("to") LocalDate to);

    @Query("""
            select coalesce(sum(l.debit - l.credit), 0) from JournalLine l, Journal j
            where j.id = l.journalId and j.eventType = :event and l.accountId in :accountIds and j.accountingDate between :from and :to
            """)
    BigDecimal netOfEvent(@Param("event") LedgerEvent event, @Param("accountIds") Collection<UUID> accountIds,
                          @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** @param key the item or the customer, or null */
    record RoleTotal(UUID key, AccountRole role, BigDecimal net) {
    }

    @Query("""
            select new com.ims.accounting.infrastructure.persistence.JournalLineRepository$RoleTotal(l.partId, a.role, sum(l.debit - l.credit))
            from JournalLine l, LedgerAccount a, Journal j
            where a.id = l.accountId and j.id = l.journalId and a.role in :roles and j.accountingDate between :from and :to
            group by l.partId, a.role
            """)
    List<RoleTotal> totalsByPart(@Param("roles") Collection<AccountRole> roles, @Param("from") LocalDate from, @Param("to") LocalDate to);

    @Query("""
            select new com.ims.accounting.infrastructure.persistence.JournalLineRepository$RoleTotal(l.partnerId, a.role, sum(l.debit - l.credit))
            from JournalLine l, LedgerAccount a, Journal j
            where a.id = l.accountId and j.id = l.journalId and a.role in :roles and j.accountingDate between :from and :to
            group by l.partnerId, a.role
            """)
    List<RoleTotal> totalsByPartner(@Param("roles") Collection<AccountRole> roles, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** One line of a journal with the details of the journal, in the order of posting within a date. */
    record Movement(Journal journal, JournalLine line, AccountRole role) {
    }

    @Query("""
            select new com.ims.accounting.infrastructure.persistence.JournalLineRepository$Movement(j, l, a.role)
            from JournalLine l, LedgerAccount a, Journal j
            where a.id = l.accountId and j.id = l.journalId and a.id in :accountIds and j.accountingDate between :from and :to
            order by j.accountingDate, j.createdAt, l.id
            """)
    List<Movement> movements(@Param("accountIds") Collection<UUID> accountIds, @Param("from") LocalDate from, @Param("to") LocalDate to, Limit limit);

    record PartyBalance(AccountRole role, UUID orderId, UUID partnerId, BigDecimal net) {
    }

    @Query("""
            select new com.ims.accounting.infrastructure.persistence.JournalLineRepository$PartyBalance(
                a.role, l.orderId, l.partnerId, sum(l.debit - l.credit))
            from JournalLine l, LedgerAccount a
            where a.id = l.accountId and a.role in :roles
            group by a.role, l.orderId, l.partnerId
            """)
    List<PartyBalance> balancesByParty(@Param("roles") Collection<AccountRole> roles);

    @Query("select coalesce(sum(l.debit - l.credit), 0) from JournalLine l")
    BigDecimal netOfAllLines();

    /** Debits less credits of an account over all dates. */
    @Query("select coalesce(sum(l.debit - l.credit), 0) from JournalLine l where l.accountId = :accountId")
    BigDecimal balance(@Param("accountId") UUID accountId);

    /** Debits less credits of an order on the given accounts. */
    @Query("""
            select coalesce(sum(l.debit - l.credit), 0) from JournalLine l, LedgerAccount a
            where a.id = l.accountId and l.orderId = :orderId and a.role in :roles
            """)
    BigDecimal netDebit(@Param("orderId") UUID orderId, @Param("roles") Collection<AccountRole> roles);

    @Query("""
            select coalesce(sum(l.debit - l.credit), 0) from JournalLine l, LedgerAccount a, Journal j
            where a.id = l.accountId and j.id = l.journalId and l.orderId = :orderId and a.role in :roles and j.eventType in :events
            """)
    BigDecimal netDebit(@Param("orderId") UUID orderId, @Param("roles") Collection<AccountRole> roles,
                        @Param("events") Collection<LedgerEvent> events);
}
