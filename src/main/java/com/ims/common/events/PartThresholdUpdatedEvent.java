package com.ims.common.events;

import java.math.BigDecimal;
import java.util.UUID;

public record PartThresholdUpdatedEvent(
        UUID partId,
        String ipn,
        String name,
        String unit,
        BigDecimal minimumStock,
        boolean active
) {}
