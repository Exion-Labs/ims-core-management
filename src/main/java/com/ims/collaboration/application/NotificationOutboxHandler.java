package com.ims.collaboration.application;

import com.ims.collaboration.domain.model.Notification;
import com.ims.common.outbox.OutboxEvent;
import com.ims.common.outbox.OutboxEventHandler;
import com.ims.identity.spi.TenantReadPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class NotificationOutboxHandler implements OutboxEventHandler {

    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxHandler.class);
    public static final String EVENT_STOCK_LOW = "stock.low_threshold";
    public static final String EVENT_STOCK_OUT = "stock.out_of_stock";

    public static final String EVENT_LEDGER_DIFFERENCE = "finance.ledger_difference";

    private static final Set<String> SUPPORTED_EVENTS = Set.of(EVENT_STOCK_LOW, EVENT_STOCK_OUT, EVENT_LEDGER_DIFFERENCE);
    private static final List<String> STOCK_RECIPIENT_PERMISSIONS = List.of("STOCK:VIEW", "ORDER:VIEW");

    private final NotificationService notificationService;
    private final TenantReadPort tenantReadPort;

    public NotificationOutboxHandler(
            NotificationService notificationService,
            TenantReadPort tenantReadPort
    ) {
        this.notificationService = notificationService;
        this.tenantReadPort = tenantReadPort;
    }

    @Override
    public boolean supports(String eventType) {
        return SUPPORTED_EVENTS.contains(eventType);
    }

    @Override
    public void handle(OutboxEvent event) {
        Map<String, Object> payload = event.getPayload();
        if (payload == null) {
            return;
        }

        UUID tenantId = event.getTenantId();
        if (EVENT_LEDGER_DIFFERENCE.equals(event.getEventType())) {
            notificationService.notifyUsers(tenantId, tenantReadPort.findActiveUserIdsWithAnyPermission(tenantId, List.of("FINANCE:VIEW")),
                    "LEDGER_DIFFERENCE", Notification.Severity.CRITICAL, "The ledger does not match the records",
                    "The nightly check found a difference in: " + str(payload.get("summary"), "the ledger") + ".",
                    "LEDGER", tenantId, "/finance/reports", "LEDGER_DIFFERENCE");
            return;
        }
        List<UUID> recipients = tenantReadPort.findActiveUserIdsWithAnyPermission(tenantId, STOCK_RECIPIENT_PERMISSIONS);
        if (recipients.isEmpty()) {
            log.warn("No active recipients with {} found for tenant {} on event {}",
                    STOCK_RECIPIENT_PERMISSIONS, tenantId, event.getEventType());
            return;
        }
        log.info("Dispatching {} notification for part {} to {} users in tenant {}",
                event.getEventType(), event.getAggregateId(), recipients.size(), tenantId);

        UUID partId = event.getAggregateId();
        String partName = str(payload.get("partName"), "Unknown Part");
        String ipn = str(payload.get("ipn"), "");
        String unit = str(payload.get("unit"), "");
        String available = str(payload.get("availableStock"), "0");
        String minimum = str(payload.get("minimumStock"), "0");
        String label = ipn.isBlank() ? partName : partName + " (" + ipn + ")";
        String unitSuffix = unit.isBlank() ? "" : " " + unit;

        if (EVENT_STOCK_OUT.equals(event.getEventType())) {
            notificationService.notifyUsers(
                    tenantId,
                    recipients,
                    "OUT_OF_STOCK_ALERT",
                    Notification.Severity.CRITICAL,
                    "Out of stock: " + partName,
                    label + " is out of stock (0" + unitSuffix + " available, minimum " + minimum + unitSuffix + ").",
                    "PART",
                    partId,
                    "/parts/" + partId,
                    "OUT_OF_STOCK:" + partId
            );
        } else if (EVENT_STOCK_LOW.equals(event.getEventType())) {
            notificationService.notifyUsers(
                    tenantId,
                    recipients,
                    "LOW_STOCK_ALERT",
                    Notification.Severity.WARNING,
                    "Low stock: " + partName,
                    label + " dropped to " + available + unitSuffix + " available (minimum " + minimum + unitSuffix + ").",
                    "PART",
                    partId,
                    "/parts/" + partId,
                    "LOW_STOCK:" + partId
            );
        }
    }

    private String str(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? fallback : s;
    }
}
