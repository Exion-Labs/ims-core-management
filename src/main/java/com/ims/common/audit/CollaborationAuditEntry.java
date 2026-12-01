package com.ims.common.audit;

import com.ims.common.audit.snapshot.CollaborationSnapshots.AttachmentSnapshot;
import com.ims.common.audit.snapshot.CollaborationSnapshots.NoteSnapshot;
import com.ims.common.audit.snapshot.CollaborationSnapshots.ReportTemplateSnapshot;
import com.ims.common.audit.snapshot.CollaborationSnapshots.WebhookSnapshot;

import java.util.Map;
import java.util.UUID;

public final class CollaborationAuditEntry {

    private CollaborationAuditEntry() {
    }

    public static AuditEntry importCommitted(UUID sessionId, String targetType, String fileName, int totalRows, int committedRows) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.IMPORT_JOB, sessionId,
                fileName + " (" + targetType + ")",
                AuditAction.IMPORT, AuditOutcome.SUCCESS, null, sessionId.toString(), null,
                null, null,
                Map.of("targetType", targetType, "fileName", fileName, "totalRows", totalRows, "committedRows", committedRows)
        );
    }

    public static AuditEntry dataExported(String targetEntityType, String format, int rowCount, Map<String, Object> filters) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.DATA_EXPORT, null,
                targetEntityType + " (" + format + ")",
                AuditAction.EXPORT, AuditOutcome.SUCCESS, null, null, null,
                null, null,
                Map.of("targetEntityType", targetEntityType, "format", format, "rowCount", rowCount,
                        "filters", filters != null ? filters : Map.of())
        );
    }

    public static AuditEntry createAttachment(AttachmentSnapshot after) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.ATTACHMENT, after.id(), after.fileName(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry deleteAttachment(AttachmentSnapshot before) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.ATTACHMENT, before.id(), before.fileName(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createNote(NoteSnapshot after) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.NOTE, after.id(), after.entityType() + " note",
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry deleteNote(NoteSnapshot before) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.NOTE, before.id(), before.entityType() + " note",
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createWebhook(WebhookSnapshot after) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.WEBHOOK_SUBSCRIPTION, after.id(), after.name(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry deleteWebhook(WebhookSnapshot before) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.WEBHOOK_SUBSCRIPTION, before.id(), before.name(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createReportTemplate(ReportTemplateSnapshot after) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.REPORT_TEMPLATE, after.id(), after.name(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry deleteReportTemplate(ReportTemplateSnapshot before) {
        return new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.REPORT_TEMPLATE, before.id(), before.name(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }
}
