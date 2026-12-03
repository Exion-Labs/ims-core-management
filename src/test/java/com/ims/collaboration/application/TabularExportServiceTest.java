package com.ims.collaboration.application;

import com.ims.common.audit.AuditRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class TabularExportServiceTest {

    @Mock
    private AuditRecorder auditRecorder;

    @Test
    void escapeFormulaCellAndExportCsvAndXlsx() {
        assertThat(TabularExportService.escapeFormulaCell(null)).isEmpty();
        assertThat(TabularExportService.escapeFormulaCell("=SUM(A1)")).isEqualTo("'=SUM(A1)");
        assertThat(TabularExportService.escapeFormulaCell("+cmd")).isEqualTo("'+cmd");
        assertThat(TabularExportService.escapeFormulaCell("safe")).isEqualTo("safe");

        TabularExportService service = new TabularExportService(auditRecorder);
        byte[] auditCsv = service.exportCsv(List.of("Col"), List.of(List.of("=1+1")), "AuditEvent");
        assertThat(new String(auditCsv)).contains("'=1+1");
        verify(auditRecorder, never()).recordInCurrentTenantNewTx(any());

        byte[] partXlsx = service.exportXlsx("Parts", List.of("IPN"), List.of(List.of("R-001")), "Part");
        assertThat(partXlsx).isNotEmpty();
        verify(auditRecorder).recordInCurrentTenantNewTx(any());
    }
}
