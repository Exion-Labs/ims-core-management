package com.ims.common.audit.snapshot;

import java.math.BigDecimal;
import java.util.UUID;

public final class StockCostSnapshots {

    private StockCostSnapshots() {
    }

    /** A null unit cost means the cost is unknown; zero means the goods were free. */
    public record StockCostSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            String batchCode,
            String serialNumber,
            BigDecimal quantity,
            BigDecimal unitCost,
            String currency
    ) {}
}
