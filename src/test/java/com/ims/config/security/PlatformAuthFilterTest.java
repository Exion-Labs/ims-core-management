package com.ims.config.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PlatformAuthFilterTest {

    @Mock
    private JwtTokenService jwtTokenService;

    @Mock
    private FilterChain filterChain;

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldNotFilterNonPlatformPaths() {
        PlatformAuthFilter filter = new PlatformAuthFilter(jwtTokenService, "proxy-secret");
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/parts");
        assertThat(filter.shouldNotFilter(req)).isTrue();

        MockHttpServletRequest platReq = new MockHttpServletRequest("GET", "/api/platform/v1/tenants");
        assertThat(filter.shouldNotFilter(platReq)).isFalse();
    }

    @Test
    void allowsAnonymousRequestWithoutBearerAndRejectsMissingProxySecret() throws Exception {
        PlatformAuthFilter filter = new PlatformAuthFilter(jwtTokenService, "proxy-secret");

        MockHttpServletRequest anonReq = new MockHttpServletRequest("POST", "/api/platform/v1/auth/login");
        MockHttpServletResponse anonRes = new MockHttpServletResponse();
        filter.doFilter(anonReq, anonRes, filterChain);
        verify(filterChain).doFilter(anonReq, anonRes);
        assertThat(anonRes.getHeader("X-Request-Id")).isNotBlank();

        MockHttpServletRequest noSecretReq = new MockHttpServletRequest("GET", "/api/platform/v1/tenants");
        noSecretReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer some-jwt");
        MockHttpServletResponse noSecretRes = new MockHttpServletResponse();
        filter.doFilter(noSecretReq, noSecretRes, filterChain);
        assertThat(noSecretRes.getStatus()).isEqualTo(401);
        assertThat(noSecretRes.getContentAsString()).contains("Missing proxy secret");
    }

    @Test
    void authenticatesValidPlatformBearerWithProxySecret() throws Exception {
        PlatformAuthFilter filter = new PlatformAuthFilter(jwtTokenService, "proxy-secret");
        JwtTokenService.PlatformUserPrincipal principal = new JwtTokenService.PlatformUserPrincipal(
                UUID.randomUUID(), "ops@ims.dev", "Ops Admin", "SUPER_ADMIN"
        );
        when(jwtTokenService.parsePlatformAccessToken("plat-jwt")).thenReturn(principal);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/platform/v1/tenants");
        req.addHeader(HttpHeaders.AUTHORIZATION, "Bearer plat-jwt");
        req.addHeader(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, "proxy-secret");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, filterChain);

        verify(filterChain).doFilter(req, res);
        assertThat(res.getStatus()).isEqualTo(200);

        MockHttpServletRequest badJwtReq = new MockHttpServletRequest("GET", "/api/platform/v1/tenants");
        badJwtReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer bad-jwt");
        badJwtReq.addHeader(TenantAuthAndContextFilter.PROXY_SECRET_HEADER, "proxy-secret");
        when(jwtTokenService.parsePlatformAccessToken("bad-jwt")).thenThrow(new IllegalArgumentException("bad"));
        MockHttpServletResponse badJwtRes = new MockHttpServletResponse();
        filter.doFilter(badJwtReq, badJwtRes, filterChain);
        assertThat(badJwtRes.getStatus()).isEqualTo(401);
    }
}
