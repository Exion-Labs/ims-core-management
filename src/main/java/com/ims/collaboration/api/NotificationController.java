package com.ims.collaboration.api;

import com.ims.collaboration.application.NotificationService;
import com.ims.collaboration.application.NotificationService.NotificationPage;
import com.ims.collaboration.application.NotificationSseHub;
import com.ims.common.idempotency.IdempotencyExempt;
import com.ims.config.security.TenantUserPrincipal;
import com.ims.config.tenant.TenantContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {

    private final NotificationService notificationService;
    private final NotificationSseHub sseHub;

    public NotificationController(
            NotificationService notificationService,
            NotificationSseHub sseHub
    ) {
        this.notificationService = notificationService;
        this.sseHub = sseHub;
    }

    @GetMapping
    public NotificationPage list(
            Authentication authentication,
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor
    ) {
        UUID userId = requireUserId(authentication);
        return notificationService.listForUser(userId, unreadOnly, limit, cursor);
    }

    @GetMapping("/unread-count")
    public Map<String, Long> unreadCount(Authentication authentication) {
        UUID userId = requireUserId(authentication);
        return Map.of("unreadCount", notificationService.getUnreadCount(userId));
    }

    @IdempotencyExempt(reason = "Marking a notification read is naturally idempotent")
    @PatchMapping("/{id}/read")
    public ResponseEntity<Void> markRead(
            Authentication authentication,
            @PathVariable UUID id
    ) {
        UUID userId = requireUserId(authentication);
        notificationService.markRead(id, userId);
        return ResponseEntity.noContent().build();
    }

    @IdempotencyExempt(reason = "Marking all notifications read is naturally idempotent")
    @PostMapping("/read-all")
    public Map<String, Integer> markAllRead(Authentication authentication) {
        UUID userId = requireUserId(authentication);
        return Map.of("markedCount", notificationService.markAllRead(userId));
    }

    @IdempotencyExempt(reason = "Issues a short-lived, single-use SSE ticket; every call must return a fresh ticket")
    @PostMapping("/stream-ticket")
    public Map<String, String> issueStreamTicket(Authentication authentication) {
        UUID tenantId = TenantContext.require();
        UUID userId = requireUserId(authentication);
        return Map.of("ticket", sseHub.issueTicket(tenantId, userId));
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(@RequestParam String ticket) {
        SseEmitter emitter = sseHub.connectWithTicket(ticket);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    private UUID requireUserId(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof TenantUserPrincipal p && p.userId() != null) {
            return p.userId();
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User authentication required");
    }
}
