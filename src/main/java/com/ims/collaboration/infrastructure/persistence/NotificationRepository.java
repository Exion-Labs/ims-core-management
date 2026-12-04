package com.ims.collaboration.infrastructure.persistence;

import com.ims.collaboration.domain.model.Notification;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {

    @Query("""
            select n from Notification n
             where n.tenantId = :tenantId
               and n.recipientUserId = :userId
             order by n.createdAt desc, n.id desc
            """)
    List<Notification> findRecentAll(
            @Param("tenantId") UUID tenantId,
            @Param("userId") UUID userId,
            Pageable pageable
    );

    @Query("""
            select n from Notification n
             where n.tenantId = :tenantId
               and n.recipientUserId = :userId
               and (n.createdAt < :cursorCreatedAt
                    or (n.createdAt = :cursorCreatedAt and n.id < :cursorId))
             order by n.createdAt desc, n.id desc
            """)
    List<Notification> findRecentAllAfterCursor(
            @Param("tenantId") UUID tenantId,
            @Param("userId") UUID userId,
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") UUID cursorId,
            Pageable pageable
    );

    @Query("""
            select n from Notification n
             where n.tenantId = :tenantId
               and n.recipientUserId = :userId
               and n.readAt is null
             order by n.createdAt desc, n.id desc
            """)
    List<Notification> findRecentUnread(
            @Param("tenantId") UUID tenantId,
            @Param("userId") UUID userId,
            Pageable pageable
    );

    @Query("""
            select n from Notification n
             where n.tenantId = :tenantId
               and n.recipientUserId = :userId
               and n.readAt is null
               and (n.createdAt < :cursorCreatedAt
                    or (n.createdAt = :cursorCreatedAt and n.id < :cursorId))
             order by n.createdAt desc, n.id desc
            """)
    List<Notification> findRecentUnreadAfterCursor(
            @Param("tenantId") UUID tenantId,
            @Param("userId") UUID userId,
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") UUID cursorId,
            Pageable pageable
    );

    long countByTenantIdAndRecipientUserIdAndReadAtIsNull(UUID tenantId, UUID recipientUserId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Notification n
               set n.readAt = :readAt
             where n.id = :id
               and n.tenantId = :tenantId
               and n.recipientUserId = :userId
               and n.readAt is null
            """)
    int markRead(
            @Param("id") UUID id,
            @Param("tenantId") UUID tenantId,
            @Param("userId") UUID userId,
            @Param("readAt") Instant readAt
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Notification n
               set n.readAt = :readAt
             where n.tenantId = :tenantId
               and n.recipientUserId = :userId
               and n.readAt is null
            """)
    int markAllRead(
            @Param("tenantId") UUID tenantId,
            @Param("userId") UUID userId,
            @Param("readAt") Instant readAt
    );

    @Modifying
    @Query(value = """
            INSERT INTO notifications (
                id, tenant_id, recipient_user_id, type, severity, title, message,
                entity_type, entity_id, action_url, dedupe_key, read_at, created_at
            ) VALUES (
                :id, :tenantId, :recipientUserId, :type, :severity, :title, :message,
                :entityType, :entityId, :actionUrl, :dedupeKey, NULL, :createdAt
            )
            ON CONFLICT (tenant_id, recipient_user_id, dedupe_key)
                WHERE read_at IS NULL AND dedupe_key IS NOT NULL
            DO NOTHING
            """, nativeQuery = true)
    int insertDeduplicated(
            @Param("id") UUID id,
            @Param("tenantId") UUID tenantId,
            @Param("recipientUserId") UUID recipientUserId,
            @Param("type") String type,
            @Param("severity") String severity,
            @Param("title") String title,
            @Param("message") String message,
            @Param("entityType") String entityType,
            @Param("entityId") UUID entityId,
            @Param("actionUrl") String actionUrl,
            @Param("dedupeKey") String dedupeKey,
            @Param("createdAt") Instant createdAt
    );

    @Modifying
    @Query(value = "DELETE FROM notifications WHERE read_at IS NOT NULL AND created_at < :cutoff", nativeQuery = true)
    int deleteReadOlderThan(@Param("cutoff") Instant cutoff);

    @Modifying
    @Query(value = "DELETE FROM notifications WHERE read_at IS NULL AND created_at < :cutoff", nativeQuery = true)
    int deleteUnreadOlderThan(@Param("cutoff") Instant cutoff);
}
