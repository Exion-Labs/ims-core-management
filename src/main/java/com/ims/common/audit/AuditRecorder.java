package com.ims.common.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.config.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.util.UUID;

/**
 * Rigid, transactional audit recorder for tenant-scoped audit_event rows.
 * Normal business writes MUST join an active transaction (MANDATORY).
 * Auth failures and read-only exports use REQUIRES_NEW helpers.
 */
@Service
public class AuditRecorder {

    private static final Logger log = LoggerFactory.getLogger(AuditRecorder.class);

    private final AuditEventRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate requiresNewTx;

    public AuditRecorder(
            AuditEventRepository repository,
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
    public Optional<AuditEvent> record(AuditEntry entry) {
        TenantContext.require();
        return persistEntry(entry);
    }

    public Optional<AuditEvent> recordInNewTransactionForTenant(UUID tenantId, AuditEntry entry) {
        return TenantContext.callUncheckedAs(tenantId, () ->
                requiresNewTx.execute(status -> persistEntry(entry))
        );
    }

    public Optional<AuditEvent> recordInCurrentTenantNewTx(AuditEntry entry) {
        UUID tenantId = TenantContext.require();
        return recordInNewTransactionForTenant(tenantId, entry);
    }

    private Optional<AuditEvent> persistEntry(AuditEntry entry) {
        AuditContext.Snapshot ctx = AuditContext.capture();
        if (ctx.actorType() == ActorType.DEFAULT) {
            log.warn("AuditRecorder invoked without bound AuditContext for {}:{} ({}); recording as DEFAULT/Unknown",
                    entry.entityType(), entry.entityLabel(), entry.action());
        }

        if (entry.eventKey() != null && repository.existsByEventKey(entry.eventKey())) {
            return Optional.empty();
        }

        JsonNode beforeNode = entry.before() != null ? objectMapper.valueToTree(entry.before()) : null;
        JsonNode afterNode = entry.after() != null ? objectMapper.valueToTree(entry.after()) : null;
        List<JsonChanges.FieldDiff> diffs = JsonChanges.diff(beforeNode, afterNode);

        // No-op suppression: an EDIT with identical before & after snapshots emits zero audit rows.
        if (entry.action() == AuditAction.EDIT && beforeNode != null && afterNode != null && diffs.isEmpty()) {
            return Optional.empty();
        }

        Map<String, Object> beforeMap = JsonChanges.toMapOrNull(objectMapper, beforeNode);
        Map<String, Object> afterMap = JsonChanges.toMapOrNull(objectMapper, afterNode);

        AuditEvent event = AuditEvent.create(
                entry,
                ctx,
                Instant.now(clock),
                beforeMap,
                afterMap,
                diffs
        );
        return Optional.of(repository.save(event));
    }
}
