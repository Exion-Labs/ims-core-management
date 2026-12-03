package com.ims.common.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.collaboration.spi.TabularExportPort;
import com.ims.shared.exception.ResourceNotFoundException;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditTrailQueryServiceTest {

    @Mock
    private AuditEventRepository repository;

    @Mock
    private TabularExportPort tabularExportPort;

    @Mock
    private AuditRecorder auditRecorder;

    @Test
    @SuppressWarnings("unchecked")
    void queryGetDetailAndExportCsvWorkWithCursorPagination() {
        AuditTrailQueryService service = new AuditTrailQueryService(
                repository, new ObjectMapper(), tabularExportPort, auditRecorder
        );

        UUID id1 = UUID.randomUUID();
        AuditEvent e1 = mock(AuditEvent.class);
        when(e1.getId()).thenReturn(id1);
        when(e1.getAuditSeq()).thenReturn(10L);
        when(e1.getOccurredAt()).thenReturn(Instant.now());
        when(e1.getCategory()).thenReturn("CATALOG");
        when(e1.getEntityType()).thenReturn("Part");
        when(e1.getEntityLabel()).thenReturn("IPN-1");
        when(e1.getAction()).thenReturn("CREATE");
        when(e1.getOutcome()).thenReturn("SUCCESS");
        when(e1.getActorType()).thenReturn("USER");
        when(e1.getActorName()).thenReturn("Alice");

        AuditEvent e2 = mock(AuditEvent.class);

        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(e1, e2)));

        AuditTrailQueryService.AuditQueryRequest req = new AuditTrailQueryService.AuditQueryRequest(
                null, 1, null, "Part", null, null, null, null, null, null, null, null, null
        );
        AuditTrailQueryService.CursorPage<AuditTrailQueryService.AuditEntryDto> page = service.query(req);
        assertThat(page.content()).hasSize(1);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.nextCursor()).isNotBlank();

        when(repository.findById(id1)).thenReturn(Optional.of(e1));
        assertThat(service.getDetail(id1).instanceId()).isEqualTo("IPN-1");

        UUID missing = UUID.randomUUID();
        when(repository.findById(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getDetail(missing)).isInstanceOf(ResourceNotFoundException.class);

        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(e1)))
                .thenReturn(new PageImpl<>(List.of()));
        when(tabularExportPort.exportCsv(any(), any(), eq("AuditEvent"))).thenReturn("csv-bytes".getBytes());
        assertThat(new String(service.exportCsv(null))).isEqualTo("csv-bytes");
        verify(auditRecorder).recordInCurrentTenantNewTx(any());
    }
}
