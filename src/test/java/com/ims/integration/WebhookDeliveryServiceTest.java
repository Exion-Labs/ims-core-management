package com.ims.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.audit.AuditRecorder;
import com.ims.entitlement.spi.EntitlementFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WebhookDeliveryServiceTest {

    @Mock
    private WebhookSubscriptionRepository subscriptionRepository;

    @Mock
    private EntitlementFacade entitlementFacade;

    @Mock
    private AuditRecorder auditRecorder;

    @Test
    void createAndListSubscriptionsValidatesFieldsAndSsrfUrls() {
        WebhookDeliveryService service = new WebhookDeliveryService(
                subscriptionRepository, entitlementFacade, new ObjectMapper(), auditRecorder
        );

        assertThatThrownBy(() -> service.createSubscription(
                new WebhookDeliveryService.CreateWebhookCommand("", "https://example.com/hook", null, null, true)
        )).isInstanceOf(ResponseStatusException.class);

        // Private/loopback SSRF rejection
        assertThatThrownBy(() -> service.createSubscription(
                new WebhookDeliveryService.CreateWebhookCommand("Local", "http://127.0.0.1/hook", null, null, true)
        )).isInstanceOf(ResponseStatusException.class);

        when(subscriptionRepository.saveAndFlush(any(WebhookSubscription.class))).thenAnswer(inv -> {
            WebhookSubscription s = inv.getArgument(0);
            s.setId(UUID.randomUUID());
            return s;
        });

        WebhookDeliveryService.WebhookSubscriptionView created = service.createSubscription(
                new WebhookDeliveryService.CreateWebhookCommand("ERP", "https://example.com/hook", null, List.of("STOCK_LOW"), true)
        );
        assertThat(created.name()).isEqualTo("ERP");
        verify(auditRecorder).record(any());

        when(subscriptionRepository.findByOrderByCreatedAtDesc()).thenReturn(List.of());
        assertThat(service.listSubscriptions()).isEmpty();
    }
}
