package com.ims.stock.application.adapter;

import com.ims.stock.application.*;

import com.ims.collaboration.spi.ImportModels;
import com.ims.collaboration.spi.ImportTargetHandler;
import com.ims.shared.exception.ValidationException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class StockImportHandler implements ImportTargetHandler {

    private final StockService stockService;

    public StockImportHandler(StockService stockService) {
        this.stockService = stockService;
    }

    @Override
    public boolean supports(String targetType) {
        return "STOCK".equalsIgnoreCase(targetType) || "STOCK_ITEM".equalsIgnoreCase(targetType);
    }

    @Override
    public Set<String> requiredPermissions() {
        return Set.of("STOCK:CREATE");
    }

    @Override
    public List<ImportModels.RowValidationError> validateRow(Map<String, String> mappedRow) {
        try {
            StockService.parseImportedUnitCost(mappedRow);
            return List.of();
        } catch (ValidationException e) {
            return List.of(new ImportModels.RowValidationError(0, "unitCost", e.getMessage()));
        }
    }

    @Override
    public boolean commitRow(Map<String, String> mappedRow) {
        return stockService.commitImportedStockRow(mappedRow);
    }
}
