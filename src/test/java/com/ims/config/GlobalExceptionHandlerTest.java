package com.ims.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.idempotency.IdempotentReplay;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.FeatureNotEnabledException;
import com.ims.entitlement.spi.LimitReachedException;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ForbiddenException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.UnauthorizedException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void mapsDomainAndSecurityExceptionsToExpectedHttpStatuses() {
        assertThat(handler.handleNotFound(new ResourceNotFoundException("Missing")).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(handler.handleConflict(new ConflictException("Dup")).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(handler.handleBusinessRule(new BusinessRuleException("Rule")).getStatusCode())
                .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(handler.handleValidationException(new ValidationException("Bad")).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(handler.handleIllegalArgument(new IllegalArgumentException("Arg")).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(handler.handleUnauthorized(new UnauthorizedException("Auth")).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(handler.handleForbidden(new ForbiddenException("No")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(handler.handleAccessDenied(new AccessDeniedException("Denied")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(handler.handleDataIntegrity(new DataIntegrityViolationException("UK")).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(handler.handleResponseStatus(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "GW")).getStatusCode())
                .isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    void mapsEntitlementAndIdempotentReplayExceptions() throws Exception {
        ResponseEntity<Map<String, Object>> featRes =
                handler.handleFeatureNotEnabled(new FeatureNotEnabledException(Feature.SALES));
        assertThat(featRes.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(featRes.getBody()).containsEntry("code", "FEATURE_NOT_ENABLED").containsEntry("feature", "SALES");

        ResponseEntity<Map<String, Object>> limitRes =
                handler.handleLimitReached(new LimitReachedException(Feature.MAX_USERS, 5, 5));
        assertThat(limitRes.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(limitRes.getBody()).containsEntry("code", "LIMIT_REACHED").containsEntry("limit", 5L);

        var body = new ObjectMapper().readTree("{\"id\":\"1\"}");
        var replay = handler.handleIdempotentReplay(new IdempotentReplay(201, body));
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getBody()).isEqualTo(body);
    }
}
