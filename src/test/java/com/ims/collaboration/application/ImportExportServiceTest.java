package com.ims.collaboration.application;

import com.ims.collaboration.spi.ImportModels;
import com.ims.collaboration.spi.ImportTargetHandler;
import com.ims.common.audit.AuditRecorder;
import com.ims.config.tenant.TenantContext;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImportExportServiceTest {

    @Mock
    private AuditRecorder auditRecorder;

    @Mock
    private ImportTargetHandler handler;

    @Test
    void createSessionDryRunAndCommitCsv() {
        when(handler.supports(anyString())).thenAnswer(inv -> "PART".equals(inv.getArgument(0)));
        when(handler.validateRow(any())).thenReturn(List.of());
        when(handler.commitRow(any())).thenReturn(true);

        ImportExportService service = new ImportExportService(auditRecorder, List.of(handler));
        UUID tenantId = UUID.randomUUID();

        TenantContext.runAs(tenantId, () -> {
            assertThatThrownBy(() -> service.createSession("UNKNOWN", "a.csv", "x".getBytes()))
                    .isInstanceOf(ValidationException.class);
            assertThatThrownBy(() -> service.createSession("PART", "a.csv", new byte[0]))
                    .isInstanceOf(ValidationException.class);

            byte[] csv = "sku,title\nRES-1,Resistor\n".getBytes(StandardCharsets.UTF_8);
            ImportModels.ImportSessionView session = service.createSession("PART", "parts.csv", csv);
            assertThat(session.detectedColumns()).containsExactly("sku", "title");
            assertThat(session.totalRows()).isEqualTo(1);

            Map<String, String> mapping = Map.of("ipn", "sku", "name", "title");
            ImportModels.DryRunReport badDry = service.dryRun(session.sessionId(), mapping, List.of("ipn", "missingCol"));
            assertThat(badDry.invalidRows()).isEqualTo(1);

            assertThatThrownBy(() -> service.commit(session.sessionId(), mapping, List.of("ipn", "missingCol")))
                    .isInstanceOf(BusinessRuleException.class);

            ImportModels.CommitResult result = service.commit(session.sessionId(), mapping, List.of("ipn", "name"));
            assertThat(result.committedRows()).isEqualTo(1);
            verify(auditRecorder).record(any());
        });
    }
}
