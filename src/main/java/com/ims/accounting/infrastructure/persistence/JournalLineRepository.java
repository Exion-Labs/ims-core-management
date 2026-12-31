package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.JournalLine;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

/** Read only. JournalPostingService is the only writer. */
public interface JournalLineRepository extends Repository<JournalLine, UUID> {

    List<JournalLine> findByJournalIdOrderByIdAsc(UUID journalId);
}
