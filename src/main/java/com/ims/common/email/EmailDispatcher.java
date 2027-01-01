package com.ims.common.email;

import com.ims.common.maintenance.PausedDuringMaintenance;
import com.ims.common.audit.AuditContext;
import com.ims.common.email.EmailOutboxMessage.Status;
import com.ims.config.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Sends queued emails. Rows are claimed in a short transaction by moving next_attempt_at forward (a lease),
 * and SMTP is called outside any transaction. If the process stops mid-send, the row is retried after the lease.
 */
@Component
public class EmailDispatcher {

    private static final Logger log = LoggerFactory.getLogger(EmailDispatcher.class);
    private static final int BATCH_SIZE = 10;
    private static final Duration LEASE = Duration.ofMinutes(10);
    /** Delay after each failed attempt. A failure after the last delay is final. */
    private static final List<Duration> RETRY_DELAYS = List.of(
            Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofMinutes(30));
    static final int MAX_ATTEMPTS = RETRY_DELAYS.size() + 1;

    private final EmailOutboxRepository repository;
    private final List<EmailComposer> composers;
    private final EmailSender sender;
    private final TransactionTemplate transactionTemplate;
    private final boolean dispatchEnabled;

    public EmailDispatcher(
            EmailOutboxRepository repository,
            List<EmailComposer> composers,
            EmailSender sender,
            TransactionTemplate transactionTemplate,
            @Value("${ims.mail.dispatch-enabled:true}") boolean dispatchEnabled
    ) {
        this.repository = repository;
        this.composers = composers;
        this.sender = sender;
        this.transactionTemplate = transactionTemplate;
        this.dispatchEnabled = dispatchEnabled;
    }

    @Scheduled(fixedDelayString = "${ims.mail.poll-interval-ms:2000}")
    @PausedDuringMaintenance
    public void poll() {
        if (dispatchEnabled) {
            dispatchBatch();
        }
    }

    public int dispatchBatch() {
        List<EmailOutboxMessage> claimed = transactionTemplate.execute(status -> {
            Instant now = Instant.now();
            List<EmailOutboxMessage> due = repository.findDueForUpdate(now, PageRequest.of(0, BATCH_SIZE));
            for (EmailOutboxMessage message : due) {
                message.setAttempts(message.getAttempts() + 1);
                message.setNextAttemptAt(now.plus(LEASE));
            }
            return due;
        });
        if (claimed == null) {
            return 0;
        }
        for (EmailOutboxMessage message : claimed) {
            dispatch(message);
        }
        return claimed.size();
    }

    private void dispatch(EmailOutboxMessage message) {
        try {
            Optional<EmailMessage> email = compose(message);
            if (email.isEmpty()) {
                finish(message.getId(), Status.SKIPPED, null);
                return;
            }
            sender.send(email.get());
            finish(message.getId(), Status.SENT, null);
        } catch (Exception ex) {
            handleFailure(message, ex);
        }
    }

    private Optional<EmailMessage> compose(EmailOutboxMessage message) {
        EmailComposer composer = composers.stream()
                .filter(c -> c.supports(message.getTemplate()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No composer for template " + message.getTemplate()));
        return TenantContext.callUncheckedAs(message.getTenantId(), () ->
                AuditContext.callWith(
                        AuditContext.Snapshot.systemJob("EmailDispatcher", message.getId().toString()),
                        () -> transactionTemplate.execute(status -> {
                            boolean stillPending = repository.findByIdForUpdate(message.getId())
                                    .filter(m -> m.getStatus() == Status.PENDING)
                                    .isPresent();
                            return stillPending
                                    ? composer.compose(message.getTemplate(), message.getTenantId(), message.getUserId())
                                    : Optional.<EmailMessage>empty();
                        })
                ));
    }

    private void handleFailure(EmailOutboxMessage message, Exception ex) {
        String error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
        if (message.getAttempts() >= MAX_ATTEMPTS) {
            log.error("Email {} (template={}, tenant={}) failed permanently after {} attempts: {}",
                    message.getId(), message.getTemplate(), message.getTenantId(), message.getAttempts(), error);
            finish(message.getId(), Status.FAILED, error);
            return;
        }
        Duration delay = RETRY_DELAYS.get(message.getAttempts() - 1);
        log.warn("Email {} (template={}, tenant={}) failed attempt {}/{}, retrying in {}: {}",
                message.getId(), message.getTemplate(), message.getTenantId(),
                message.getAttempts(), MAX_ATTEMPTS, delay, error);
        updateIfPending(message.getId(), m -> {
            m.setLastError(error);
            m.setNextAttemptAt(Instant.now().plus(delay));
        });
    }

    private void finish(UUID id, Status status, String error) {
        updateIfPending(id, m -> {
            m.setStatus(status);
            m.setLastError(error);
            if (status == Status.SENT) {
                m.setSentAt(Instant.now());
            }
        });
    }

    private void updateIfPending(UUID id, java.util.function.Consumer<EmailOutboxMessage> change) {
        transactionTemplate.executeWithoutResult(status -> repository.findByIdForUpdate(id)
                .filter(m -> m.getStatus() == Status.PENDING)
                .ifPresent(change));
    }
}
