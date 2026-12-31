package com.ims.accounting.infrastructure.persistence;

import com.ims.accounting.domain.model.Journal;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

/** Read only. JournalPostingService is the only writer. */
public interface JournalRepository extends Repository<Journal, UUID> {

    Optional<Journal> findByEventKey(String eventKey);

    boolean existsByEventKey(String eventKey);

    long countByEventKeyStartingWith(String prefix);

    boolean existsByReversesJournalId(UUID journalId);
}
