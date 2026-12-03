package com.ims.collaboration.application;

import com.ims.collaboration.domain.model.Attachment;
import com.ims.collaboration.infrastructure.persistence.AttachmentRepository;
import com.ims.common.audit.AuditRecorder;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AttachmentServiceTest {

    @Mock
    private AttachmentRepository attachmentRepository;

    @Mock
    private EntitlementFacade entitlementFacade;

    @Mock
    private AuditRecorder auditRecorder;

    @Test
    void requestUploadCompleteAndGetDownloadUrlWorkWithS3Presigner() {
        AttachmentService service = new AttachmentService(
                attachmentRepository,
                entitlementFacade,
                auditRecorder,
                "http://localhost:3900",
                "us-east-1",
                "ims-dev-files",
                "GKdevAccessKey0000000000",
                "devSecretKey00000000000000000000000000000000"
        );

        UUID tenantId = UUID.randomUUID();
        UUID entityId = UUID.randomUUID();

        TenantContext.runAs(tenantId, () -> {
            assertThatThrownBy(() -> service.requestUploadUrl(
                    new AttachmentService.UploadUrlRequest("Part", entityId, "a.pdf", "application/pdf", 0, null)))
                    .isInstanceOf(ValidationException.class);

            when(attachmentRepository.sumReadySizeBytes()).thenReturn(0L);
            when(attachmentRepository.save(any(Attachment.class))).thenAnswer(inv -> inv.getArgument(0));

            AttachmentService.UploadUrlResponse upload = service.requestUploadUrl(
                    new AttachmentService.UploadUrlRequest("Part", entityId, "spec sheet.pdf", "application/pdf", 1024, "spec")
            );
            verify(entitlementFacade).requireWithinLimit(Feature.STORAGE_MB, 0L);
            assertThat(upload.uploadUrl()).contains("ims-dev-files");
            assertThat(upload.objectKey()).contains("spec_sheet.pdf");

            Attachment pending = new Attachment();
            pending.setId(upload.attachmentId());
            pending.setObjectKey(upload.objectKey());
            pending.setFileName("spec_sheet.pdf");
            pending.setContentType("application/pdf");
            pending.setStatus(Attachment.Status.PENDING.name());
            when(attachmentRepository.findById(upload.attachmentId())).thenReturn(Optional.of(pending));

            assertThatThrownBy(() -> service.getDownloadUrl(upload.attachmentId()))
                    .isInstanceOf(ConflictException.class);

            AttachmentService.AttachmentView completed = service.completeUpload(upload.attachmentId());
            assertThat(completed.status()).isEqualTo("READY");
            verify(auditRecorder).record(any());

            AttachmentService.DownloadUrlResponse dl = service.getDownloadUrl(upload.attachmentId());
            assertThat(dl.downloadUrl()).contains("spec_sheet.pdf");
        });
    }

    @Test
    void blankOptionalS3VariablesFallBackWithoutCrashingStartup() {
        AttachmentService service = new AttachmentService(
                attachmentRepository,
                entitlementFacade,
                auditRecorder,
                "",
                "",
                "",
                "",
                ""
        );
        assertThat(service).isNotNull();
    }
}
