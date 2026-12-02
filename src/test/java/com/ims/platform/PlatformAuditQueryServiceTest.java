package com.ims.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.audit.AuditTrailQueryService.CursorPage;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PlatformAuditQueryServiceTest {

    @Mock
    private PlatformAuditLogRepository repository;

    @Test
    @SuppressWarnings("unchecked")
    void queryValidatesFiltersAndPaginatesAndGetDetail() {
        PlatformAuditQueryService service = new PlatformAuditQueryService(repository, new ObjectMapper());

        assertThatThrownBy(() -> service.query(new PlatformAuditQueryService.PlatformAuditQueryRequest(
                null, 10, null, "BOGUS", null, null, null, null, null, null)))
                .isInstanceOf(ValidationException.class);

        UUID id1 = UUID.randomUUID();
        PlatformAuditLog log1 = mock(PlatformAuditLog.class);
        when(log1.getId()).thenReturn(id1);
        when(log1.getAuditSeq()).thenReturn(2L);
        when(log1.getOccurredAt()).thenReturn(Instant.now());
        when(log1.getActorType()).thenReturn("PLATFORM_ADMIN");
        when(log1.getActorEmail()).thenReturn("ops@ims.dev");
        when(log1.getAction()).thenReturn("LOGIN");
        when(log1.getOutcome()).thenReturn("SUCCESS");

        PlatformAuditLog log2 = mock(PlatformAuditLog.class);

        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(log1, log2)));

        CursorPage<PlatformAuditQueryService.PlatformAuditEntryDto> page = service.query(
                new PlatformAuditQueryService.PlatformAuditQueryRequest(
                        null, 1, "LOGIN", "SUCCESS", null, null, null, null, null, null)
        );
        assertThat(page.content()).hasSize(1);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.nextCursor()).isNotBlank();

        when(repository.findById(id1)).thenReturn(Optional.of(log1));
        assertThat(service.getDetail(id1).actorEmail()).isEqualTo("ops@ims.dev");

        UUID missing = UUID.randomUUID();
        when(repository.findById(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getDetail(missing)).isInstanceOf(ResourceNotFoundException.class);
    }
}
