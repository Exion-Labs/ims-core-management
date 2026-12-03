package com.ims.integration;

import com.ims.common.outbox.OutboxEvent;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SseServiceTest {

    @Mock
    private EntitlementFacade entitlementFacade;

    @Test
    void issuesTicketsConnectsAndHandlesRealtimeEvents() {
        SseService service = new SseService(entitlementFacade);
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        assertThat(service.peekTenantIdForTicket(" ")).isEmpty();
        assertThatThrownBy(() -> service.connectWithTicket("")).isInstanceOf(ResponseStatusException.class);

        String ticket = service.issueTicket(tenantId, userId);
        assertThat(service.peekTenantIdForTicket(ticket)).contains(tenantId);

        SseEmitter emitter = service.connectWithTicket(ticket);
        assertThat(emitter).isNotNull();
        // Ticket is single-use
        assertThatThrownBy(() -> service.connectWithTicket(ticket)).isInstanceOf(ResponseStatusException.class);

        assertThat(service.supports("STOCK_LOW")).isTrue();

        when(entitlementFacade.getEffectiveForTenant(tenantId)).thenReturn(
                new EntitlementFacade.EffectiveEntitlements(
                        tenantId, "PRO", "Pro", "ACTIVE", null,
                        Map.of(Feature.REALTIME, new EntitlementFacade.EffectiveFeature(
                                "REALTIME", Feature.FeatureType.BOOLEAN, true, null, "PLAN", null, null, ""
                        ))
                )
        );
        OutboxEvent event = new OutboxEvent();
        event.setTenantId(tenantId);
        event.setEventType("STOCK_LOW");
        event.setAggregateType("StockItem");
        event.setAggregateId(UUID.randomUUID());
        event.setPayload(Map.of("qty", 1));
        service.handle(event);
    }
}
