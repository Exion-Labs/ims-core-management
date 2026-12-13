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

    boolean existsByTenantIdAndRecipientUserIdAndDedupeKeyAndReadAtIsNull(
            UUID tenantId, UUID recipientUserId, String dedupeKey);

    @Modifying
    @Query("DELETE FROM Notification n WHERE n.readAt IS NOT NULL AND n.createdAt < :cutoff")
    int deleteReadOlderThan(@Param("cutoff") Instant cutoff);

    @Modifying
    @Query("DELETE FROM Notification n WHERE n.readAt IS NULL AND n.createdAt < :cutoff")
    int deleteUnreadOlderThan(@Param("cutoff") Instant cutoff);
}
