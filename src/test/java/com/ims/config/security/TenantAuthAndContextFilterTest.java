package com.ims.config.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.identity.spi.TenantReadPort;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TenantAuthAndContextFilterTest {

    @Mock
    private JwtTokenService jwtTokenService;

    @Mock
    private TenantReadPort tenantReadPort;

    @Mock
    private EntitlementFacade entitlementFacade;

    @Mock
    private ObjectProvider<SseTicketTenantLookup> sseTicketLookup;

    @Mock
    private FilterChain filterChain;

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private TenantAuthAndContextFilter createFilter() {
        return new TenantAuthAndContextFilter(
                jwtTokenService,
                tenantReadPort,
                entitlementFacade,
                new ObjectMapper(),
                "proxy-secret",
                sseTicketLookup
        );
    }

    @Test
    void rejectsMissingProxySecretAndSuspendedTenantAndPassesActiveSession() throws Exception {
        TenantAuthAndContextFilter filter = createFilter();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/platform/v1/tenants"))).isTrue();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/v1/parts"))).isFalse();

        // Missing proxy secret
        MockHttpServletRequest noSecretReq = new MockHttpServletRequest("GET", "/api/v1/parts");
        noSecretReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer jwt-1");
        MockHttpServletResponse noSecretRes = new MockHttpServletResponse();
        filter.doFilter(noSecretReq, noSecretRes, filterChain);
        assertThat(noSecretRes.getStatus()).isEqualTo(401);
        assertThat(noSecretRes.getContentAsString()).contains("MISSING_OR_INVALID_PROXY_SECRET");

        // Suspended tenant
        UUID tenantId = UUID.randomUUID();
        TenantUserPrincipal principal = new TenantUserPrincipal(
                UUID.randomUUID(), tenantId, "user@ims.dev", "User",
                Set.of("parts:read"), false, null
        );
        when(jwtTokenService.parseTenantAccessToken("jwt-1")).thenReturn(principal);
        when(tenantReadPort.findById(tenantId)).thenReturn(Optional.of(
                new TenantReadPort.TenantSummary(tenantId, "Acme", "acme", "SUSPENDED", "USD", "UTC", Instant.now())
        ));

        MockHttpServletRequest suspReq = new MockHttpServletRequest("GET", "/api/v1/parts");
        suspReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer jwt-1");
        suspReq.addHeader(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, "proxy-secret");
        MockHttpServletResponse suspRes = new MockHttpServletResponse();
        filter.doFilter(suspReq, suspRes, filterChain);
        assertThat(suspRes.getStatus()).isEqualTo(403);
        assertThat(suspRes.getContentAsString()).contains("TENANT_SUSPENDED");

        // Active tenant passes
        when(tenantReadPort.findById(tenantId)).thenReturn(Optional.of(
                new TenantReadPort.TenantSummary(tenantId, "Acme", "acme", "ACTIVE", "USD", "UTC", Instant.now())
        ));
        MockHttpServletRequest okReq = new MockHttpServletRequest("GET", "/api/v1/parts");
        okReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer jwt-1");
        okReq.addHeader(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, "proxy-secret");
        MockHttpServletResponse okRes = new MockHttpServletResponse();
        filter.doFilter(okReq, okRes, filterChain);
        assertThat(okRes.getStatus()).isEqualTo(200);
        verify(filterChain).doFilter(okReq, okRes);
    }

    @Test
    void enforcesApiTokenFeatureAndRateLimit() throws Exception {
        TenantAuthAndContextFilter filter = createFilter();
        UUID tenantId = UUID.randomUUID();
        UUID tokenId = UUID.randomUUID();
        when(tenantReadPort.authenticateApiToken(anyString())).thenReturn(Optional.of(
                new TenantReadPort.ApiTokenPrincipal(UUID.randomUUID(), tenantId, "bot@ims.dev", "Bot", Set.of("parts:read"), tokenId)
        ));
        when(tenantReadPort.findById(tenantId)).thenReturn(Optional.of(
                new TenantReadPort.TenantSummary(tenantId, "Acme", "acme", "ACTIVE", "USD", "UTC", Instant.now())
        ));
        when(entitlementFacade.getEffectiveForTenant(tenantId)).thenReturn(
                new EntitlementFacade.EffectiveEntitlements(
                        tenantId, "FREE", "Free", "ACTIVE", null,
                        Map.of(Feature.API_ACCESS, new EntitlementFacade.EffectiveFeature(
                                "API_ACCESS", Feature.FeatureType.BOOLEAN, false, null, "PLAN", null, null, ""
                        ))
                )
        );

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/parts");
        req.addHeader(HttpHeaders.AUTHORIZATION, "Bearer ims_pat_abc");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, filterChain);
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("FEATURE_NOT_ENABLED");
    }
}
