package com.ims.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.audit.AuditContext;
import com.ims.common.audit.JsonChanges;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class PlatformAuditRecorder {

    private final PlatformAuditLogRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate requiresNewTx;

    public PlatformAuditRecorder(
            PlatformAuditLogRepository repository,
            ObjectMapper objectMapper,
            ObjectProvider<Clock> clockProvider,
            PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PlatformAuditLog> record(PlatformAuditEntry entry) {
        return persist(entry);
    }

    public Optional<PlatformAuditLog> recordInNewTransaction(PlatformAuditEntry entry) {
        return requiresNewTx.execute(status -> persist(entry));
    }

    private Optional<PlatformAuditLog> persist(PlatformAuditEntry entry) {
        if (entry.eventKey() != null && repository.existsByEventKey(entry.eventKey())) {
            return Optional.empty();
        }
        AuditContext.Snapshot ctx = AuditContext.capture();
        JsonNode beforeNode = entry.before() != null ? objectMapper.valueToTree(entry.before()) : null;
        JsonNode afterNode = entry.after() != null ? objectMapper.valueToTree(entry.after()) : null;
        List<JsonChanges.FieldDiff> diffs = JsonChanges.diff(beforeNode, afterNode);

        Map<String, Object> beforeMap = JsonChanges.toMapOrNull(objectMapper, beforeNode);
        Map<String, Object> afterMap = JsonChanges.toMapOrNull(objectMapper, afterNode);

        PlatformAuditLog log = PlatformAuditLog.create(
                entry, ctx, Instant.now(clock), beforeMap, afterMap, diffs
        );
        return Optional.of(repository.save(log));
    }
}
