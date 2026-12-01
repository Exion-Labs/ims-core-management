package com.ims.common.audit.snapshot;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class ManufacturingSnapshots {

    private ManufacturingSnapshots() {
    }

    public record BuildLineSnapshot(
            UUID id,
            UUID bomItemId,
            UUID partId,
            String partIpn,
            BigDecimal quantityRequired,
            BigDecimal quantityConsumed
    ) {}

    public record BuildOrderSnapshot(
            UUID id,
            String reference,
            UUID partId,
            String partIpn,
            BigDecimal quantity,
            BigDecimal completedQuantity,
            String status,
            UUID sourceLocationId,
            UUID destinationLocationId,
            LocalDate targetDate,
            String notes,
            int allocationsCount,
            List<BuildLineSnapshot> lines
    ) {}
}
