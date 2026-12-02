package com.ims.config.security;

import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenServiceTest {

    private final JwtTokenService jwtService = new JwtTokenService(
            "unit-test-tenant-secret-key-at-least-32-bytes-long-1234",
            "unit-test-platform-secret-key-at-least-32-bytes-long-12",
            10
    );

    @Test
    void createsAndParsesTenantAccessToken() {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        String token = jwtService.createTenantAccessToken(
                userId, tenantId, "alice@acme.dev", "Alice", Set.of("PART:READ", "ORDER:CREATE")
        );

        TenantUserPrincipal principal = jwtService.parseTenantAccessToken(token);
        assertThat(principal.userId()).isEqualTo(userId);
        assertThat(principal.tenantId()).isEqualTo(tenantId);
        assertThat(principal.email()).isEqualTo("alice@acme.dev");
        assertThat(principal.fullName()).isEqualTo("Alice");
        assertThat(principal.permissions()).containsExactlyInAnyOrder("PART:READ", "ORDER:CREATE");
        assertThat(principal.supportSessionId()).isNull();
        assertThat(jwtService.getAccessTokenTtlSeconds()).isEqualTo(600L);
    }

    @Test
    void createsAndParsesSupportAccessTokenWithImpersonationClaims() {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID sid = UUID.randomUUID();
        UUID puid = UUID.randomUUID();

        String token = jwtService.createSupportAccessToken(
                userId, tenantId, "alice@acme.dev", "Alice", Set.of("PART:READ"),
                sid, puid, "ops@ims.dev", Instant.now().plusSeconds(1800)
        );

        TenantUserPrincipal principal = jwtService.parseTenantAccessToken(token);
        assertThat(principal.supportSessionId()).isEqualTo(sid);
        assertThat(principal.supportActorId()).isEqualTo(puid);
        assertThat(principal.supportActorEmail()).isEqualTo("ops@ims.dev");
    }

    @Test
    void createsAndParsesPlatformTokenAndRejectsCrossAudienceOrTampered() {
        UUID puid = UUID.randomUUID();
        String platformToken = jwtService.createPlatformAccessToken(puid, "ops@ims.dev", "Ops", "ADMIN");

        JwtTokenService.PlatformUserPrincipal principal = jwtService.parsePlatformAccessToken(platformToken);
        assertThat(principal.userId()).isEqualTo(puid);
        assertThat(principal.email()).isEqualTo("ops@ims.dev");
        assertThat(principal.role()).isEqualTo("ADMIN");

        assertThatThrownBy(() -> jwtService.parseTenantAccessToken(platformToken))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> jwtService.parsePlatformAccessToken(platformToken + "tamper"))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void generatesRandomTokensAndSha256Hex() {
        String t1 = JwtTokenService.generateRandomToken(32);
        String t2 = JwtTokenService.generateRandomToken(32);
        assertThat(t1).isNotBlank().isNotEqualTo(t2);
        assertThat(JwtTokenService.sha256Hex("hello"))
                .isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
    }
}
