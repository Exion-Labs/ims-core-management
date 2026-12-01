package com.ims.common.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.collaboration.spi.TabularExportPort;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class AuditTrailQueryService {

    public record CursorPage<T>(
            List<T> content,
            String nextCursor,
            boolean hasMore,
            int size
    ) {}

    public record AuditQueryRequest(
            String cursor,
            Integer size,
            String category,
            String entityType,
            UUID entityId,
            String action,
            String outcome,
            String actorType,
            UUID actorId,
            String correlationId,
            Instant from,
            Instant to,
            String search
    ) {}

    public record AuditEntryDto(
            UUID id,
            Long auditSeq,
            Instant occurredAt,
            String category,
            String entityType,
            UUID entityId,
            String instanceId,
            String action,
            String outcome,
            String actorType,
            UUID actorId,
            String actorName,
            String source,
            UUID supportSessionId,
            String correlationId,
            String reason,
            List<String> changedFields
    ) {}

    public record AuditEntryDetailDto(
            UUID id,
            Long auditSeq,
            Instant occurredAt,
            String category,
            String entityType,
            UUID entityId,
            String instanceId,
            String action,
            String outcome,
            String actorType,
            UUID actorId,
            String actorName,
            String source,
            UUID supportSessionId,
            String correlationId,
            String reason,
            List<String> changedFields,
            List<JsonChanges.AuditPropertyDto> properties,
            List<JsonChanges.FieldDiff> changes,
            Map<String, Object> details,
            String requestId,
            String ip,
            String userAgent
    ) {}

    private record DecodedCursor(Instant occurredAt, long auditSeq) {}

    private static final int DEFAULT_PAGE_SIZE = 25;
    private static final int MAX_PAGE_SIZE = 100;

    private final AuditEventRepository repository;
    private final ObjectMapper objectMapper;
    private final TabularExportPort tabularExportPort;
    private final AuditRecorder auditRecorder;

    public AuditTrailQueryService(
            AuditEventRepository repository,
            ObjectMapper objectMapper,
            TabularExportPort tabularExportPort,
            AuditRecorder auditRecorder
    ) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.tabularExportPort = tabularExportPort;
        this.auditRecorder = auditRecorder;
    }

    @Transactional(readOnly = true)
    public CursorPage<AuditEntryDto> query(AuditQueryRequest req) {
        AuditQueryRequest safeReq = req != null ? req : new AuditQueryRequest(null, null, null, null, null, null, null, null, null, null, null, null, null);
        int pageSize = normalizeSize(safeReq.size());
        validateFilters(safeReq);
        DecodedCursor cursor = decodeCursor(safeReq.cursor());

        Specification<AuditEvent> spec = buildSpec(safeReq, cursor);
        PageRequest pageable = PageRequest.of(
                0,
                pageSize + 1,
                Sort.by(Sort.Direction.DESC, "occurredAt", "auditSeq")
        );
        Page<AuditEvent> page = repository.findAll(spec, pageable);
        List<AuditEvent> raw = page.getContent();
        boolean hasMore = raw.size() > pageSize;
        List<AuditEvent> slice = hasMore ? raw.subList(0, pageSize) : raw;

        List<AuditEntryDto> items = slice.stream().map(this::toSummaryDto).toList();
        String nextCursor = hasMore && !slice.isEmpty()
                ? encodeCursor(slice.getLast().getOccurredAt(), slice.getLast().getAuditSeq())
                : null;
        return new CursorPage<>(items, nextCursor, hasMore, pageSize);
    }

    @Transactional(readOnly = true)
    public AuditEntryDetailDto getDetail(UUID id) {
        AuditEvent event = repository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Audit event not found: " + id));
        return toDetailDto(event);
    }

    @Transactional(readOnly = true)
    public byte[] exportCsv(AuditQueryRequest req) {
        AuditQueryRequest safeReq = req != null ? req : new AuditQueryRequest(null, null, null, null, null, null, null, null, null, null, null, null, null);
        validateFilters(safeReq);

        List<String> headers = List.of(
                "Occurred At", "Category", "Entity Type", "Instance", "Action", "Outcome",
                "Actor Type", "Actor", "Source", "Correlation ID", "Reason", "Changed Fields"
        );
        List<List<String>> rows = new ArrayList<>();
        final int batchSize = 500;
        final int maxExportRows = 50_000;
        DecodedCursor cursor = null;

        while (rows.size() < maxExportRows) {
            Specification<AuditEvent> spec = buildSpec(safeReq, cursor);
            Page<AuditEvent> slice = repository.findAll(
                    spec,
                    PageRequest.of(0, batchSize, Sort.by(Sort.Direction.DESC, "occurredAt", "auditSeq"))
            );
            List<AuditEvent> content = slice.getContent();
            if (content.isEmpty()) {
                break;
            }
            for (AuditEvent e : content) {
                String changed = e.getChanges() != null
                        ? e.getChanges().stream().map(JsonChanges.FieldDiff::field).collect(Collectors.joining(", "))
                        : "";
                rows.add(List.of(
                        e.getOccurredAt() != null ? e.getOccurredAt().toString() : "",
                        e.getCategory() != null ? e.getCategory() : "",
                        e.getEntityType() != null ? e.getEntityType() : "",
                        e.getEntityLabel() != null ? e.getEntityLabel() : (e.getEntityId() != null ? e.getEntityId().toString() : ""),
                        e.getAction() != null ? e.getAction() : "",
                        e.getOutcome() != null ? e.getOutcome() : "",
                        e.getActorType() != null ? e.getActorType() : "",
                        displayActorName(e),
                        e.getSource() != null ? e.getSource() : "",
                        e.getCorrelationId() != null ? e.getCorrelationId() : "",
                        e.getReason() != null ? e.getReason() : "",
                        changed
                ));
                if (rows.size() >= maxExportRows) {
                    break;
                }
            }
            if (content.size() < batchSize) {
                break;
            }
            AuditEvent last = content.getLast();
            cursor = new DecodedCursor(last.getOccurredAt(), last.getAuditSeq());
        }

        Map<String, Object> filters = new LinkedHashMap<>();
        if (safeReq.category() != null) filters.put("category", safeReq.category());
        if (safeReq.entityType() != null) filters.put("entityType", safeReq.entityType());
        if (safeReq.action() != null) filters.put("action", safeReq.action());
        if (safeReq.outcome() != null) filters.put("outcome", safeReq.outcome());
        if (safeReq.search() != null) filters.put("search", safeReq.search());

        auditRecorder.recordInCurrentTenantNewTx(
                CollaborationAuditEntry.dataExported("AUDIT_EVENT", "CSV", rows.size(), filters)
        );
        return tabularExportPort.exportCsv(headers, rows, "AuditEvent");
    }

    private Specification<AuditEvent> buildSpec(AuditQueryRequest req, DecodedCursor cursor) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (req.category() != null && !req.category().isBlank()) {
                predicates.add(cb.equal(root.get("category"), req.category().trim().toUpperCase(Locale.ROOT)));
            }
            if (req.entityType() != null && !req.entityType().isBlank()) {
                predicates.add(cb.equal(root.get("entityType"), req.entityType().trim().toUpperCase(Locale.ROOT)));
            }
            if (req.entityId() != null) {
                predicates.add(cb.equal(root.get("entityId"), req.entityId()));
            }
            if (req.action() != null && !req.action().isBlank()) {
                predicates.add(cb.equal(root.get("action"), req.action().trim().toUpperCase(Locale.ROOT)));
            }
            if (req.outcome() != null && !req.outcome().isBlank()) {
                predicates.add(cb.equal(root.get("outcome"), req.outcome().trim().toUpperCase(Locale.ROOT)));
            }
            if (req.actorType() != null && !req.actorType().isBlank()) {
                predicates.add(cb.equal(root.get("actorType"), req.actorType().trim().toUpperCase(Locale.ROOT)));
            }
            if (req.actorId() != null) {
                predicates.add(cb.equal(root.get("actorId"), req.actorId()));
            }
            if (req.correlationId() != null && !req.correlationId().isBlank()) {
                predicates.add(cb.equal(root.get("correlationId"), req.correlationId().trim()));
            }
            if (req.from() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), req.from()));
            }
            if (req.to() != null) {
                predicates.add(cb.lessThan(root.get("occurredAt"), req.to()));
            }
            if (req.search() != null && !req.search().isBlank()) {
                String pat = "%" + req.search().trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(cb.coalesce(root.get("entityLabel"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("actorName"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("correlationId"), "")), pat)
                ));
            }
            if (cursor != null) {
                predicates.add(cb.or(
                        cb.lessThan(root.get("occurredAt"), cursor.occurredAt()),
                        cb.and(
                                cb.equal(root.get("occurredAt"), cursor.occurredAt()),
                                cb.lessThan(root.get("auditSeq"), cursor.auditSeq())
                        )
                ));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private void validateFilters(AuditQueryRequest req) {
        if (req.category() != null && !req.category().isBlank()) {
            parseEnum(AuditCategory.class, req.category(), "category");
        }
        if (req.entityType() != null && !req.entityType().isBlank()) {
            parseEnum(AuditEntityType.class, req.entityType(), "entityType");
        }
        if (req.action() != null && !req.action().isBlank()) {
            parseEnum(AuditAction.class, req.action(), "action");
        }
        if (req.outcome() != null && !req.outcome().isBlank()) {
            parseEnum(AuditOutcome.class, req.outcome(), "outcome");
        }
        if (req.actorType() != null && !req.actorType().isBlank()) {
            parseEnum(ActorType.class, req.actorType(), "actorType");
        }
        if (req.from() != null && req.to() != null && req.from().isAfter(req.to())) {
            throw new ValidationException("INVALID_AUDIT_FILTER", "'from' must be before or equal to 'to'");
        }
    }

    private <E extends Enum<E>> void parseEnum(Class<E> enumType, String raw, String field) {
        try {
            Enum.valueOf(enumType, raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("INVALID_AUDIT_FILTER", "Invalid " + field + ": '" + raw + "'");
        }
    }

    private int normalizeSize(Integer size) {
        if (size == null) {
            return DEFAULT_PAGE_SIZE;
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ValidationException("INVALID_AUDIT_FILTER", "size must be between 1 and " + MAX_PAGE_SIZE);
        }
        return size;
    }

    private DecodedCursor decodeCursor(String rawCursor) {
        if (rawCursor == null || rawCursor.isBlank()) {
            return null;
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(rawCursor.trim()), StandardCharsets.UTF_8);
            int sep = decoded.indexOf('|');
            if (sep <= 0 || sep >= decoded.length() - 1) {
                throw new IllegalArgumentException("Malformed cursor");
            }
            Instant occurredAt = Instant.parse(decoded.substring(0, sep));
            long auditSeq = Long.parseLong(decoded.substring(sep + 1));
            return new DecodedCursor(occurredAt, auditSeq);
        } catch (Exception ex) {
            throw new ValidationException("INVALID_AUDIT_CURSOR", "Invalid pagination cursor");
        }
    }

    private String encodeCursor(Instant occurredAt, Long auditSeq) {
        String raw = occurredAt.toString() + "|" + (auditSeq != null ? auditSeq : 0L);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private AuditEntryDto toSummaryDto(AuditEvent e) {
        List<String> changedFields = e.getChanges() != null
                ? e.getChanges().stream().map(JsonChanges.FieldDiff::field).toList()
                : List.of();
        return new AuditEntryDto(
                e.getId(),
                e.getAuditSeq(),
                e.getOccurredAt(),
                e.getCategory(),
                e.getEntityType(),
                e.getEntityId(),
                e.getEntityLabel(),
                e.getAction(),
                e.getOutcome(),
                e.getActorType(),
                e.getActorId(),
                displayActorName(e),
                e.getSource(),
                e.getSupportSessionId(),
                e.getCorrelationId(),
                e.getReason(),
                changedFields
        );
    }

    private AuditEntryDetailDto toDetailDto(AuditEvent e) {
        List<JsonChanges.FieldDiff> diffs = e.getChanges() != null ? e.getChanges() : List.of();
        List<String> changedFields = diffs.stream().map(JsonChanges.FieldDiff::field).toList();
        Set<String> changedPaths = Set.copyOf(changedFields);

        JsonNode beforeNode = e.getBeforeState() != null ? objectMapper.valueToTree(e.getBeforeState()) : null;
        JsonNode afterNode = e.getAfterState() != null ? objectMapper.valueToTree(e.getAfterState()) : null;
        List<JsonChanges.AuditPropertyDto> properties = JsonChanges.flattenProperties(beforeNode, afterNode, changedPaths);

        return new AuditEntryDetailDto(
                e.getId(),
                e.getAuditSeq(),
                e.getOccurredAt(),
                e.getCategory(),
                e.getEntityType(),
                e.getEntityId(),
                e.getEntityLabel(),
                e.getAction(),
                e.getOutcome(),
                e.getActorType(),
                e.getActorId(),
                displayActorName(e),
                e.getSource(),
                e.getSupportSessionId(),
                e.getCorrelationId(),
                e.getReason(),
                changedFields,
                properties,
                diffs,
                e.getDetails() != null ? e.getDetails() : Map.of(),
                e.getRequestId(),
                e.getIp(),
                e.getUserAgent()
        );
    }

    private String displayActorName(AuditEvent e) {
        if (ActorType.SYSTEM_JOB.name().equals(e.getActorType())) {
            return e.getActorName() != null ? "System (" + e.getActorName() + ")" : "System";
        }
        if (ActorType.DEFAULT.name().equals(e.getActorType())) {
            return "Unknown";
        }
        return e.getActorName() != null ? e.getActorName() : "System";
    }
}
