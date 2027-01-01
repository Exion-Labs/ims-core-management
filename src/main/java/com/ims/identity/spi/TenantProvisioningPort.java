package com.ims.identity.spi;

import java.util.Set;
import java.util.UUID;

/**
 * Public port for provisioning new tenants and issuing initial admin tokens.
 */
public interface TenantProvisioningPort {

    record ProvisionTenantCommand(
            String tenantName,
            String tenantSlug,
            String adminEmail,
            String adminFullName,
            String adminPassword,
            String baseCurrency,
            String timezone,
            String planCode,
            String businessVertical,
            String address,
            String phone
    ) {
        public ProvisionTenantCommand(
                String tenantName,
                String tenantSlug,
                String adminEmail,
                String adminFullName,
                String adminPassword,
                String baseCurrency,
                String timezone,
                String planCode,
                String businessVertical
        ) {
            this(tenantName, tenantSlug, adminEmail, adminFullName, adminPassword, baseCurrency, timezone, planCode,
                    businessVertical, null, null);
        }

        public ProvisionTenantCommand(
                String tenantName,
                String tenantSlug,
                String adminEmail,
                String adminFullName,
                String adminPassword,
                String baseCurrency,
                String timezone,
                String planCode
        ) {
            this(tenantName, tenantSlug, adminEmail, adminFullName, adminPassword, baseCurrency, timezone, planCode, null);
        }
    }

    record AuthTokensResponse(
            String accessToken,
            String refreshToken,
            long expiresInSeconds,
            UUID userId,
            UUID tenantId,
            String tenantName,
            String tenantSlug,
            String email,
            String fullName,
            Set<String> permissions
    ) {}

    AuthTokensResponse registerTenant(ProvisionTenantCommand command, boolean bypassSignupGate);
}
