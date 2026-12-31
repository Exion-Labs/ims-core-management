package com.ims.stock.spi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Public command port for atomic, row-locked stock mutations and ledger adjustments.
 */
public interface StockOperationsPort {

    record CreateStockSpec(
            UUID partId,
            UUID locationId,
            BigDecimal quantity,
            String serialNumber,
            String batchCode,
            String status,
            LocalDate expiryDate,
            BigDecimal purchasePrice,
            String currency,
            String packaging,
            Boolean building,
            String customBarcode,
            String notes,
            BigDecimal bookValue
    ) {
        /** Without a book value, the lot is valued at quantity multiplied by purchase price. */
        public CreateStockSpec(UUID partId, UUID locationId, BigDecimal quantity, String serialNumber, String batchCode,
                               String status, LocalDate expiryDate, BigDecimal purchasePrice, String currency, String packaging,
                               Boolean building, String customBarcode, String notes) {
            this(partId, locationId, quantity, serialNumber, batchCode, status, expiryDate, purchasePrice, currency, packaging,
                    building, customBarcode, notes, null);
        }
    }

    StockReadPort.StockItemSnapshot lockStockItemForUpdate(UUID stockItemId);

    List<StockReadPort.StockItemSnapshot> lockAvailableFifoForUpdate(UUID partId);

    /** The caller posts the value of the new lot to the ledger, because it belongs to a receipt or a return. */
    StockReadPort.StockItemView createStock(CreateStockSpec spec);

    void removeStock(UUID stockItemId, BigDecimal quantity, String notes);

    void adjustOnOrderDelta(UUID partId, BigDecimal delta);

    void adjustAllocatedToBuildsDelta(UUID partId, BigDecimal delta);

    void adjustAllocatedToSalesDelta(UUID partId, BigDecimal delta);

    void completeBuildOutputItem(UUID outputStockItemId, UUID destinationLocationId, String notes);

    void installStockItemIntoAssembly(UUID componentStockItemId, UUID assemblyStockItemId, String notes);

    StockReadPort.StockItemSnapshot shipAllocatedStockToCustomer(UUID stockItemId, BigDecimal quantity, UUID customerId, String notes);

    StockReadPort.StockItemSnapshot returnStockItemFromCustomer(
            UUID stockItemId,
            BigDecimal quantity,
            UUID quarantineLocationId,
            String status,
            String notes
    );

    StockReadPort.StockItemSnapshot returnStockToSupplier(
            UUID stockItemId,
            BigDecimal quantity,
            UUID supplierId,
            String notes
    );

    void updateStockStatus(UUID stockItemId, String newStatus, UUID newLocationId, String notes);

    void transferStock(UUID stockItemId, UUID targetLocationId, BigDecimal quantity, String notes);
}
