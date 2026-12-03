package com.ims.config.security;

import com.ims.common.audit.ActorType;
import com.ims.common.audit.AuditContext;
import com.ims.common.audit.AuditSource;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class PlatformAuthFilter extends OncePerRequestFilter {

    private final JwtTokenService jwtTokenService;
    private final String expectedProxySecret;

    public PlatformAuthFilter(
            JwtTokenService jwtTokenService,
            @Value("${ims.security.proxy-secret}") String expectedProxySecret
    ) {
        this.jwtTokenService = jwtTokenService;
        this.expectedProxySecret = expectedProxySecret;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !uri.startsWith("/api/platform/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String requestId = Optional.ofNullable(request.getHeader("X-Request-Id"))
                .filter(s -> !s.isBlank())
                .orElseGet(() -> UUID.randomUUID().toString());
        response.setHeader("X-Request-Id", requestId);

        String proxySecret = request.getHeader(TenantAuthAndContextFilter.PROXY_SECRET_HEADER);
        boolean trustedProxy = constantTimeEquals(expectedProxySecret, proxySecret);
        String clientIp = TenantAuthAndContextFilter.resolveClientIp(request, trustedProxy);
        String userAgent = TenantAuthAndContextFilter.resolveUserAgent(request);

        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            AuditContext.Snapshot anonSnap = new AuditContext.Snapshot(
                    ActorType.ANONYMOUS, null, "ANONYMOUS", null, requestId, clientIp, userAgent, AuditSource.PUBLIC_AUTH, null
            );
            runWithAudit(anonSnap, request, response, filterChain);
            return;
        }

        if (!trustedProxy) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"code\":\"UNAUTHORIZED\",\"message\":\"Missing proxy secret\"}");
            return;
        }

        String rawToken = authHeader.substring("Bearer ".length()).trim();
        JwtTokenService.PlatformUserPrincipal principal;
        try {
            principal = jwtTokenService.parsePlatformAccessToken(rawToken);
            var auth = new UsernamePasswordAuthenticationToken(
                    principal,
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + principal.role()))
            );
            SecurityContextHolder.getContext().setAuthentication(auth);
        } catch (Exception ex) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"code\":\"UNAUTHORIZED\",\"message\":\"Invalid platform token\"}");
            return;
        }

        AuditContext.Snapshot platformSnap = new AuditContext.Snapshot(
                ActorType.USER,
                principal.userId(),
                principal.email(),
                null,
                requestId,
                clientIp,
                userAgent,
                AuditSource.WEB_UI,
                null
        );

        try {
            runWithAudit(platformSnap, request, response, filterChain);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void runWithAudit(
            AuditContext.Snapshot snapshot,
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            AuditContext.runWith(snapshot, () -> {
                try {
                    filterChain.doFilter(request, response);
                } catch (IOException | ServletException e) {
                    throw new RuntimeException(e);
                }
            });
        } catch (RuntimeException ex) {
            if (ex.getCause() instanceof IOException ioEx) throw ioEx;
            if (ex.getCause() instanceof ServletException srvEx) throw srvEx;
            throw ex;
        }
    }

    private boolean constantTimeEquals(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8)
        );
    }
}
