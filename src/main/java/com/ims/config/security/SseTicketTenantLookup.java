package com.ims.config.security;

import java.util.Optional;
import java.util.UUID;

public interface SseTicketTenantLookup {
    default boolean supportsUri(String requestUri) {
        return "/api/v1/events".equals(requestUri);
    }

    Optional<UUID> peekTenantIdForTicket(String ticket);
}
