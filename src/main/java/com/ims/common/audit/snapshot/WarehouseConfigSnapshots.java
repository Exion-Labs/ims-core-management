package com.ims.common.audit.snapshot;

import java.util.UUID;

public final class WarehouseConfigSnapshots {

    private WarehouseConfigSnapshots() {
    }

    public record StockLocationSnapshot(
            UUID id,
            String name,
            String description,
            UUID parentId,
            String pathString,
            String locationType,
            boolean structural,
            boolean externalLocation,
            String customBarcode
    ) {}

    public record PartTestTemplateSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            String testName,
            String description,
            boolean required,
            boolean requiresValue,
            boolean requiresAttachment,
            String choices
    ) {}
}
