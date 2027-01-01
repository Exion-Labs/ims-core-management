package com.ims.collaboration.application;

import com.ims.common.maintenance.PausedDuringMaintenance;
import com.ims.collaboration.application.NotificationSseHub.NotificationPayload;
import com.ims.collaboration.domain.model.Notification;
import com.ims.collaboration.infrastructure.persistence.NotificationRepository;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantReadPort;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 25;

    public record NotificationPage(
            List<NotificationPayload> items,
            String nextCursor,
            boolean hasMore,
            long unreadCount
    ) {}

    private final NotificationRepository notificationRepository;
    private final NotificationSseHub sseHub;
    private final TenantReadPort tenantReadPort;
    private final TransactionTemplate insertTx;
    private final TransactionTemplate cleanupTx;

    public NotificationService(
            NotificationRepository notificationRepository,
            NotificationSseHub sseHub,
            TenantReadPort tenantReadPort,
            PlatformTransactionManager transactionManager
    ) {
        this.notificationRepository = notificationRepository;
        this.sseHub = sseHub;
        this.tenantReadPort = tenantReadPort;
        // Own transaction per insert so a dedupe-index race only rolls back that one row.
        this.insertTx = new TransactionTemplate(transactionManager);
        this.insertTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.cleanupTx = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public NotificationPage listForUser(UUID userId, boolean unreadOnly, Integer limit, String cursor) {
        UUID tenantId = TenantContext.require();
        int size = clampLimit(limit);
        PageRequest pageable = PageRequest.of(0, size + 1);

        List<Notification> rows;
        if (cursor != null && !cursor.isBlank()) {
            CursorParts parts = decodeCursor(cursor);
            rows = unreadOnly
                    ? notificationRepository.findRecentUnreadAfterCursor(tenantId, userId, parts.createdAt(), parts.id(), pageable)
                    : notificationRepository.findRecentAllAfterCursor(tenantId, userId, parts.createdAt(), parts.id(), pageable);
        } else {
            rows = unreadOnly
                    ? notificationRepository.findRecentUnread(tenantId, userId, pageable)
                    : notificationRepository.findRecentAll(tenantId, userId, pageable);
        }

        boolean hasMore = rows.size() > size;
        List<Notification> pageRows = hasMore ? rows.subList(0, size) : rows;
        String nextCursor = hasMore && !pageRows.isEmpty()
                ? encodeCursor(pageRows.getLast().getCreatedAt(), pageRows.getLast().getId())
                : null;

        long unreadCount = notificationRepository.countByTenantIdAndRecipientUserIdAndReadAtIsNull(tenantId, userId);
        List<NotificationPayload> items = pageRows.stream().map(this::toPayload).toList();
        return new NotificationPage(items, nextCursor, hasMore, unreadCount);
    }

    @Transactional(readOnly = true)
    public long getUnreadCount(UUID userId) {
        UUID tenantId = TenantContext.require();
        return notificationRepository.countByTenantIdAndRecipientUserIdAndReadAtIsNull(tenantId, userId);
    }

    @Transactional
    public void markRead(UUID notificationId, UUID userId) {
        UUID tenantId = TenantContext.require();
        int updated = notificationRepository.markRead(notificationId, tenantId, userId, Instant.now());
        if (updated == 0) {
            Notification existing = notificationRepository.findById(notificationId).orElse(null);
            if (existing == null || !tenantId.equals(existing.getTenantId()) || !userId.equals(existing.getRecipientUserId())) {
                throw new ResourceNotFoundException("Notification not found");
            }
        }
    }

    @Transactional
    public int markAllRead(UUID userId) {
        UUID tenantId = TenantContext.require();
        return notificationRepository.markAllRead(tenantId, userId, Instant.now());
    }

    /**
     * Inserts one notification per recipient (idempotently: skipped when an unread notification with the same dedupeKey exists)
     * and pushes each newly inserted notification to active SSE streams after transaction commit.
     */
    @Transactional
    public void notifyUsers(
            UUID tenantId,
            Collection<UUID> recipientUserIds,
            String type,
            Notification.Severity severity,
            String title,
            String message,
            String entityType,
            UUID entityId,
            String actionUrl,
            String dedupeKey
    ) {
        if (tenantId == null || recipientUserIds == null || recipientUserIds.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        String sev = severity.name();

        for (UUID userId : recipientUserIds) {
            if (dedupeKey != null
                    && notificationRepository.existsByTenantIdAndRecipientUserIdAndDedupeKeyAndReadAtIsNull(
                            tenantId, userId, dedupeKey)) {
                continue;
            }
            Notification n = new Notification();
            n.setTenantId(tenantId);
            n.setRecipientUserId(userId);
            n.setType(type);
            n.setSeverity(sev);
            n.setTitle(title);
            n.setMessage(message);
            n.setEntityType(entityType);
            n.setEntityId(entityId);
            n.setActionUrl(actionUrl);
            n.setDedupeKey(dedupeKey);
            n.setCreatedAt(now);
            try {
                insertTx.executeWithoutResult(status -> notificationRepository.saveAndFlush(n));
            } catch (DataIntegrityViolationException duplicate) {
                // Lost a race against the unique (tenant, user, dedupe_key) index for unread rows.
                continue;
            }
            publishAfterCommit(tenantId, userId, new NotificationPayload(
                    n.getId(), type, sev, title, message, entityType, entityId, actionUrl, null, now
            ));
        }
    }

    @Scheduled(cron = "${ims.notifications.cleanup-cron:0 30 3 * * *}")
    @PausedDuringMaintenance
    public void cleanupExpiredNotifications() {
        Instant now = Instant.now();
        Instant readCutoff = now.minus(Duration.ofDays(30));
        Instant unreadCutoff = now.minus(Duration.ofDays(90));
        int deletedRead = 0;
        int deletedUnread = 0;
        for (TenantReadPort.TenantSummary tenant : tenantReadPort.findAll()) {
            int[] counts = TenantContext.callUncheckedAs(tenant.id(), () -> cleanupTx.execute(status -> new int[]{
                    notificationRepository.deleteReadOlderThan(readCutoff),
                    notificationRepository.deleteUnreadOlderThan(unreadCutoff)
            }));
            if (counts != null) {
                deletedRead += counts[0];
                deletedUnread += counts[1];
            }
        }
        if (deletedRead > 0 || deletedUnread > 0) {
            log.info("Notification retention cleanup removed {} read and {} stale unread rows", deletedRead, deletedUnread);
        }
    }

    private void publishAfterCommit(UUID tenantId, UUID userId, NotificationPayload payload) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sseHub.pushToUser(tenantId, userId, payload);
                }
            });
        } else {
            sseHub.pushToUser(tenantId, userId, payload);
        }
    }

    private NotificationPayload toPayload(Notification n) {
        return new NotificationPayload(
                n.getId(),
                n.getType(),
                n.getSeverity(),
                n.getTitle(),
                n.getMessage(),
                n.getEntityType(),
                n.getEntityId(),
                n.getActionUrl(),
                n.getReadAt(),
                n.getCreatedAt()
        );
    }

    private int clampLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_LIMIT;
        }
        return Math.max(1, Math.min(MAX_LIMIT, limit));
    }

    private record CursorParts(Instant createdAt, UUID id) {}

    private String encodeCursor(Instant createdAt, UUID id) {
        String raw = createdAt.toString() + "|" + id.toString();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private CursorParts decodeCursor(String cursor) {
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int idx = decoded.indexOf('|');
            if (idx <= 0 || idx >= decoded.length() - 1) {
                throw new IllegalArgumentException("Malformed cursor");
            }
            Instant createdAt = Instant.parse(decoded.substring(0, idx));
            UUID id = UUID.fromString(decoded.substring(idx + 1));
            return new CursorParts(createdAt, id);
        } catch (Exception ex) {
            throw new BusinessRuleException("INVALID_CURSOR", "Invalid notification pagination cursor");
        }
    }
}
