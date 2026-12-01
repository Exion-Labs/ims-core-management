package com.ims.common.audit.snapshot;

import java.util.List;
import java.util.UUID;

public final class CollaborationSnapshots {

    private CollaborationSnapshots() {
    }

    public record AttachmentSnapshot(
            UUID id,
            String entityType,
            UUID entityId,
            String fileName,
            String contentType,
            long sizeBytes
    ) {}

    public record NoteSnapshot(
            UUID id,
            String entityType,
            UUID entityId,
            String content
    ) {}

    public record WebhookSnapshot(
            UUID id,
            String name,
            String targetUrl,
            List<String> eventTypes,
            boolean enabled
    ) {}

    public record ReportTemplateSnapshot(
            UUID id,
            String name,
            String entityType,
            String pageSize,
            boolean enabled
    ) {}
}
