package com.ims.integration;

import com.ims.common.audit.AuditRecorder;
import com.ims.integration.spi.ReportDataProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReportServiceTest {

    @Mock
    private ReportTemplateRepository templateRepository;

    @Mock
    private ReportDataProvider dataProvider;

    @Mock
    private AuditRecorder auditRecorder;

    @Test
    void crudAndRenderPdfWorkWithHandlebars() {
        when(dataProvider.entityType()).thenReturn("PART");
        ReportService service = new ReportService(templateRepository, List.of(dataProvider), auditRecorder);

        assertThatThrownBy(() -> service.createTemplate(new ReportService.CreateReportTemplateCommand("", "PART", "<p/>", "A4")))
                .isInstanceOf(ResponseStatusException.class);

        UUID tplId = UUID.randomUUID();
        UUID entityId = UUID.randomUUID();
        ReportTemplate tpl = new ReportTemplate();
        tpl.setId(tplId);
        tpl.setName("Part Label");
        tpl.setEntityType("PART");
        tpl.setTemplateHtml("<h1>{{ipn}}</h1>");
        tpl.setPageSize("A4");
        tpl.setEnabled(true);

        when(templateRepository.saveAndFlush(any(ReportTemplate.class))).thenReturn(tpl);
        var created = service.createTemplate(new ReportService.CreateReportTemplateCommand("Part Label", "part", "<h1>{{ipn}}</h1>", null));
        assertThat(created.entityType()).isEqualTo("PART");
        verify(auditRecorder).record(any());

        when(templateRepository.findByEntityTypeOrderByNameAsc("PART")).thenReturn(List.of(tpl));
        assertThat(service.listTemplates("part")).hasSize(1);

        when(templateRepository.findById(tplId)).thenReturn(Optional.of(tpl));
        when(dataProvider.buildModel(entityId)).thenReturn(Map.of("ipn", "RES-001"));
        byte[] pdf = service.renderPdf(tplId, entityId);
        assertThat(pdf).isNotEmpty();
        assertThat(new String(pdf, 0, 4)).isEqualTo("%PDF");

        service.deleteTemplate(tplId);
        verify(templateRepository).delete(tpl);
    }
}
