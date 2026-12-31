package com.ims.common.email;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EmailOutboxRepository extends JpaRepository<EmailOutboxMessage, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
            SELECT m FROM EmailOutboxMessage m
            WHERE m.status = com.ims.common.email.EmailOutboxMessage.Status.PENDING
              AND m.nextAttemptAt <= :now
            ORDER BY m.createdAt ASC
            """)
    List<EmailOutboxMessage> findDueForUpdate(@Param("now") Instant now, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM EmailOutboxMessage m WHERE m.id = :id")
    Optional<EmailOutboxMessage> findByIdForUpdate(@Param("id") UUID id);

    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE EmailOutboxMessage m
            SET m.status = com.ims.common.email.EmailOutboxMessage.Status.SUPERSEDED
            WHERE m.userId = :userId
              AND m.template = :template
              AND m.status = com.ims.common.email.EmailOutboxMessage.Status.PENDING
            """)
    int supersedePending(@Param("userId") UUID userId, @Param("template") EmailTemplate template);

    List<EmailOutboxMessage> findByUserIdOrderByCreatedAtAsc(UUID userId);
}
