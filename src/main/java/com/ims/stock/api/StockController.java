package com.ims.stock.api;

import com.ims.stock.application.*;

import com.ims.shared.PaginationUtils;
import com.ims.common.idempotency.IdempotencyExempt;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@RequiresFeature(Feature.STOCK)
public class StockController {

    public record MoveLocationPayload(UUID newParentId) {}

    public record BarcodeScanRequest(String barcode) {}

    public record BatchSummariesRequest(List<UUID> partIds) {}

    private final StockLocationService locationService;
    private final StockService stockService;
    private final PartQuickSummaryService quickSummaryService;
    private final BarcodeService barcodeService;
    private final StockReconciliationJob reconciliationJob;
    private final StockValuationService valuationService;
    private final MissingStockCostService missingCostService;
    private final PartCostFiguresService costFiguresService;

    public StockController(
            StockLocationService locationService,
            StockService stockService,
            PartQuickSummaryService quickSummaryService,
            BarcodeService barcodeService,
            StockReconciliationJob reconciliationJob,
            StockValuationService valuationService,
            MissingStockCostService missingCostService,
            PartCostFiguresService costFiguresService
    ) {
        this.locationService = locationService;
        this.stockService = stockService;
        this.quickSummaryService = quickSummaryService;
        this.barcodeService = barcodeService;
        this.reconciliationJob = reconciliationJob;
        this.valuationService = valuationService;
        this.missingCostService = missingCostService;
        this.costFiguresService = costFiguresService;
    }

    // =========================================================================
    // 2.1 Stock Locations (ltree)
    // =========================================================================

    @GetMapping("/stock-locations")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public List<StockLocationService.LocationView> listLocations() {
        return locationService.listLocations();
    }

    @GetMapping("/stock-locations/search")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public Page<StockLocationService.LocationView> searchLocations(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return locationService.searchLocationsPage(
                q,
                PaginationUtils.pageable(page, size, 100, Sort.by(Sort.Direction.ASC, "pathString"))
        );
    }

    @GetMapping("/stock-locations/{id}")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public StockLocationService.LocationView getLocation(@PathVariable UUID id) {
        return locationService.getLocation(id);
    }

    @PostMapping("/stock-locations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('STOCK:CREATE')")
    public StockLocationService.LocationView createLocation(
            @Valid @RequestBody StockLocationService.CreateLocationCommand command
    ) {
        return locationService.createLocation(command);
    }

    @PutMapping("/stock-locations/{id}")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    public StockLocationService.LocationView updateLocation(
            @PathVariable UUID id,
            @Valid @RequestBody StockLocationService.UpdateLocationCommand command
    ) {
        return locationService.updateLocation(id, command);
    }

    @PostMapping("/stock-locations/{id}/move")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    public StockLocationService.LocationView moveLocationSubtree(
            @PathVariable UUID id,
            @RequestBody MoveLocationPayload payload
    ) {
        return locationService.moveSubtree(id, payload != null ? payload.newParentId() : null);
    }

    @DeleteMapping("/stock-locations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('STOCK:DELETE')")
    public void deleteLocation(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "REPARENT") String mode
    ) {
        locationService.deleteLocation(id, mode);
    }

    // =========================================================================
    // 2.2 - 2.4 Stock Items, PartStockSummary & Atomic Operations
    // =========================================================================

    @GetMapping("/stock-items")
    @PreAuthorize("hasAuthority('STOCK:VIEW') and (!#costMissing or hasAnyAuthority('STOCK:COST', 'FINANCE:VIEW'))")
    public Page<StockService.StockItemView> searchStockItems(
            @RequestParam(required = false) UUID partId,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(defaultValue = "true") boolean includeSublocations,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String batchCode,
            @RequestParam(required = false) String serialNumber,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean inWarehouseOnly,
            @RequestParam(required = false) Boolean building,
            @RequestParam(required = false) Boolean shippedOnly,
            @RequestParam(defaultValue = "false") boolean costMissing,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort
    ) {
        StockService.StockSearchFilter filter = new StockService.StockSearchFilter(
                partId, locationId, includeSublocations, status, batchCode, serialNumber, q, inWarehouseOnly, building, shippedOnly, costMissing
        );
        return stockService.searchStockItems(
                filter,
                PaginationUtils.pageable(page, size, 200, sort,
                        Map.of("quantity", "quantity", "status", "status", "serialNumber", "serialNumber", "batchCode", "batchCode", "expiryDate", "expiryDate", "createdAt", "createdAt"),
                        Sort.by(Sort.Direction.DESC, "createdAt"))
        ).map(StockCostAccess::forCurrentUser);
    }

    @GetMapping("/stock-items/{id}")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public StockService.StockItemView getStockItem(@PathVariable UUID id) {
        return StockCostAccess.forCurrentUser(stockService.getStockItem(id));
    }

    @PostMapping("/stock-items")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('STOCK:CREATE') and (#command.purchasePrice() == null or hasAuthority('STOCK:COST'))")
    public StockService.StockItemView createStock(
            @Valid @RequestBody StockService.CreateStockCommand command
    ) {
        return StockCostAccess.forCurrentUser(stockService.createStock(command));
    }

    @PostMapping("/stock-items/{id}/count")
    @PreAuthorize("hasAuthority('STOCK:UPDATE') and (#command.unitCost() == null or hasAuthority('STOCK:COST'))")
    public StockService.StockItemView countStock(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.StockQuantityOperationCommand command
    ) {
        return StockCostAccess.forCurrentUser(stockService.countStock(id, command));
    }

    @PostMapping("/stock-items/{id}/add")
    @PreAuthorize("hasAuthority('STOCK:UPDATE') and (#command.unitCost() == null or hasAuthority('STOCK:COST'))")
    public StockService.StockItemView addStock(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.StockQuantityOperationCommand command
    ) {
        return StockCostAccess.forCurrentUser(stockService.addStock(id, command));
    }

    @PostMapping("/stock-items/{id}/remove")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    public StockService.StockItemView removeStock(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.StockQuantityOperationCommand command
    ) {
        return StockCostAccess.forCurrentUser(stockService.removeStock(id, command));
    }

    @PostMapping("/stock-items/{id}/transfer")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    public StockService.StockItemView transferStock(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.TransferStockCommand command
    ) {
        return StockCostAccess.forCurrentUser(stockService.transferStock(id, command));
    }

    @PostMapping("/stock-items/{id}/split")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    public StockService.StockItemView splitStock(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.SplitStockCommand command
    ) {
        return StockCostAccess.forCurrentUser(stockService.splitStock(id, command));
    }

    @PostMapping("/stock-items/merge")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    public StockService.StockItemView mergeStock(
            @Valid @RequestBody StockService.MergeStockCommand command
    ) {
        return StockCostAccess.forCurrentUser(stockService.mergeStock(command));
    }

    @PostMapping("/stock-items/{id}/correct-cost")
    @PreAuthorize("hasAuthority('STOCK:COST')")
    public StockService.StockItemView correctCost(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.ChangeStockCostCommand command
    ) {
        return stockService.correctCost(id, command);
    }

    @GetMapping("/stock/missing-costs")
    @PreAuthorize("hasAuthority('STOCK:COST')")
    public List<MissingStockCostService.MissingCostPartView> listMissingCosts() {
        return missingCostService.listMissingCosts();
    }

    @PostMapping("/stock/missing-costs")
    @PreAuthorize("hasAuthority('STOCK:COST')")
    public MissingStockCostService.EnterMissingCostsResult enterMissingCosts(
            @Valid @RequestBody MissingStockCostService.EnterMissingCostsCommand command
    ) {
        return missingCostService.enterMissingCosts(command, StockCostAccess.canEditParts());
    }

    @PostMapping("/stock-items/{id}/write-down")
    @PreAuthorize("hasAuthority('STOCK:COST')")
    public StockService.StockItemView writeDown(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.ChangeStockCostCommand command
    ) {
        return stockService.writeDown(id, command);
    }

    @PostMapping("/stock-items/{id}/serialize")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    @RequiresFeature(Feature.SERIAL_TRACKING)
    public List<StockService.StockItemView> serializeStock(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.SerializeStockCommand command
    ) {
        return stockService.serializeStock(id, command).stream().map(StockCostAccess::forCurrentUser).toList();
    }

    @PostMapping("/stock-items/{id}/status")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    public StockService.StockItemView updateStockStatus(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.UpdateStockStatusCommand command
    ) {
        return StockCostAccess.forCurrentUser(stockService.updateStockStatus(id, command.status(), command.resolvedLocationId(), command.notes()));
    }

    @GetMapping("/stock-items/{id}/tracking")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public Page<StockService.StockTrackingView> listTrackingHistory(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return stockService.listTrackingHistory(id, PaginationUtils.pageable(page, size, 100, Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @GetMapping("/parts/{partId}/tracking")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public Page<StockService.StockTrackingView> listPartTrackingHistory(
            @PathVariable UUID partId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return stockService.listPartTrackingHistory(partId, PaginationUtils.pageable(page, size, 100, Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @GetMapping("/parts/{partId}/stock-summary")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public StockService.StockSummaryView getPartStockSummary(@PathVariable UUID partId) {
        return stockService.getPartStockSummary(partId);
    }

    @GetMapping("/parts/{partId}/cost-figures")
    @PreAuthorize("hasAnyAuthority('STOCK:COST', 'FINANCE:VIEW')")
    public PartCostFiguresService.PartCostFiguresView getPartCostFigures(@PathVariable UUID partId) {
        return costFiguresService.getFigures(partId);
    }

    @GetMapping("/parts/{partId}/quick-summary")
    @PreAuthorize("hasAnyAuthority('PART:VIEW', 'STOCK:VIEW', 'COMPANY:VIEW', 'ORDER:VIEW')")
    public PartQuickSummaryService.PartQuickSummaryView getPartQuickSummary(
            @PathVariable UUID partId,
            @RequestParam(required = false) UUID supplierPartId,
            @RequestParam(required = false) UUID supplierId,
            @RequestParam(required = false) UUID stockItemId,
            @RequestParam(required = false) BigDecimal quantity
    ) {
        return quickSummaryService.getQuickSummary(partId, supplierPartId, supplierId, stockItemId, quantity);
    }

    @IdempotencyExempt(reason = "Read-only batch lookup exposed via POST because of the request body size")
    @PostMapping("/stock/summaries")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public Map<UUID, StockService.StockSummaryView> getBatchStockSummaries(
            @RequestBody BatchSummariesRequest request
    ) {
        return stockService.getStockSummariesForParts(request != null ? request.partIds() : List.of());
    }

    @GetMapping("/stock/valuation")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public StockValuationService.StockValuationView stockValuation() {
        return valuationService.currentValue();
    }

    @GetMapping("/stock/valuation/items")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public List<StockValuationService.PartValueView> stockValuationByItem() {
        return valuationService.valueByPart();
    }

    @GetMapping("/stock/movements")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    public Page<StockService.StockMovementView> listMovements(
            @RequestParam LocalDate from,
            @RequestParam LocalDate to,
            @RequestParam(required = false) UUID partId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size
    ) {
        return stockService.listMovements(from, to, partId, PaginationUtils.pageable(page, size, 100, Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @PostMapping("/stock/reconcile")
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    public StockReconciliationJob.ReconciliationReport reconcileStock() {
        return reconciliationJob.reconcileCurrentTenant();
    }

    // =========================================================================
    // 2.5 Quality Control (Test Templates & Test Results)
    // =========================================================================

    @GetMapping("/parts/{partId}/test-templates")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    @RequiresFeature(Feature.QUALITY_TESTS)
    public List<StockService.PartTestTemplateView> listTestTemplates(@PathVariable UUID partId) {
        return stockService.listTestTemplates(partId);
    }

    @PostMapping("/parts/{partId}/test-templates")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('STOCK:CREATE')")
    @RequiresFeature(Feature.QUALITY_TESTS)
    public StockService.PartTestTemplateView createTestTemplate(
            @PathVariable UUID partId,
            @Valid @RequestBody StockService.CreateTestTemplateCommand command
    ) {
        return stockService.createTestTemplate(partId, command);
    }

    @GetMapping("/stock-items/{id}/test-results")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    @RequiresFeature(Feature.QUALITY_TESTS)
    public Page<StockService.StockItemTestResultView> listTestResults(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return stockService.listTestResults(id, PaginationUtils.pageable(page, size, 100, Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @PostMapping("/stock-items/{id}/test-results")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('STOCK:UPDATE')")
    @RequiresFeature(Feature.QUALITY_TESTS)
    public StockService.StockItemTestResultView recordTestResult(
            @PathVariable UUID id,
            @Valid @RequestBody StockService.RecordTestResultCommand command
    ) {
        return stockService.recordTestResult(id, command);
    }

    // =========================================================================
    // 2.6 Barcodes & Scan Resolver
    // =========================================================================

    @IdempotencyExempt(reason = "Read-only barcode resolution exposed via POST")
    @PostMapping("/barcode/scan")
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    @RequiresFeature(Feature.BARCODES)
    public BarcodeService.ScanResolutionResult resolveScan(@RequestBody BarcodeScanRequest request) {
        return barcodeService.resolveScan(request != null ? request.barcode() : "");
    }

    @GetMapping(value = "/barcode/image", produces = MediaType.IMAGE_PNG_VALUE)
    @PreAuthorize("hasAuthority('STOCK:VIEW')")
    @RequiresFeature(Feature.BARCODES)
    public ResponseEntity<byte[]> generateBarcodeImage(
            @RequestParam String code,
            @RequestParam(defaultValue = "QR_CODE") String format,
            @RequestParam(defaultValue = "180") int width,
            @RequestParam(defaultValue = "180") int height
    ) {
        byte[] png = barcodeService.generateBarcodePng(code, format, width, height);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(png);
    }
}
