package com.ims.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.audit.AuditTrailQueryService.CursorPage;
import com.ims.common.audit.JsonChanges;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class PlatformAuditQueryService {

    public record PlatformAuditQueryRequest(
            String cursor,
            Integer size,
            String action,
            String outcome,
            String actorType,
            String targetType,
            UUID targetId,
            Instant from,
            Instant to,
            String search
    ) {}

    public record PlatformAuditEntryDto(
            UUID id,
            Long auditSeq,
            Instant occurredAt,
            String actorType,
            UUID platformUserId,
            String actorEmail,
            String action,
            String outcome,
            String targetType,
            UUID targetId,
            String targetLabel,
            String reason,
            List<String> changedFields
    ) {}

    public record PlatformAuditEntryDetailDto(
            UUID id,
            Long auditSeq,
            Instant occurredAt,
            String actorType,
            UUID platformUserId,
            String actorEmail,
            String action,
            String outcome,
            String targetType,
            UUID targetId,
            String targetLabel,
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
    private static final Set<String> ALLOWED_OUTCOMES = Set.of("SUCCESS", "REJECTED", "FAILED");

    private final PlatformAuditLogRepository repository;
    private final ObjectMapper objectMapper;

    public PlatformAuditQueryService(PlatformAuditLogRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public CursorPage<PlatformAuditEntryDto> query(PlatformAuditQueryRequest req) {
        PlatformAuditQueryRequest safeReq = req != null ? req : new PlatformAuditQueryRequest(null, null, null, null, null, null, null, null, null, null);
        int pageSize = normalizeSize(safeReq.size());
        if (safeReq.outcome() != null && !safeReq.outcome().isBlank()) {
            String upper = safeReq.outcome().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_OUTCOMES.contains(upper)) {
                throw new ValidationException("INVALID_AUDIT_FILTER", "Invalid outcome: '" + safeReq.outcome() + "'");
            }
        }
        if (safeReq.from() != null && safeReq.to() != null && safeReq.from().isAfter(safeReq.to())) {
            throw new ValidationException("INVALID_AUDIT_FILTER", "'from' must be before or equal to 'to'");
        }
        DecodedCursor cursor = decodeCursor(safeReq.cursor());

        Specification<PlatformAuditLog> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (safeReq.action() != null && !safeReq.action().isBlank()) {
                predicates.add(cb.equal(root.get("action"), safeReq.action().trim().toUpperCase(Locale.ROOT)));
            }
            if (safeReq.outcome() != null && !safeReq.outcome().isBlank()) {
                predicates.add(cb.equal(root.get("outcome"), safeReq.outcome().trim().toUpperCase(Locale.ROOT)));
            }
            if (safeReq.actorType() != null && !safeReq.actorType().isBlank()) {
                predicates.add(cb.equal(root.get("actorType"), safeReq.actorType().trim().toUpperCase(Locale.ROOT)));
            }
            if (safeReq.targetType() != null && !safeReq.targetType().isBlank()) {
                predicates.add(cb.equal(root.get("targetType"), safeReq.targetType().trim()));
            }
            if (safeReq.targetId() != null) {
                predicates.add(cb.equal(root.get("targetId"), safeReq.targetId()));
            }
            if (safeReq.from() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), safeReq.from()));
            }
            if (safeReq.to() != null) {
                predicates.add(cb.lessThan(root.get("occurredAt"), safeReq.to()));
            }
            if (safeReq.search() != null && !safeReq.search().isBlank()) {
                String pat = "%" + safeReq.search().trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(cb.coalesce(root.get("targetLabel"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("actorEmail"), "")), pat)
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

        Page<PlatformAuditLog> page = repository.findAll(
                spec,
                PageRequest.of(0, pageSize + 1, Sort.by(Sort.Direction.DESC, "occurredAt", "auditSeq"))
        );
        List<PlatformAuditLog> raw = page.getContent();
        boolean hasMore = raw.size() > pageSize;
        List<PlatformAuditLog> slice = hasMore ? raw.subList(0, pageSize) : raw;

        List<PlatformAuditEntryDto> items = slice.stream().map(this::toDto).toList();
        String nextCursor = hasMore && !slice.isEmpty()
                ? encodeCursor(slice.getLast().getOccurredAt(), slice.getLast().getAuditSeq())
                : null;
        return new CursorPage<>(items, nextCursor, hasMore, pageSize);
    }

    @Transactional(readOnly = true)
    public PlatformAuditEntryDetailDto getDetail(UUID id) {
        PlatformAuditLog log = repository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Platform audit log not found: " + id));
        List<JsonChanges.FieldDiff> diffs = log.getChanges() != null ? log.getChanges() : List.of();
        List<String> changedFields = diffs.stream().map(JsonChanges.FieldDiff::field).toList();
        JsonNode beforeNode = log.getBeforeState() != null ? objectMapper.valueToTree(log.getBeforeState()) : null;
        JsonNode afterNode = log.getAfterState() != null ? objectMapper.valueToTree(log.getAfterState()) : null;
        List<JsonChanges.AuditPropertyDto> properties = JsonChanges.flattenProperties(beforeNode, afterNode, Set.copyOf(changedFields));

        return new PlatformAuditEntryDetailDto(
                log.getId(), log.getAuditSeq(), log.getOccurredAt(), log.getActorType(),
                log.getPlatformUserId(), log.getActorEmail(), log.getAction(), log.getOutcome(),
                log.getTargetType(), log.getTargetId(), log.getTargetLabel(), log.getReason(),
                changedFields, properties, diffs, log.getDetails() != null ? log.getDetails() : Map.of(),
                log.getRequestId(), log.getIp(), log.getUserAgent()
        );
    }

    private PlatformAuditEntryDto toDto(PlatformAuditLog l) {
        List<String> changedFields = l.getChanges() != null
                ? l.getChanges().stream().map(JsonChanges.FieldDiff::field).toList()
                : List.of();
        return new PlatformAuditEntryDto(
                l.getId(), l.getAuditSeq(), l.getOccurredAt(), l.getActorType(),
                l.getPlatformUserId(), l.getActorEmail(), l.getAction(), l.getOutcome(),
                l.getTargetType(), l.getTargetId(), l.getTargetLabel(), l.getReason(), changedFields
        );
    }

    private int normalizeSize(Integer size) {
        if (size == null) return DEFAULT_PAGE_SIZE;
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ValidationException("INVALID_AUDIT_FILTER", "size must be between 1 and " + MAX_PAGE_SIZE);
        }
        return size;
    }

    private DecodedCursor decodeCursor(String rawCursor) {
        if (rawCursor == null || rawCursor.isBlank()) return null;
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(rawCursor.trim()), StandardCharsets.UTF_8);
            int sep = decoded.indexOf('|');
            if (sep <= 0 || sep >= decoded.length() - 1) throw new IllegalArgumentException();
            return new DecodedCursor(Instant.parse(decoded.substring(0, sep)), Long.parseLong(decoded.substring(sep + 1)));
        } catch (Exception ex) {
            throw new ValidationException("INVALID_AUDIT_CURSOR", "Invalid pagination cursor");
        }
    }

    private String encodeCursor(Instant occurredAt, Long auditSeq) {
        String raw = occurredAt.toString() + "|" + (auditSeq != null ? auditSeq : 0L);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
}
