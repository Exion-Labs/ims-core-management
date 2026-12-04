package com.ims.collaboration.application;

import com.ims.config.security.SseTicketTenantLookup;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Memory-bounded SSE hub for per-user notifications.
 * Designed for 1 GB RAM (-Xmx384m) VPS deployments:
 * - Max 3 concurrent streams per (tenantId, userId)
 * - Global cap of 200 concurrent streams
 * - 5-minute emitter timeout + single shared 25s heartbeat sweep
 * - Bounded 60s single-use ticket store
 */
@Service
public class NotificationSseHub implements SseTicketTenantLookup {

    public static final int MAX_STREAMS_PER_USER = 3;
    public static final int MAX_GLOBAL_STREAMS = 200;
    public static final int MAX_PENDING_TICKETS = 500;
    public static final long EMITTER_TIMEOUT_MS = 5 * 60 * 1000L;
    public static final long TICKET_TTL_SECONDS = 60L;

    public record NotificationPayload(
            UUID id,
            String type,
            String severity,
            String title,
            String message,
            String entityType,
            UUID entityId,
            String actionUrl,
            Instant readAt,
            Instant createdAt
    ) {}

    private record TicketInfo(UUID tenantId, UUID userId, Instant expiresAt) {}
    private record UserKey(UUID tenantId, UUID userId) {}

    private final Map<String, TicketInfo> tickets = new ConcurrentHashMap<>();
    private final Map<UserKey, Deque<SseEmitter>> emittersByUser = new ConcurrentHashMap<>();
    private final AtomicInteger activeStreams = new AtomicInteger(0);

    public String issueTicket(UUID tenantId, UUID userId) {
        if (tenantId == null || userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User authentication required");
        }
        if (tickets.size() >= MAX_PENDING_TICKETS) {
            purgeExpiredTickets();
            if (tickets.size() >= MAX_PENDING_TICKETS) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many pending SSE tickets");
            }
        }
        String ticket = UUID.randomUUID().toString();
        tickets.put(ticket, new TicketInfo(tenantId, userId, Instant.now().plusSeconds(TICKET_TTL_SECONDS)));
        return ticket;
    }

    @Override
    public boolean supportsUri(String requestUri) {
        return "/api/v1/notifications/stream".equals(requestUri);
    }

    @Override
    public Optional<UUID> peekTenantIdForTicket(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        TicketInfo info = tickets.get(ticket);
        if (info == null || info.expiresAt().isBefore(Instant.now())) {
            return Optional.empty();
        }
        return Optional.of(info.tenantId());
    }

    public SseEmitter connectWithTicket(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing SSE ticket");
        }
        TicketInfo info = tickets.remove(ticket);
        if (info == null || info.expiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired SSE ticket");
        }
        if (activeStreams.get() >= MAX_GLOBAL_STREAMS) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Notification stream capacity reached");
        }

        UserKey key = new UserKey(info.tenantId(), info.userId());
        Deque<SseEmitter> userQueue = emittersByUser.computeIfAbsent(key, k -> new ConcurrentLinkedDeque<>());

        // Enforce per-user cap by closing the oldest stream if > MAX_STREAMS_PER_USER
        while (userQueue.size() >= MAX_STREAMS_PER_USER) {
            SseEmitter oldest = userQueue.pollFirst();
            if (oldest != null) {
                activeStreams.decrementAndGet();
                try {
                    oldest.complete();
                } catch (Exception ignored) {}
            }
        }

        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        userQueue.addLast(emitter);
        activeStreams.incrementAndGet();

        emitter.onCompletion(() -> removeEmitter(key, emitter));
        emitter.onTimeout(() -> removeEmitter(key, emitter));
        emitter.onError(ex -> removeEmitter(key, emitter));

        try {
            emitter.send(SseEmitter.event()
                    .name("connected")
                    .data(Map.of("timestamp", Instant.now().toString())));
        } catch (IOException ex) {
            removeEmitter(key, emitter);
        }
        return emitter;
    }

    public void pushToUser(UUID tenantId, UUID userId, NotificationPayload payload) {
        if (tenantId == null || userId == null || payload == null) {
            return;
        }
        UserKey key = new UserKey(tenantId, userId);
        Deque<SseEmitter> userQueue = emittersByUser.get(key);
        if (userQueue == null || userQueue.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : userQueue) {
            try {
                emitter.send(SseEmitter.event()
                        .id(payload.id().toString())
                        .name("notification")
                        .data(payload));
            } catch (Exception ex) {
                removeEmitter(key, emitter);
            }
        }
    }

    @Scheduled(fixedDelay = 25_000L)
    public void sendHeartbeatsAndSweepTickets() {
        purgeExpiredTickets();
        for (Map.Entry<UserKey, Deque<SseEmitter>> entry : emittersByUser.entrySet()) {
            UserKey key = entry.getKey();
            Deque<SseEmitter> queue = entry.getValue();
            for (SseEmitter emitter : queue) {
                try {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                } catch (Exception ex) {
                    removeEmitter(key, emitter);
                }
            }
        }
    }

    public int getActiveStreamCount() {
        return activeStreams.get();
    }

    private void purgeExpiredTickets() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
    }

    private void removeEmitter(UserKey key, SseEmitter emitter) {
        Deque<SseEmitter> queue = emittersByUser.get(key);
        if (queue != null && queue.remove(emitter)) {
            activeStreams.decrementAndGet();
            if (queue.isEmpty()) {
                emittersByUser.remove(key, queue);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        for (Deque<SseEmitter> queue : emittersByUser.values()) {
            for (SseEmitter emitter : queue) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {}
            }
        }
        emittersByUser.clear();
        activeStreams.set(0);
        tickets.clear();
    }
}
