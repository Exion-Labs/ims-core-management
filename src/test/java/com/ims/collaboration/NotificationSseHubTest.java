package com.ims.collaboration;

import com.ims.collaboration.application.NotificationOutboxHandler;
import com.ims.collaboration.application.NotificationService;
import com.ims.collaboration.application.NotificationSseHub;
import com.ims.collaboration.domain.model.Notification;
import com.ims.common.outbox.OutboxEvent;
import com.ims.identity.spi.TenantReadPort;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationSseHubTest {

    @Test
    void singleUseTicketCannotBeReusedAndCapsStreamsPerUser() {
        NotificationSseHub hub = new NotificationSseHub();
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        String t1 = hub.issueTicket(tenantId, userId);
        assertEquals(tenantId, hub.peekTenantIdForTicket(t1).orElseThrow());

        hub.connectWithTicket(t1);
        assertEquals(1, hub.getActiveStreamCount());

        // Second redemption of same ticket must fail
        assertThrows(ResponseStatusException.class, () -> hub.connectWithTicket(t1));

        // Opening 4 streams for the same user should cap active streams at MAX_STREAMS_PER_USER (3)
        for (int i = 0; i < 3; i++) {
            hub.connectWithTicket(hub.issueTicket(tenantId, userId));
        }
        assertEquals(NotificationSseHub.MAX_STREAMS_PER_USER, hub.getActiveStreamCount());

        hub.shutdown();
        assertEquals(0, hub.getActiveStreamCount());
    }

    @Test
    void outboxHandlerRoutesLowAndOutOfStockEventsWithDedupeKey() {
        NotificationService notificationService = mock(NotificationService.class);
        TenantReadPort tenantReadPort = mock(TenantReadPort.class);
        NotificationOutboxHandler handler = new NotificationOutboxHandler(notificationService, tenantReadPort);

        assertTrue(handler.supports(NotificationOutboxHandler.EVENT_STOCK_LOW));
        assertTrue(handler.supports(NotificationOutboxHandler.EVENT_STOCK_OUT));
        assertFalse(handler.supports("part.created"));

        UUID tenantId = UUID.randomUUID();
        UUID partId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        when(tenantReadPort.findActiveUserIdsWithAnyPermission(eq(tenantId), any()))
                .thenReturn(List.of(userId));

        OutboxEvent event = new OutboxEvent();
        event.setTenantId(tenantId);
        event.setEventType(NotificationOutboxHandler.EVENT_STOCK_LOW);
        event.setAggregateType("PART");
        event.setAggregateId(partId);
        event.setPayload(Map.of(
                "partName", "M3 Hex Bolt",
                "ipn", "BLT-003",
                "unit", "pcs",
                "availableStock", "4",
                "minimumStock", "10"
        ));

        handler.handle(event);

        verify(notificationService).notifyUsers(
                eq(tenantId),
                eq(List.of(userId)),
                eq("LOW_STOCK_ALERT"),
                eq(Notification.Severity.WARNING),
                eq("Low stock: M3 Hex Bolt"),
                eq("M3 Hex Bolt (BLT-003) dropped to 4 pcs available (minimum 10 pcs)."),
                eq("PART"),
                eq(partId),
                eq("/parts/" + partId),
                eq("LOW_STOCK:" + partId)
        );
    }
}
