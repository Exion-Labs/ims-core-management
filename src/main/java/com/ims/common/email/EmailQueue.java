package com.ims.common.email;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Queues an email in the caller's transaction, so it is sent only if the business change commits.
 */
@Component
public class EmailQueue {

    private final EmailOutboxRepository repository;

    public EmailQueue(EmailOutboxRepository repository) {
        this.repository = repository;
    }

    /**
     * An older unsent email of the same kind is replaced. Otherwise a late retry of it would create a new
     * token and break the link in the newer email.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(EmailTemplate template, UUID tenantId, UUID userId) {
        repository.supersedePending(userId, template);
        repository.save(new EmailOutboxMessage(tenantId, userId, template));
    }
}
