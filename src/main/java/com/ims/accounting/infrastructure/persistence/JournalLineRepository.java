package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.JournalLine;
import com.ims.accounting.domain.model.LedgerEvent;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Read only. JournalPostingService is the only writer. */
public interface JournalLineRepository extends Repository<JournalLine, UUID> {

    List<JournalLine> findByJournalIdOrderByIdAsc(UUID journalId);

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
