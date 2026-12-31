package com.ims.stock.application;

import com.ims.stock.domain.model.*;
import com.ims.stock.infrastructure.persistence.*;
import com.ims.shared.exception.*;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditContext;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.StockCostAuditEntry;
import com.ims.common.audit.WarehouseConfigAuditEntry;
import com.ims.common.audit.snapshot.StockCostSnapshots.StockCostSnapshot;
import com.ims.common.audit.snapshot.WarehouseConfigSnapshots.PartTestTemplateSnapshot;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.stock.spi.StockReservationPort;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiresFeature(Feature.STOCK)
public class StockService {

    public record StockSummaryView(
            UUID partId,
            BigDecimal inStock,
            BigDecimal allocatedToBuilds,
            BigDecimal allocatedToSales,
            BigDecimal availableStock,
            BigDecimal onOrder,
            BigDecimal inProduction
    ) {}

    public record StockItemView(
            UUID id,
            UUID partId,
            String partIpn,
            String partName,
            String partUnit,
            boolean partTrackable,
            UUID locationId,
            String locationName,
            String locationPathString,
            UUID parentItemId,
            UUID installedInId,
            UUID customerId,
            BigDecimal quantity,
            String serialNumber,
            String batchCode,
            String status,
            LocalDate expiryDate,
            BigDecimal purchasePrice,
            String currency,
            String packaging,
            boolean building,
            String customBarcode,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record StockTrackingView(
            UUID id,
            UUID stockItemId,
            UUID partId,
            String trackingType,
            BigDecimal quantityDelta,
            BigDecimal quantityAfter,
            UUID locationId,
            String locationPathString,
            String notes,
            UUID userId,
            Instant createdAt
    ) {}

    public record PartTestTemplateView(
            UUID id,
            UUID partId,
            String testName,
            String description,
            boolean required,
            boolean requiresValue,
            boolean requiresAttachment,
            Instant createdAt
    ) {}

    public record StockItemTestResultView(
            UUID id,
            UUID stockItemId,
            UUID templateId,
            String testName,
            boolean passed,
            String value,
            String notes,
            UUID attachmentId,
            UUID testedBy,
            Instant createdAt
    ) {}

    public record CreateStockCommand(
            @NotNull(message = "partId is required") UUID partId,
            UUID locationId,
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @Size(max = 100) String serialNumber,
            @Size(max = 100) String batchCode,
            @Size(max = 32) String status,
            LocalDate expiryDate,
            @PositiveOrZero(message = "purchasePrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal purchasePrice,
            @Size(min = 3, max = 3) String currency,
            @Size(max = 120) String packaging,
            Boolean building,
            @Size(max = 128) String customBarcode,
            @Size(max = 500) String notes
    ) {}

    public record StockQuantityOperationCommand(
            @NotNull(message = "quantity is required")
            @PositiveOrZero(message = "quantity must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @PositiveOrZero(message = "unitCost must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitCost,
            @Size(max = 500) String notes
    ) {
        public StockQuantityOperationCommand(BigDecimal quantity, String notes) {
            this(quantity, null, notes);
        }
    }

    public record TransferStockCommand(
            @NotNull(message = "targetLocationId is required") UUID targetLocationId,
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @Size(max = 500) String notes
    ) {}

    public record SplitStockCommand(
            @NotNull(message = "splitQuantity is required")
            @Positive(message = "splitQuantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal splitQuantity,
            UUID targetLocationId,
            @Size(max = 100) String batchCode,
            @Size(max = 500) String notes
    ) {}

    public record MergeStockCommand(
            @NotEmpty(message = "stockItemIds is required")
            @Size(min = 2, message = "At least 2 stock items are required to merge")
            List<@NotNull UUID> stockItemIds,
            UUID targetLocationId,
            @Size(max = 500) String notes
    ) {}

    public record ChangeStockCostCommand(
            @NotNull(message = "unitCost is required (enter 0 only if the goods were free)")
            @PositiveOrZero(message = "unitCost must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitCost,
            @NotBlank(message = "reason is required") @Size(max = 500) String reason
    ) {}

    public record SerializeStockCommand(
            @NotEmpty(message = "serialNumbers is required")
            List<@NotBlank @Size(max = 100) String> serialNumbers,
            UUID targetLocationId,
            @Size(max = 500) String notes
    ) {}

    public record UpdateStockStatusCommand(
            @NotBlank(message = "status is required") @Size(max = 32) String status,
            UUID targetLocationId,
            UUID locationId,
            @Size(max = 500) String notes
    ) {
        public UUID resolvedLocationId() {
            return targetLocationId != null ? targetLocationId : locationId;
        }
    }

    public record CreateTestTemplateCommand(
            @NotBlank(message = "testName is required") @Size(max = 150) String testName,
            @Size(max = 500) String description,
            Boolean required,
            Boolean requiresValue,
            Boolean requiresAttachment
    ) {}

    public record RecordTestResultCommand(
            UUID templateId,
            @Size(max = 150) String testName,
            @NotNull(message = "passed is required") Boolean passed,
            @Size(max = 500) String value,
            @Size(max = 500) String notes,
            UUID attachmentId
    ) {}

    public record StockSearchFilter(
            UUID partId,
            UUID locationId,
            boolean includeSublocations,
            String status,
            String batchCode,
            String serialNumber,
            String q,
            Boolean inWarehouseOnly,
            Boolean building,
            Boolean shippedOnly,
            Boolean costMissing
    ) {
        public StockSearchFilter(
                UUID partId,
                UUID locationId,
                boolean includeSublocations,
                String status,
                String batchCode,
                String serialNumber,
                String q,
                Boolean inWarehouseOnly
        ) {
            this(partId, locationId, includeSublocations, status, batchCode, serialNumber, q, inWarehouseOnly, null, null, null);
        }

        public StockSearchFilter(
                UUID partId,
                UUID locationId,
                boolean includeSublocations,
                String status,
                String batchCode,
                String serialNumber,
                String q
        ) {
            this(partId, locationId, includeSublocations, status, batchCode, serialNumber, q, null, null, null, null);
        }
    }

    private final StockItemRepository stockItemRepository;
    private final StockLocationRepository locationRepository;
    private final StockLocationService locationService;
    private final StockItemTrackingRepository trackingRepository;
    private final PartStockSummaryRepository summaryRepository;
    private final PartTestTemplateRepository testTemplateRepository;
    private final StockItemTestResultRepository testResultRepository;
    private final StockDeltaAccumulator deltaAccumulator;
    private final CatalogReadPort catalogReadPort;
    private final EntitlementFacade EntitlementFacade;
    private final AuditRecorder auditRecorder;
    private final CurrencyConversionPort currencyConversionPort;
    private final List<StockReservationPort> reservationPorts;

    public StockService(
            StockItemRepository stockItemRepository,
            StockLocationRepository locationRepository,
            StockLocationService locationService,
            StockItemTrackingRepository trackingRepository,
            PartStockSummaryRepository summaryRepository,
            PartTestTemplateRepository testTemplateRepository,
            StockItemTestResultRepository testResultRepository,
            StockDeltaAccumulator deltaAccumulator,
            CatalogReadPort catalogReadPort,
            EntitlementFacade EntitlementFacade,
            AuditRecorder auditRecorder
    ) {
        this(stockItemRepository, locationRepository, locationService, trackingRepository, summaryRepository,
                testTemplateRepository, testResultRepository, deltaAccumulator, catalogReadPort,
                EntitlementFacade, auditRecorder, null, List.of());
    }

    @Autowired
    public StockService(
            StockItemRepository stockItemRepository,
            StockLocationRepository locationRepository,
            StockLocationService locationService,
            StockItemTrackingRepository trackingRepository,
            PartStockSummaryRepository summaryRepository,
            PartTestTemplateRepository testTemplateRepository,
            StockItemTestResultRepository testResultRepository,
            StockDeltaAccumulator deltaAccumulator,
            CatalogReadPort catalogReadPort,
            EntitlementFacade EntitlementFacade,
            AuditRecorder auditRecorder,
            CurrencyConversionPort currencyConversionPort,
            List<StockReservationPort> reservationPorts
    ) {
        this.stockItemRepository = stockItemRepository;
        this.locationRepository = locationRepository;
        this.locationService = locationService;
        this.trackingRepository = trackingRepository;
        this.summaryRepository = summaryRepository;
        this.testTemplateRepository = testTemplateRepository;
        this.testResultRepository = testResultRepository;
        this.deltaAccumulator = deltaAccumulator;
        this.catalogReadPort = catalogReadPort;
        this.EntitlementFacade = EntitlementFacade;
        this.auditRecorder = auditRecorder;
        this.currencyConversionPort = currencyConversionPort;
        this.reservationPorts = reservationPorts;
    }

    // =========================================================================
    // Stock Search & PartStockSummary Queries
    // =========================================================================

    @Transactional(readOnly = true)
    public Page<StockItemView> searchStockItems(StockSearchFilter filter, Pageable pageable) {
        final String subtreePrefix;
        if (filter.locationId() != null && filter.includeSublocations()) {
            StockLocation loc = locationService.requireLocation(filter.locationId());
            subtreePrefix = loc.getPath();
        } else if (filter.locationId() != null) {
            locationService.requireLocation(filter.locationId());
            subtreePrefix = null;
        } else {
            subtreePrefix = null;
        }

        Specification<StockItem> spec = (root, query, cb) -> {
            List<Predicate> preds = new ArrayList<>();
            preds.add(cb.greaterThan(root.get("quantity"), BigDecimal.ZERO));

            if (filter.partId() != null) {
                preds.add(cb.equal(root.get("partId"), filter.partId()));
            }
            if (Boolean.TRUE.equals(filter.inWarehouseOnly())) {
                preds.add(cb.isNull(root.get("customerId")));
                preds.add(cb.isNull(root.get("installedInId")));
            }
            if (filter.building() != null) {
                preds.add(cb.equal(root.get("building"), filter.building()));
            }
            if (Boolean.TRUE.equals(filter.shippedOnly())) {
                preds.add(cb.isNotNull(root.get("customerId")));
            }
            if (Boolean.TRUE.equals(filter.costMissing())) {
                preds.add(cb.isNull(root.get("purchasePrice")));
                preds.add(cb.notEqual(root.get("status"), StockItem.Status.RETURNED.name()));
            }

            if (filter.locationId() != null) {
                if (filter.includeSublocations() && subtreePrefix != null && query != null) {
                    Subquery<UUID> locSub = query.subquery(UUID.class);
                    Root<StockLocation> locRoot = locSub.from(StockLocation.class);
                    locSub.select(locRoot.get("id"))
                            .where(cb.isTrue(cb.function(
                                    "ltree_descendant",
                                    Boolean.class,
                                    locRoot.get("path"),
                                    cb.literal(subtreePrefix)
                            )));
                    preds.add(root.get("locationId").in(locSub));
                } else {
                    preds.add(cb.equal(root.get("locationId"), filter.locationId()));
                }
            }

            if (filter.status() != null && !filter.status().isBlank()) {
                preds.add(cb.equal(root.get("status"), filter.status().trim().toUpperCase(Locale.ROOT)));
            }
            if (filter.batchCode() != null && !filter.batchCode().isBlank()) {
                preds.add(cb.like(cb.lower(cb.coalesce(root.get("batchCode"), "")),
                        "%" + filter.batchCode().trim().toLowerCase(Locale.ROOT) + "%"));
            }
            if (filter.serialNumber() != null && !filter.serialNumber().isBlank()) {
                preds.add(cb.like(cb.lower(cb.coalesce(root.get("serialNumber"), "")),
                        "%" + filter.serialNumber().trim().toLowerCase(Locale.ROOT) + "%"));
            }
            if (filter.q() != null && !filter.q().isBlank()) {
                String pat = "%" + filter.q().trim().toLowerCase(Locale.ROOT) + "%";
                List<Predicate> qPreds = new ArrayList<>();
                qPreds.add(cb.like(cb.lower(cb.coalesce(root.get("batchCode"), "")), pat));
                qPreds.add(cb.like(cb.lower(cb.coalesce(root.get("serialNumber"), "")), pat));
                qPreds.add(cb.like(cb.lower(cb.coalesce(root.get("customBarcode"), "")), pat));
                if (query != null) {
                    Subquery<UUID> partSub = query.subquery(UUID.class);
                    Root<com.ims.catalog.domain.model.Part> partRoot =
                            partSub.from(com.ims.catalog.domain.model.Part.class);
                    partSub.select(partRoot.get("id"))
                            .where(
                                    cb.equal(partRoot.get("id"), root.get("partId")),
                                    cb.or(
                                            cb.like(cb.lower(partRoot.get("ipn")), pat),
                                            cb.like(cb.lower(partRoot.get("name")), pat)
                                    )
                            );
                    qPreds.add(cb.exists(partSub));
                }
                preds.add(cb.or(qPreds.toArray(new Predicate[0])));
            }
            return cb.and(preds.toArray(new Predicate[0]));
        };

        Page<StockItem> page = stockItemRepository.findAll(spec, pageable);
        return enrichStockPage(page);
    }

    @Transactional(readOnly = true)
    public StockItemView getStockItem(UUID id) {
        StockItem item = requireStockItem(id);
        return enrichSingleStockItem(item);
    }

    @Transactional(readOnly = true)
    public StockSummaryView getPartStockSummary(UUID partId) {
        catalogReadPort.requirePartSummary(partId);
        PartStockSummary own = summaryRepository.findByPartId(partId).orElse(null);

        BigDecimal inStock = own != null ? own.getInStock() : BigDecimal.ZERO;
        BigDecimal builds = own != null ? own.getAllocatedToBuilds() : BigDecimal.ZERO;
        BigDecimal sales = own != null ? own.getAllocatedToSales() : BigDecimal.ZERO;
        BigDecimal onOrder = own != null ? own.getOnOrder() : BigDecimal.ZERO;
        BigDecimal inProd = own != null ? own.getInProduction() : BigDecimal.ZERO;

        // Roll up variant stock totals onto template parts at read time
        List<UUID> variantIds = catalogReadPort.listVariantIds(partId);
        if (!variantIds.isEmpty()) {
            for (PartStockSummary vs : summaryRepository.findByPartIdIn(variantIds)) {
                inStock = inStock.add(vs.getInStock());
                builds = builds.add(vs.getAllocatedToBuilds());
                sales = sales.add(vs.getAllocatedToSales());
                onOrder = onOrder.add(vs.getOnOrder());
                inProd = inProd.add(vs.getInProduction());
            }
        }

        BigDecimal available = inStock.subtract(builds).subtract(sales).max(BigDecimal.ZERO);
        return new StockSummaryView(partId, inStock, builds, sales, available, onOrder, inProd);
    }

    @Transactional(readOnly = true)
    public Map<UUID, StockSummaryView> getStockSummariesForParts(Collection<UUID> partIds) {
        Map<UUID, StockSummaryView> result = new LinkedHashMap<>();
        if (partIds == null || partIds.isEmpty()) {
            return result;
        }
        if (partIds.size() > 500) {
            throw new ValidationException("Cannot query more than 500 part summaries in a single request");
        }
        Map<UUID, PartStockSummary> byPartId = new HashMap<>();
        for (PartStockSummary s : summaryRepository.findByPartIdIn(partIds)) {
            byPartId.put(s.getPartId(), s);
        }
        for (UUID partId : partIds) {
            PartStockSummary s = byPartId.get(partId);
            if (s != null) {
                result.put(partId, new StockSummaryView(
                        partId,
                        s.getInStock(),
                        s.getAllocatedToBuilds(),
                        s.getAllocatedToSales(),
                        s.getAvailableStock(),
                        s.getOnOrder(),
                        s.getInProduction()
                ));
            } else {
                result.put(partId, new StockSummaryView(
                        partId,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO
                ));
            }
        }
        return result;
    }

    // =========================================================================
    // 2.4 Atomic Stock Operations (Row-locked & Delta-batched)
    // =========================================================================

    @Transactional
    public StockItemView createStock(CreateStockCommand cmd) {
        if (cmd.partId() == null) {
            throw new ValidationException("partId is required");
        }
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(cmd.partId());
        if (part.isService()) {
            throw new BusinessRuleException("SERVICE_CANNOT_HOLD_STOCK: '" + part.ipn() + "' is a service and cannot hold stock");
        }

        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("Stock quantity must be positive");
        }

        // Domain Rule: StockLocation with structural = true cannot hold StockItems directly
        if (cmd.locationId() != null) {
            StockLocation location = locationService.requireLocation(cmd.locationId());
            if (location.isStructural()) {
                throw new BusinessRuleException("STRUCTURAL_LOCATION_FORBIDS_STOCK: Cannot store stock directly in structural location '" + location.getName() + "'"
                );
            }
        }

        deltaAccumulator.ensureSummaryRowExists(part.id());

        String serial = cmd.serialNumber() != null && !cmd.serialNumber().isBlank() ? cmd.serialNumber().trim() : null;
        if (serial != null) {
            EntitlementFacade.requireFeature(Feature.SERIAL_TRACKING);
            if (!part.trackable()) {
                throw new BusinessRuleException("PART_NOT_TRACKABLE: Cannot assign serial number to untracked part '" + part.ipn() + "'"
                );
            }
            if (cmd.quantity().compareTo(BigDecimal.ONE) != 0) {
                throw new BusinessRuleException("SERIALIZED_STOCK_QUANTITY_MUST_BE_ONE: Serialized stock items must have quantity == 1"
                );
            }
            summaryRepository.findByPartIdForUpdate(part.id());
            if (stockItemRepository.existsByPartIdAndSerialNumberIgnoreCase(part.id(), serial)) {
                throw new ConflictException("Serial number '" + serial + "' already exists for part '" + part.ipn() + "'"
                );
            }
        }

        StockItem item = new StockItem();
        item.setPartId(part.id());
        item.setLocationId(cmd.locationId());
        item.setQuantity(cmd.quantity());
        item.setSerialNumber(serial);
        item.setBatchCode(cmd.batchCode() != null && !cmd.batchCode().isBlank() ? cmd.batchCode().trim() : null);
        item.setStatus(cmd.status() != null && !cmd.status().isBlank() ? cmd.status().trim().toUpperCase(Locale.ROOT) : StockItem.Status.OK.name());
        item.setExpiryDate(cmd.expiryDate());
        item.setPurchasePrice(cmd.purchasePrice());
        if (currencyConversionPort != null) {
            String resolvedCurrency = currencyConversionPort.requireTenantBaseCurrency(cmd.currency());
            item.setCurrency(cmd.purchasePrice() != null || (cmd.currency() != null && !cmd.currency().isBlank())
                    ? resolvedCurrency
                    : null);
        } else {
            item.setCurrency(cmd.currency() != null && !cmd.currency().isBlank() ? cmd.currency().trim().toUpperCase(Locale.ROOT) : null);
        }
        item.setPackaging(cmd.packaging());
        item.setBuilding(Boolean.TRUE.equals(cmd.building()));
        item.setCustomBarcode(cmd.customBarcode() != null && !cmd.customBarcode().isBlank() ? cmd.customBarcode().trim() : null);

        StockItem saved = stockItemRepository.saveAndFlush(item);
        recordTracking(saved, "CREATED", saved.getQuantity(), saved.getQuantity(), saved.getLocationId(), cmd.notes());

        if (saved.countsTowardInStock()) {
            deltaAccumulator.addInStockDelta(saved.getPartId(), saved.getQuantity());
        } else if (saved.isBuilding()) {
            deltaAccumulator.addInProductionDelta(saved.getPartId(), saved.getQuantity());
        }

        return enrichSingleStockItem(saved);
    }

    @Transactional
    public StockItemView countStock(UUID stockItemId, StockQuantityOperationCommand cmd) {
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) < 0) {
            throw new ValidationException("Counted quantity cannot be negative");
        }
        StockItem item = requireStockItemForUpdate(stockItemId);
        if (item.getSerialNumber() != null
                && cmd.quantity().compareTo(BigDecimal.ZERO) != 0
                && cmd.quantity().compareTo(BigDecimal.ONE) != 0) {
            throw new BusinessRuleException("Serialized stock items can only be counted as 0 or 1"
            );
        }

        BigDecimal oldQty = item.getQuantity();
        BigDecimal delta = cmd.quantity().subtract(oldQty);
        Optional<StockCostSnapshot> costBefore = applyCostOfAddedUnits(item, delta, cmd.unitCost());
        item.setQuantity(cmd.quantity());
        StockItem saved = stockItemRepository.saveAndFlush(item);

        costBefore.ifPresent(before -> auditRecorder.record(StockCostAuditEntry.addedUnits(before, toCostSnapshot(saved), delta, cmd.unitCost())));
        recordTracking(saved, "COUNTED", delta, saved.getQuantity(), saved.getLocationId(), cmd.notes());
        if (saved.countsTowardInStock() && delta.compareTo(BigDecimal.ZERO) != 0) {
            deltaAccumulator.addInStockDelta(saved.getPartId(), delta);
        }
        return enrichSingleStockItem(saved);
    }

    @Transactional
    public StockItemView addStock(UUID stockItemId, StockQuantityOperationCommand cmd) {
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("Added quantity must be positive");
        }
        StockItem item = requireStockItemForUpdate(stockItemId);
        if (item.getSerialNumber() != null) {
            throw new BusinessRuleException("Cannot add quantity to a serialized stock item"
            );
        }

        BigDecimal newQty = item.getQuantity().add(cmd.quantity());
        Optional<StockCostSnapshot> costBefore = applyCostOfAddedUnits(item, cmd.quantity(), cmd.unitCost());
        item.setQuantity(newQty);
        StockItem saved = stockItemRepository.saveAndFlush(item);

        costBefore.ifPresent(before -> auditRecorder.record(StockCostAuditEntry.addedUnits(before, toCostSnapshot(saved), cmd.quantity(), cmd.unitCost())));
        recordTracking(saved, "ADDED", cmd.quantity(), newQty, saved.getLocationId(), cmd.notes());
        if (saved.countsTowardInStock()) {
            deltaAccumulator.addInStockDelta(saved.getPartId(), cmd.quantity());
        }
        return enrichSingleStockItem(saved);
    }

    /**
     * Units added to a lot have the lot's own cost unless the user enters another one, which gives the lot
     * a weighted average. Returns the state before the change when the lot's cost changed.
     */
    private Optional<StockCostSnapshot> applyCostOfAddedUnits(StockItem item, BigDecimal addedQuantity, BigDecimal unitCost) {
        if (unitCost == null) {
            return Optional.empty();
        }
        if (addedQuantity.signum() <= 0) {
            throw new BusinessRuleException("A unit cost can be entered only when the quantity increases");
        }
        BigDecimal quantity = item.getQuantity();
        BigDecimal current = item.getPurchasePrice();
        if (quantity.signum() > 0 && current == null) {
            throw new BusinessRuleException("STOCK_COST_UNKNOWN: Enter the unit cost of the existing stock before adding units at a different cost");
        }
        BigDecimal newCost = quantity.signum() > 0
                ? quantity.multiply(current).add(addedQuantity.multiply(unitCost))
                        .divide(quantity.add(addedQuantity), 6, RoundingMode.HALF_UP)
                : unitCost;
        if (current != null && current.compareTo(newCost) == 0) {
            return Optional.empty();
        }
        StockCostSnapshot before = toCostSnapshot(item);
        setCost(item, newCost);
        return Optional.of(before);
    }

    @Transactional
    public StockItemView removeStock(UUID stockItemId, StockQuantityOperationCommand cmd) {
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("Removed quantity must be positive");
        }
        StockItem item = requireStockItemForUpdate(stockItemId);
        if (cmd.unitCost() != null) {
            throw new BusinessRuleException("A unit cost can be entered only when the quantity increases");
        }
        if (item.getQuantity().compareTo(cmd.quantity()) < 0) {
            throw new BusinessRuleException("INSUFFICIENT_STOCK_QUANTITY: Cannot remove " + cmd.quantity() + " from item with quantity " + item.getQuantity()
            );
        }

        BigDecimal newQty = item.getQuantity().subtract(cmd.quantity());
        item.setQuantity(newQty);
        StockItem saved = stockItemRepository.saveAndFlush(item);

        recordTracking(saved, "REMOVED", cmd.quantity().negate(), newQty, saved.getLocationId(), cmd.notes());
        if (saved.countsTowardInStock()) {
            deltaAccumulator.addInStockDelta(saved.getPartId(), cmd.quantity().negate());
        }
        return enrichSingleStockItem(saved);
    }

    /**
     * Transfers a stock item (or partial quantity, automatically splitting into a child item) to targetLocationId.
     */
    @Transactional
    public StockItemView transferStock(UUID stockItemId, TransferStockCommand cmd) {
        if (cmd.targetLocationId() == null) {
            throw new ValidationException("targetLocationId is required");
        }
        StockLocation targetLocation = locationService.requireLocation(cmd.targetLocationId());
        if (targetLocation.isStructural()) {
            throw new BusinessRuleException("STRUCTURAL_LOCATION_FORBIDS_STOCK: Cannot transfer stock into structural location '" + targetLocation.getName() + "'"
            );
        }

        StockItem item = requireStockItemForUpdate(stockItemId);
        BigDecimal transferQty = cmd.quantity() != null ? cmd.quantity() : item.getQuantity();
        if (transferQty.compareTo(BigDecimal.ZERO) <= 0 || transferQty.compareTo(item.getQuantity()) > 0) {
            throw new BusinessRuleException("Transfer quantity must be between 0 and " + item.getQuantity()
            );
        }

        if (transferQty.compareTo(item.getQuantity()) == 0) {
            item.setLocationId(targetLocation.getId());
            StockItem saved = stockItemRepository.saveAndFlush(item);
            recordTracking(saved, "TRANSFERRED", BigDecimal.ZERO, saved.getQuantity(), targetLocation.getId(), cmd.notes());
            return enrichSingleStockItem(saved);
        }

        // Auto partial split + transfer
        return splitStock(stockItemId, new SplitStockCommand(
                transferQty,
                targetLocation.getId(),
                item.getBatchCode(),
                cmd.notes() != null ? cmd.notes() : "Partial transfer split"
        ));
    }

    @Transactional
    public StockItemView splitStock(UUID stockItemId, SplitStockCommand cmd) {
        if (cmd.splitQuantity() == null || cmd.splitQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("splitQuantity must be positive");
        }
        StockItem parent = requireStockItemForUpdate(stockItemId);
        if (parent.getSerialNumber() != null) {
            throw new BusinessRuleException("Cannot split a serialized stock item");
        }
        if (cmd.splitQuantity().compareTo(parent.getQuantity()) >= 0) {
            throw new BusinessRuleException("splitQuantity must be strictly less than current quantity (" + parent.getQuantity() + ")"
            );
        }

        UUID destLocationId = cmd.targetLocationId() != null ? cmd.targetLocationId() : parent.getLocationId();
        if (destLocationId != null) {
            StockLocation destLoc = locationService.requireLocation(destLocationId);
            if (destLoc.isStructural()) {
                throw new BusinessRuleException("STRUCTURAL_LOCATION_FORBIDS_STOCK: Cannot place split stock in structural location"
                );
            }
        }

        BigDecimal remaining = parent.getQuantity().subtract(cmd.splitQuantity());
        parent.setQuantity(remaining);
        stockItemRepository.saveAndFlush(parent);
        recordTracking(parent, "SPLIT_FROM", cmd.splitQuantity().negate(), remaining, parent.getLocationId(), cmd.notes());

        StockItem child = new StockItem();
        child.setPartId(parent.getPartId());
        child.setLocationId(destLocationId);
        child.setParentItemId(parent.getId());
        child.setQuantity(cmd.splitQuantity());
        child.setBatchCode(cmd.batchCode() != null && !cmd.batchCode().isBlank() ? cmd.batchCode().trim() : parent.getBatchCode());
        child.setStatus(parent.getStatus());
        child.setExpiryDate(parent.getExpiryDate());
        child.setPurchasePrice(parent.getPurchasePrice());
        child.setCurrency(parent.getCurrency());
        child.setPackaging(parent.getPackaging());

        StockItem savedChild = stockItemRepository.saveAndFlush(child);
        recordTracking(savedChild, "SPLIT_CHILD", cmd.splitQuantity(), cmd.splitQuantity(), destLocationId, cmd.notes());

        // Net delta is 0 (-splitQty + splitQty), but record both for completeness
        if (parent.countsTowardInStock()) {
            deltaAccumulator.addInStockDelta(parent.getPartId(), cmd.splitQuantity().negate());
            deltaAccumulator.addInStockDelta(savedChild.getPartId(), cmd.splitQuantity());
        }

        return enrichSingleStockItem(savedChild);
    }

    @Transactional
    public StockItemView mergeStock(MergeStockCommand cmd) {
        if (cmd.stockItemIds() == null || cmd.stockItemIds().size() < 2) {
            throw new ValidationException("At least 2 stock items are required to merge");
        }

        // Lock rows in deterministic ascending ID order to prevent deadlocks
        List<StockItem> locked = stockItemRepository.findAllByIdInForUpdateOrderByIdAsc(cmd.stockItemIds());
        if (locked.size() != cmd.stockItemIds().stream().distinct().count()) {
            throw new ResourceNotFoundException("One or more stock items to merge were not found");
        }

        if (locked.size() < 2) {
            throw new ValidationException("At least 2 different stock items are required to merge");
        }

        StockItem primary = locked.getFirst();
        UUID partId = primary.getPartId();
        requireMergeable(locked);
        StockCostSnapshot costBefore = toCostSnapshot(primary);
        BigDecimal mergedCost = weightedAverageCost(locked);

        UUID destLocationId = cmd.targetLocationId() != null ? cmd.targetLocationId() : primary.getLocationId();
        if (destLocationId != null) {
            StockLocation destLoc = locationService.requireLocation(destLocationId);
            if (destLoc.isStructural()) {
                throw new BusinessRuleException("STRUCTURAL_LOCATION_FORBIDS_STOCK: Cannot merge stock into structural location"
                );
            }
        }

        BigDecimal addedFromOthers = BigDecimal.ZERO;
        for (int i = 1; i < locked.size(); i++) {
            StockItem donor = locked.get(i);
            BigDecimal donorQty = donor.getQuantity();
            addedFromOthers = addedFromOthers.add(donorQty);
            donor.setQuantity(BigDecimal.ZERO);
            stockItemRepository.save(donor);
            recordTracking(donor, "MERGED", donorQty.negate(), BigDecimal.ZERO, donor.getLocationId(),
                    "Merged into stock item " + primary.getId());
            if (donor.countsTowardInStock()) {
                deltaAccumulator.addInStockDelta(partId, donorQty.negate());
            }
        }

        BigDecimal newPrimaryQty = primary.getQuantity().add(addedFromOthers);
        primary.setQuantity(newPrimaryQty);
        primary.setLocationId(destLocationId);
        primary.setPurchasePrice(mergedCost);
        primary.setCurrency(mergedCurrency(locked));
        StockItem savedPrimary = stockItemRepository.saveAndFlush(primary);
        recordTracking(savedPrimary, "MERGED", addedFromOthers, newPrimaryQty, destLocationId, cmd.notes());

        if (savedPrimary.countsTowardInStock()) {
            deltaAccumulator.addInStockDelta(partId, addedFromOthers);
        }
        if (costBefore.unitCost().compareTo(mergedCost) != 0) {
            auditRecorder.record(StockCostAuditEntry.mergeCost(costBefore, toCostSnapshot(savedPrimary),
                    locked.stream().map(StockItem::getId).toList()));
        }

        return enrichSingleStockItem(savedPrimary);
    }

    private void requireMergeable(List<StockItem> items) {
        StockItem first = items.getFirst();
        for (StockItem item : items) {
            if (!item.getPartId().equals(first.getPartId())) {
                throw new BusinessRuleException("Cannot merge stock items of different parts");
            }
            if (item.getSerialNumber() != null) {
                throw new BusinessRuleException("Cannot merge serialized stock items");
            }
            if (item.getQuantity().signum() <= 0) {
                throw new BusinessRuleException("Cannot merge an empty stock item");
            }
            if (item.getCustomerId() != null) {
                throw new BusinessRuleException("Cannot merge stock held by a customer");
            }
            if (StockItem.Status.RETURNED.name().equals(item.getStatus())) {
                throw new BusinessRuleException("Cannot merge stock that was returned to a supplier");
            }
            if (item.isBuilding() || item.getInstalledInId() != null) {
                throw new BusinessRuleException("Cannot merge stock that is in production or installed in an assembly");
            }
            if (!item.getStatus().equals(first.getStatus())) {
                throw new BusinessRuleException("Cannot merge stock items with different statuses");
            }
            if (item.getPurchasePrice() == null) {
                throw new BusinessRuleException("STOCK_COST_UNKNOWN: Every stock item needs a unit cost before it can be merged");
            }
        }
        if (items.stream().map(StockItem::getCurrency).filter(Objects::nonNull).distinct().count() > 1) {
            throw new BusinessRuleException("Cannot merge stock items with costs in different currencies");
        }
        List<UUID> ids = items.stream().map(StockItem::getId).toList();
        if (reservationPorts.stream().anyMatch(p -> p.hasOpenReservation(ids))) {
            throw new BusinessRuleException("Cannot merge stock that is allocated to an open order, build, transfer, or supplier return");
        }
    }

    /** Total value divided by total quantity, so that merging does not change the value of the stock. */
    private static BigDecimal weightedAverageCost(List<StockItem> items) {
        BigDecimal quantity = BigDecimal.ZERO;
        BigDecimal value = BigDecimal.ZERO;
        for (StockItem item : items) {
            quantity = quantity.add(item.getQuantity());
            value = value.add(item.getQuantity().multiply(item.getPurchasePrice()));
        }
        return value.divide(quantity, 6, RoundingMode.HALF_UP);
    }

    private static String mergedCurrency(List<StockItem> items) {
        return items.stream().map(StockItem::getCurrency).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** Corrects a wrong cost, or enters the cost of a lot that was saved without one. */
    @Transactional
    public StockItemView correctCost(UUID stockItemId, ChangeStockCostCommand cmd) {
        StockItem item = requireStockItemForCostChange(stockItemId);
        if (item.getPurchasePrice() != null && item.getPurchasePrice().compareTo(cmd.unitCost()) == 0) {
            throw new BusinessRuleException("The new cost is the same as the current cost");
        }
        StockCostSnapshot before = toCostSnapshot(item);
        StockItem saved = saveCost(item, cmd.unitCost());
        recordTracking(saved, "COST_CORRECTED", BigDecimal.ZERO, saved.getQuantity(), saved.getLocationId(), null);
        auditRecorder.record(StockCostAuditEntry.correctCost(before, toCostSnapshot(saved), cmd.reason().trim()));
        return enrichSingleStockItem(saved);
    }

    /** Lowers the cost of stock on hand that has lost value. The original cost was right, so this is not a correction. */
    @Transactional
    public StockItemView writeDown(UUID stockItemId, ChangeStockCostCommand cmd) {
        StockItem item = requireStockItemForCostChange(stockItemId);
        if (item.getCustomerId() != null) {
            throw new BusinessRuleException("Cannot write down stock that has already been shipped to a customer");
        }
        if (item.getPurchasePrice() == null) {
            throw new BusinessRuleException("STOCK_COST_UNKNOWN: Enter the unit cost before recording a write-down");
        }
        if (cmd.unitCost().compareTo(item.getPurchasePrice()) >= 0) {
            throw new BusinessRuleException("A write-down must be lower than the current cost; use Correct cost instead");
        }
        StockCostSnapshot before = toCostSnapshot(item);
        StockItem saved = saveCost(item, cmd.unitCost());
        recordTracking(saved, "WRITTEN_DOWN", BigDecimal.ZERO, saved.getQuantity(), saved.getLocationId(), null);
        auditRecorder.record(StockCostAuditEntry.writeDown(before, toCostSnapshot(saved), cmd.reason().trim()));
        return enrichSingleStockItem(saved);
    }

    private StockItem requireStockItemForCostChange(UUID stockItemId) {
        StockItem item = requireStockItemForUpdate(stockItemId);
        if (item.getQuantity().signum() <= 0) {
            throw new BusinessRuleException("Cannot change the cost of an empty stock item");
        }
        if (StockItem.Status.RETURNED.name().equals(item.getStatus())) {
            throw new BusinessRuleException("Cannot change the cost of stock that was returned to a supplier");
        }
        return item;
    }

    private StockItem saveCost(StockItem item, BigDecimal unitCost) {
        setCost(item, unitCost);
        return stockItemRepository.saveAndFlush(item);
    }

    private void setCost(StockItem item, BigDecimal unitCost) {
        item.setPurchasePrice(unitCost);
        if (item.getCurrency() == null && currencyConversionPort != null) {
            item.setCurrency(currencyConversionPort.requireTenantBaseCurrency(null));
        }
    }

    private StockCostSnapshot toCostSnapshot(StockItem item) {
        return new StockCostSnapshot(
                item.getId(), item.getPartId(), catalogReadPort.requirePartSummary(item.getPartId()).ipn(),
                item.getBatchCode(), item.getSerialNumber(), item.getQuantity(), item.getPurchasePrice(), item.getCurrency()
        );
    }

    /**
     * Converts N units of an untracked batch StockItem into N individual serialized StockItems
     * in a single transaction with one batched PartStockSummary counter flush.
     */
    @Transactional
    @RequiresFeature(Feature.SERIAL_TRACKING)
    public List<StockItemView> serializeStock(UUID stockItemId, SerializeStockCommand cmd) {
        if (cmd.serialNumbers() == null || cmd.serialNumbers().isEmpty()) {
            throw new ValidationException("serialNumbers list must not be empty");
        }
        List<String> serials = new ArrayList<>(cmd.serialNumbers().size());
        Set<String> seenNormalizedSerials = new HashSet<>(cmd.serialNumbers().size());
        for (String rawSn : cmd.serialNumbers()) {
            String trimmed = rawSn == null ? "" : rawSn.trim();
            if (trimmed.isEmpty() || !seenNormalizedSerials.add(trimmed.toLowerCase(Locale.ROOT))) {
                throw new ValidationException("serialNumbers must be non-blank and unique");
            }
            serials.add(trimmed);
        }

        StockItem batch = requireStockItemForUpdate(stockItemId);
        if (batch.getSerialNumber() != null) {
            throw new BusinessRuleException("Stock item is already serialized");
        }

        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(batch.getPartId());
        if (!part.trackable()) {
            throw new BusinessRuleException("PART_NOT_TRACKABLE: Part '" + part.ipn() + "' must have trackable = true to serialize stock"
            );
        }

        BigDecimal countToSerialize = BigDecimal.valueOf(serials.size());
        if (batch.getQuantity().compareTo(countToSerialize) < 0) {
            throw new BusinessRuleException("Cannot serialize " + serials.size() + " items from batch with quantity " + batch.getQuantity()
            );
        }

        deltaAccumulator.ensureSummaryRowExists(part.id());
        summaryRepository.findByPartIdForUpdate(part.id());

        for (String sn : serials) {
            if (stockItemRepository.existsByPartIdAndSerialNumberIgnoreCase(part.id(), sn)) {
                throw new ConflictException("Serial number '" + sn + "' already exists for part " + part.ipn());
            }
        }

        UUID destLocationId = cmd.targetLocationId() != null ? cmd.targetLocationId() : batch.getLocationId();
        if (destLocationId != null) {
            StockLocation loc = locationService.requireLocation(destLocationId);
            if (loc.isStructural()) {
                throw new BusinessRuleException("Cannot serialize into structural location");
            }
        }

        BigDecimal remaining = batch.getQuantity().subtract(countToSerialize);
        batch.setQuantity(remaining);
        stockItemRepository.saveAndFlush(batch);
        recordTracking(batch, "SERIALIZED", countToSerialize.negate(), remaining, batch.getLocationId(), cmd.notes());
        if (batch.countsTowardInStock()) {
            deltaAccumulator.addInStockDelta(part.id(), countToSerialize.negate());
        }

        List<StockItem> createdItems = new ArrayList<>(serials.size());
        for (String sn : serials) {
            StockItem serialized = new StockItem();
            serialized.setPartId(part.id());
            serialized.setLocationId(destLocationId);
            serialized.setParentItemId(batch.getId());
            serialized.setQuantity(BigDecimal.ONE);
            serialized.setSerialNumber(sn);
            serialized.setBatchCode(batch.getBatchCode());
            serialized.setStatus(batch.getStatus());
            serialized.setExpiryDate(batch.getExpiryDate());
            serialized.setPurchasePrice(batch.getPurchasePrice());
            serialized.setCurrency(batch.getCurrency());
            serialized.setPackaging(batch.getPackaging());
            createdItems.add(serialized);
        }

        List<StockItem> savedItems = stockItemRepository.saveAllAndFlush(createdItems);
        for (StockItem s : savedItems) {
            recordTracking(s, "SERIALIZED", BigDecimal.ONE, BigDecimal.ONE, destLocationId, cmd.notes());
            if (s.countsTowardInStock()) {
                deltaAccumulator.addInStockDelta(part.id(), BigDecimal.ONE);
            }
        }

        return savedItems.stream().map(this::enrichSingleStockItem).toList();
    }

    @Transactional(readOnly = true)
    public Page<StockTrackingView> listTrackingHistory(UUID stockItemId, Pageable pageable) {
        requireStockItem(stockItemId);
        return enrichTrackingPage(trackingRepository.findByStockItemIdOrderByCreatedAtDesc(stockItemId, pageable));
    }

    @Transactional(readOnly = true)
    public Page<StockTrackingView> listPartTrackingHistory(UUID partId, Pageable pageable) {
        catalogReadPort.requirePartSummary(partId);
        return enrichTrackingPage(trackingRepository.findByPartIdOrderByCreatedAtDesc(partId, pageable));
    }

    private Page<StockTrackingView> enrichTrackingPage(Page<StockItemTracking> page) {
        List<StockItemTracking> events = page.getContent();
        if (events.isEmpty()) {
            return page.map(t -> toTrackingView(t, null));
        }
        List<UUID> locIds = events.stream()
                .map(StockItemTracking::getLocationId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        Map<UUID, String> locPaths = new HashMap<>();
        if (!locIds.isEmpty()) {
            for (StockLocation l : locationRepository.findAllById(locIds)) {
                locPaths.put(l.getId(), l.getPathString());
            }
        }
        return page.map(t -> toTrackingView(t, t.getLocationId() != null ? locPaths.get(t.getLocationId()) : null));
    }

    private StockTrackingView toTrackingView(StockItemTracking t, String locationPathString) {
        return new StockTrackingView(
                t.getId(),
                t.getStockItemId(),
                t.getPartId(),
                t.getTrackingType(),
                t.getQuantityDelta(),
                t.getQuantityAfter(),
                t.getLocationId(),
                locationPathString,
                t.getNotes(),
                t.getUserId(),
                t.getCreatedAt()
        );
    }

    @Transactional
    public void adjustOnOrderDelta(UUID partId, BigDecimal delta) {
        if (partId == null || delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        deltaAccumulator.ensureSummaryRowExists(partId);
        deltaAccumulator.addOnOrderDelta(partId, delta);
    }

    @Transactional
    public void adjustAllocatedToBuildsDelta(UUID partId, BigDecimal delta) {
        if (partId == null || delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        deltaAccumulator.ensureSummaryRowExists(partId);
        deltaAccumulator.addAllocatedToBuildsDelta(partId, delta);
    }

    @Transactional
    public void adjustInProductionDelta(UUID partId, BigDecimal delta) {
        if (partId == null || delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        deltaAccumulator.ensureSummaryRowExists(partId);
        deltaAccumulator.addInProductionDelta(partId, delta);
    }

    @Transactional
    public void adjustAllocatedToSalesDelta(UUID partId, BigDecimal delta) {
        if (partId == null || delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        deltaAccumulator.ensureSummaryRowExists(partId);
        deltaAccumulator.addAllocatedToSalesDelta(partId, delta);
    }

    public List<StockItem> findAvailableFifoForUpdate(UUID partId) {
        return stockItemRepository.findAvailableFifoByPartIdForUpdate(partId, PageRequest.of(0, 200));
    }

    @Transactional
    public StockItemView completeBuildOutputItem(UUID outputStockItemId, UUID destinationLocationId, String notes) {
        StockItem item = requireStockItemForUpdate(outputStockItemId);
        if (!item.isBuilding()) {
            throw new ConflictException("Stock item is not an in-progress build output");
        }
        if (destinationLocationId != null) {
            StockLocation loc = locationService.requireLocation(destinationLocationId);
            if (loc.isStructural()) {
                throw new BusinessRuleException("Destination location cannot be structural");
            }
            item.setLocationId(destinationLocationId);
        }
        item.setBuilding(false);
        StockItem saved = stockItemRepository.saveAndFlush(item);
        recordTracking(saved, "BUILD_OUTPUT_COMPLETED", saved.getQuantity(), saved.getQuantity(), saved.getLocationId(), notes);
        deltaAccumulator.addInProductionDelta(saved.getPartId(), saved.getQuantity().negate());
        if (saved.countsTowardInStock()) {
            deltaAccumulator.addInStockDelta(saved.getPartId(), saved.getQuantity());
        }
        return enrichSingleStockItem(saved);
    }

    @Transactional
    public StockItemView installStockItemIntoAssembly(UUID componentStockItemId, UUID assemblyStockItemId, String notes) {
        StockItem component = requireStockItemForUpdate(componentStockItemId);
        requireStockItem(assemblyStockItemId);
        boolean wasInStock = component.countsTowardInStock();
        component.setInstalledInId(assemblyStockItemId);
        StockItem saved = stockItemRepository.saveAndFlush(component);
        recordTracking(saved, "INSTALLED_IN_ASSEMBLY", saved.getQuantity().negate(), BigDecimal.ZERO, saved.getLocationId(), notes);
        if (wasInStock) {
            deltaAccumulator.addInStockDelta(saved.getPartId(), saved.getQuantity().negate());
        }
        return enrichSingleStockItem(saved);
    }

    @Transactional
    public StockItemView shipStockItemToCustomer(UUID stockItemId, UUID customerId, String notes) {
        return shipAllocatedStockToCustomer(stockItemId, null, customerId, notes);
    }

    @Transactional
    public StockItemView shipAllocatedStockToCustomer(UUID stockItemId, BigDecimal quantity, UUID customerId, String notes) {
        StockItem item = requireStockItemForUpdate(stockItemId);
        BigDecimal shipQty = quantity != null ? quantity : item.getQuantity();
        if (shipQty.compareTo(BigDecimal.ZERO) <= 0 || shipQty.compareTo(item.getQuantity()) > 0) {
            throw new BusinessRuleException("Invalid shipment quantity");
        }
        boolean wasInStock = item.countsTowardInStock();
        if (shipQty.compareTo(item.getQuantity()) == 0) {
            item.setCustomerId(customerId);
            item.setLocationId(null);
            StockItem saved = stockItemRepository.saveAndFlush(item);
            recordTracking(saved, "SHIPPED_TO_CUSTOMER", saved.getQuantity().negate(), BigDecimal.ZERO, null, notes);
            if (wasInStock) {
                deltaAccumulator.addInStockDelta(saved.getPartId(), saved.getQuantity().negate());
            }
            return enrichSingleStockItem(saved);
        }
        // Partial shipment from an untracked lot: decrement source lot and create shipped child item
        BigDecimal remaining = item.getQuantity().subtract(shipQty);
        item.setQuantity(remaining);
        stockItemRepository.saveAndFlush(item);
        recordTracking(item, "SHIPPED_TO_CUSTOMER", shipQty.negate(), remaining, item.getLocationId(), notes);

        StockItem shipped = new StockItem();
        shipped.setPartId(item.getPartId());
        shipped.setLocationId(null);
        shipped.setCustomerId(customerId);
        shipped.setParentItemId(item.getId());
        shipped.setQuantity(shipQty);
        shipped.setBatchCode(item.getBatchCode());
        shipped.setStatus(item.getStatus());
        shipped.setExpiryDate(item.getExpiryDate());
        shipped.setPurchasePrice(item.getPurchasePrice());
        shipped.setCurrency(item.getCurrency());
        shipped.setPackaging(item.getPackaging());
        StockItem savedShipped = stockItemRepository.saveAndFlush(shipped);
        recordTracking(savedShipped, "SHIPPED_TO_CUSTOMER", shipQty, shipQty, null, notes);
        if (wasInStock) {
            deltaAccumulator.addInStockDelta(item.getPartId(), shipQty.negate());
        }
        return enrichSingleStockItem(savedShipped);
    }

    @Transactional
    public StockItemView returnStockItemFromCustomer(UUID stockItemId, UUID quarantineLocationId, String status, String notes) {
        return returnStockItemFromCustomer(stockItemId, null, quarantineLocationId, status, notes);
    }

    @Transactional
    public StockItemView returnStockItemFromCustomer(
            UUID stockItemId,
            BigDecimal quantity,
            UUID quarantineLocationId,
            String status,
            String notes
    ) {
        StockItem item = requireStockItemForUpdate(stockItemId);
        if (item.getCustomerId() == null) {
            throw new BusinessRuleException("Stock item is not currently assigned to a customer");
        }
        BigDecimal returnQty = quantity != null ? quantity : item.getQuantity();
        if (returnQty.compareTo(BigDecimal.ZERO) <= 0 || returnQty.compareTo(item.getQuantity()) > 0) {
            throw new BusinessRuleException("Invalid customer return quantity (" + returnQty + "); shipped quantity is " + item.getQuantity());
        }
        if (quarantineLocationId != null) {
            StockLocation loc = locationService.requireLocation(quarantineLocationId);
            if (loc.isStructural()) {
                throw new BusinessRuleException("Quarantine location cannot be structural");
            }
        }
        String targetStatus = status != null ? status : StockItem.Status.QUARANTINED.name();
        boolean wasInStock = item.countsTowardInStock();
        if (returnQty.compareTo(item.getQuantity()) == 0) {
            item.setCustomerId(null);
            item.setLocationId(quarantineLocationId);
            item.setStatus(targetStatus);
            StockItem saved = stockItemRepository.saveAndFlush(item);
            recordTracking(saved, "RETURNED_FROM_CUSTOMER", saved.getQuantity(), saved.getQuantity(), quarantineLocationId, notes);
            if (!wasInStock && saved.countsTowardInStock()) {
                deltaAccumulator.addInStockDelta(saved.getPartId(), saved.getQuantity());
            }
            return enrichSingleStockItem(saved);
        }

        // Partial batch return: decrement customer-held lot and spawn returned warehouse child item
        BigDecimal remaining = item.getQuantity().subtract(returnQty);
        item.setQuantity(remaining);
        stockItemRepository.saveAndFlush(item);
        recordTracking(item, "RETURNED_FROM_CUSTOMER", returnQty.negate(), remaining, null, notes);

        StockItem returned = new StockItem();
        returned.setPartId(item.getPartId());
        returned.setLocationId(quarantineLocationId);
        returned.setCustomerId(null);
        returned.setParentItemId(item.getId());
        returned.setQuantity(returnQty);
        returned.setBatchCode(item.getBatchCode());
        returned.setStatus(targetStatus);
        returned.setExpiryDate(item.getExpiryDate());
        returned.setPurchasePrice(item.getPurchasePrice());
        returned.setCurrency(item.getCurrency());
        returned.setPackaging(item.getPackaging());
        StockItem savedReturned = stockItemRepository.saveAndFlush(returned);
        recordTracking(savedReturned, "RETURNED_FROM_CUSTOMER", returnQty, returnQty, quarantineLocationId, notes);
        if (savedReturned.countsTowardInStock()) {
            deltaAccumulator.addInStockDelta(savedReturned.getPartId(), returnQty);
        }
        return enrichSingleStockItem(savedReturned);
    }

    @Transactional
    public StockItemView returnStockToSupplier(UUID stockItemId, BigDecimal quantity, UUID supplierId, String notes) {
        StockItem item = requireStockItemForUpdate(stockItemId);
        if (item.getCustomerId() != null) {
            throw new BusinessRuleException("Cannot return customer-held stock directly to supplier; receive customer return first");
        }
        if (item.getInstalledInId() != null || item.isBuilding()) {
            throw new BusinessRuleException("Cannot return stock installed in an assembly or in-production build");
        }
        if (StockItem.Status.RETURNED.name().equals(item.getStatus())) {
            throw new ConflictException("Stock item has already been returned to supplier");
        }
        BigDecimal returnQty = quantity != null ? quantity : item.getQuantity();
        if (returnQty.compareTo(BigDecimal.ZERO) <= 0 || returnQty.compareTo(item.getQuantity()) > 0) {
            throw new BusinessRuleException("Invalid supplier return quantity (" + returnQty + "); available lot quantity is " + item.getQuantity());
        }

        boolean wasInStock = item.countsTowardInStock();
        String trackingNote = notes != null ? notes : "Returned to supplier " + supplierId;

        if (returnQty.compareTo(item.getQuantity()) == 0) {
            item.setLocationId(null);
            item.setStatus(StockItem.Status.RETURNED.name());
            StockItem saved = stockItemRepository.saveAndFlush(item);
            recordTracking(saved, "RETURNED_TO_SUPPLIER", saved.getQuantity().negate(), BigDecimal.ZERO, null, trackingNote);
            if (wasInStock) {
                deltaAccumulator.addInStockDelta(saved.getPartId(), saved.getQuantity().negate());
            }
            return enrichSingleStockItem(saved);
        }

        // Partial lot return to supplier: decrement source lot and create RETURNED child record
        BigDecimal remaining = item.getQuantity().subtract(returnQty);
        item.setQuantity(remaining);
        stockItemRepository.saveAndFlush(item);
        recordTracking(item, "RETURNED_TO_SUPPLIER", returnQty.negate(), remaining, item.getLocationId(), trackingNote);

        StockItem returned = new StockItem();
        returned.setPartId(item.getPartId());
        returned.setLocationId(null);
        returned.setCustomerId(null);
        returned.setParentItemId(item.getId());
        returned.setQuantity(returnQty);
        returned.setBatchCode(item.getBatchCode());
        returned.setStatus(StockItem.Status.RETURNED.name());
        returned.setExpiryDate(item.getExpiryDate());
        returned.setPurchasePrice(item.getPurchasePrice());
        returned.setCurrency(item.getCurrency());
        returned.setPackaging(item.getPackaging());
        StockItem savedReturned = stockItemRepository.saveAndFlush(returned);
        recordTracking(savedReturned, "RETURNED_TO_SUPPLIER", returnQty, returnQty, null, trackingNote);
        if (wasInStock) {
            deltaAccumulator.addInStockDelta(item.getPartId(), returnQty.negate());
        }
        return enrichSingleStockItem(savedReturned);
    }

    @Transactional
    public StockItemView updateStockStatus(UUID stockItemId, String newStatus, UUID newLocationId, String notes) {
        if (newStatus == null || newStatus.isBlank()) {
            throw new ValidationException("status is required");
        }
        String normalizedStatus;
        try {
            normalizedStatus = StockItem.Status.valueOf(newStatus.trim().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid stock status: " + newStatus);
        }
        StockItem item = requireStockItemForUpdate(stockItemId);
        boolean wasInStock = item.countsTowardInStock();
        item.setStatus(normalizedStatus);
        if (newLocationId != null) {
            StockLocation loc = locationService.requireLocation(newLocationId);
            if (loc.isStructural()) {
                throw new BusinessRuleException("Location cannot be structural");
            }
            item.setLocationId(newLocationId);
        }
        StockItem saved = stockItemRepository.saveAndFlush(item);
        boolean nowInStock = saved.countsTowardInStock();
        if (!wasInStock && nowInStock) {
            deltaAccumulator.addInStockDelta(saved.getPartId(), saved.getQuantity());
        } else if (wasInStock && !nowInStock) {
            deltaAccumulator.addInStockDelta(saved.getPartId(), saved.getQuantity().negate());
        }
        recordTracking(saved, "STATUS_CHANGED", BigDecimal.ZERO, saved.getQuantity(), saved.getLocationId(), notes);
        return enrichSingleStockItem(saved);
    }

    // =========================================================================
    // 2.5 Quality Control (PartTestTemplate & StockItemTestResult)
    // =========================================================================

    @Transactional(readOnly = true)
    @RequiresFeature(Feature.QUALITY_TESTS)
    public List<PartTestTemplateView> listTestTemplates(UUID partId) {
        catalogReadPort.requirePartSummary(partId);
        return testTemplateRepository.findByPartIdOrderByTestNameAsc(partId).stream()
                .map(t -> new PartTestTemplateView(
                        t.getId(),
                        t.getPartId(),
                        t.getTestName(),
                        t.getDescription(),
                        t.isRequired(),
                        t.isRequiresValue(),
                        t.isRequiresAttachment(),
                        t.getCreatedAt()
                ))
                .toList();
    }

    @Transactional
    @RequiresFeature(Feature.QUALITY_TESTS)
    public PartTestTemplateView createTestTemplate(UUID partId, CreateTestTemplateCommand cmd) {
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(partId);
        if (cmd.testName() == null || cmd.testName().isBlank()) {
            throw new ValidationException("testName is required");
        }
        String name = cmd.testName().trim();
        if (testTemplateRepository.existsByPartIdAndTestNameIgnoreCase(partId, name)) {
            throw new ConflictException("Test template '" + name + "' already exists for this part");
        }
        PartTestTemplate tpl = new PartTestTemplate();
        tpl.setPartId(partId);
        tpl.setTestName(name);
        tpl.setDescription(cmd.description());
        tpl.setRequired(cmd.required() == null || cmd.required());
        tpl.setRequiresValue(Boolean.TRUE.equals(cmd.requiresValue()));
        tpl.setRequiresAttachment(Boolean.TRUE.equals(cmd.requiresAttachment()));
        PartTestTemplate saved = testTemplateRepository.saveAndFlush(tpl);
        auditRecorder.record(WarehouseConfigAuditEntry.createTestTemplate(new PartTestTemplateSnapshot(
                saved.getId(), saved.getPartId(), part.ipn(), saved.getTestName(),
                saved.getDescription(), saved.isRequired(), saved.isRequiresValue(),
                saved.isRequiresAttachment(), null
        )));
        return new PartTestTemplateView(
                saved.getId(),
                saved.getPartId(),
                saved.getTestName(),
                saved.getDescription(),
                saved.isRequired(),
                saved.isRequiresValue(),
                saved.isRequiresAttachment(),
                saved.getCreatedAt()
        );
    }

    @Transactional(readOnly = true)
    @RequiresFeature(Feature.QUALITY_TESTS)
    public Page<StockItemTestResultView> listTestResults(UUID stockItemId, Pageable pageable) {
        requireStockItem(stockItemId);
        return testResultRepository.findByStockItemIdOrderByCreatedAtDesc(stockItemId, pageable)
                .map(r -> new StockItemTestResultView(
                        r.getId(),
                        r.getStockItemId(),
                        r.getTemplateId(),
                        r.getTestName(),
                        r.isPassed(),
                        r.getValue(),
                        r.getNotes(),
                        r.getAttachmentId(),
                        r.getTestedBy(),
                        r.getCreatedAt()
                ));
    }

    @Transactional
    @RequiresFeature(Feature.QUALITY_TESTS)
    public StockItemTestResultView recordTestResult(UUID stockItemId, RecordTestResultCommand cmd) {
        StockItem item = requireStockItemForUpdate(stockItemId);
        if (cmd.passed() == null) {
            throw new ValidationException("passed (true/false) is required");
        }

        String testName = cmd.testName() != null ? cmd.testName().trim() : null;
        if (cmd.templateId() != null) {
            PartTestTemplate tpl = testTemplateRepository.findById(cmd.templateId())
                    .orElseThrow(() -> new ResourceNotFoundException("Test template not found"));
            testName = tpl.getTestName();
            if (tpl.isRequiresValue() && (cmd.value() == null || cmd.value().isBlank())) {
                throw new ValidationException("Test '" + testName + "' requires a measured value");
            }
        }
        if (testName == null || testName.isEmpty()) {
            throw new ValidationException("testName or templateId is required");
        }

        StockItemTestResult result = new StockItemTestResult();
        result.setStockItemId(item.getId());
        result.setTemplateId(cmd.templateId());
        result.setTestName(testName);
        result.setPassed(cmd.passed());
        result.setValue(cmd.value());
        result.setNotes(cmd.notes());
        result.setAttachmentId(cmd.attachmentId());
        result.setTestedBy(AuditContext.currentActorId());

        StockItemTestResult saved = testResultRepository.saveAndFlush(result);
        recordTracking(
                item,
                "TEST_RECORDED",
                BigDecimal.ZERO,
                item.getQuantity(),
                item.getLocationId(),
                "Test '" + testName + "': " + (cmd.passed() ? "PASS" : "FAIL") + (cmd.value() != null ? " (" + cmd.value() + ")" : "")
        );

        return new StockItemTestResultView(
                saved.getId(),
                saved.getStockItemId(),
                saved.getTemplateId(),
                saved.getTestName(),
                saved.isPassed(),
                saved.getValue(),
                saved.getNotes(),
                saved.getAttachmentId(),
                saved.getTestedBy(),
                saved.getCreatedAt()
        );
    }

    // =========================================================================
    // 2.7 Stock CSV / XLSX Importer Integration
    // =========================================================================

    @Transactional
    public boolean commitImportedStockRow(Map<String, String> mappedRow) {
        String ipn = mappedRow.getOrDefault("ipn", "").trim();
        String rawRev = mappedRow.getOrDefault("revision", "A").trim();
        String revision = rawRev.isEmpty() ? "A" : rawRev;
        String qtyStr = mappedRow.getOrDefault("quantity", "0").trim();
        if (ipn.isEmpty() || qtyStr.isEmpty()) {
            return false;
        }
        BigDecimal quantity = new BigDecimal(qtyStr);
        CatalogReadPort.PartSummary part = catalogReadPort.findPartByIpn(ipn, revision)
                .or(() -> catalogReadPort.findFirstPartByIpn(ipn))
                .orElseThrow(() -> new ResourceNotFoundException("Part not found for IPN: " + ipn));

        UUID locationId = null;
        String locationName = mappedRow.getOrDefault("location", "").trim();
        if (!locationName.isEmpty()) {
            Optional<StockLocation> locOpt = locationRepository.searchByKeyword(locationName, PageRequest.of(0, 20)).stream()
                    .filter(l -> !l.isStructural() && (l.getName().equalsIgnoreCase(locationName) || l.getPathString().equalsIgnoreCase(locationName)))
                    .findFirst();
            if (locOpt.isPresent()) {
                locationId = locOpt.get().getId();
            }
        }

        String serial = mappedRow.getOrDefault("serialNumber", "").trim();
        String batchCode = mappedRow.getOrDefault("batchCode", "").trim();

        createStock(new CreateStockCommand(
                part.id(),
                locationId,
                quantity,
                serial.isEmpty() ? null : serial,
                batchCode.isEmpty() ? null : batchCode,
                "OK",
                null,
                parseImportedUnitCost(mappedRow),
                null,
                null,
                false,
                null,
                "Imported via CSV/XLSX"
        ));
        return true;
    }

    /** Null means the row has no cost, so the lot is saved with an unknown cost. */
    public static BigDecimal parseImportedUnitCost(Map<String, String> mappedRow) {
        String raw = mappedRow.getOrDefault("unitCost", "").trim();
        if (raw.isEmpty()) {
            return null;
        }
        if (!StockCostAccess.canEdit()) {
            throw new ValidationException("Importing a unit cost requires the STOCK:COST permission");
        }
        if (!raw.matches("\\d{1,13}(\\.\\d{1,6})?")) {
            throw new ValidationException("unitCost must be a number of zero or more, without separators and with at most 6 decimal places");
        }
        return new BigDecimal(raw);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    @Transactional(readOnly = true)
    public StockItem requireStockItem(UUID id) {
        return stockItemRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Stock item not found: " + id));
    }

    public StockItem requireStockItemForUpdate(UUID id) {
        return stockItemRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Stock item not found: " + id));
    }

    public void recordTracking(
            StockItem item,
            String trackingType,
            BigDecimal quantityDelta,
            BigDecimal quantityAfter,
            UUID locationId,
            String notes
    ) {
        StockItemTracking tracking = new StockItemTracking();
        tracking.setStockItemId(item.getId());
        tracking.setPartId(item.getPartId());
        tracking.setTrackingType(trackingType);
        tracking.setQuantityDelta(quantityDelta);
        tracking.setQuantityAfter(quantityAfter);
        tracking.setLocationId(locationId);
        tracking.setNotes(notes);
        tracking.setUserId(AuditContext.currentActorId());
        trackingRepository.save(tracking);
    }

    private Page<StockItemView> enrichStockPage(Page<StockItem> page) {
        List<StockItem> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(item -> toStockItemView(item, null, null));
        }
        List<UUID> locationIds = content.stream()
                .map(StockItem::getLocationId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        Map<UUID, StockLocation> locationsById = new HashMap<>();
        if (!locationIds.isEmpty()) {
            for (StockLocation l : locationRepository.findAllById(locationIds)) {
                locationsById.put(l.getId(), l);
            }
        }
        List<UUID> partIds = content.stream().map(StockItem::getPartId).distinct().toList();
        Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);
        return page.map(item -> {
            CatalogReadPort.PartSummary part = Optional.ofNullable(partsById.get(item.getPartId()))
                    .orElseGet(() -> catalogReadPort.requirePartSummary(item.getPartId()));
            StockLocation loc = item.getLocationId() != null ? locationsById.get(item.getLocationId()) : null;
            return toStockItemView(item, part, loc);
        });
    }

    public StockItemView enrichSingleStockItem(StockItem item) {
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(item.getPartId());
        StockLocation loc = item.getLocationId() != null
                ? locationRepository.findById(item.getLocationId()).orElse(null)
                : null;
        return toStockItemView(item, part, loc);
    }

    private StockItemView toStockItemView(StockItem item, CatalogReadPort.PartSummary part, StockLocation loc) {
        return new StockItemView(
                item.getId(),
                item.getPartId(),
                part.ipn(),
                part.name(),
                part.unit(),
                part.trackable(),
                item.getLocationId(),
                loc != null ? loc.getName() : null,
                loc != null ? loc.getPathString() : null,
                item.getParentItemId(),
                item.getInstalledInId(),
                item.getCustomerId(),
                item.getQuantity(),
                item.getSerialNumber(),
                item.getBatchCode(),
                item.getStatus(),
                item.getExpiryDate(),
                item.getPurchasePrice(),
                item.getCurrency(),
                item.getPackaging(),
                item.isBuilding(),
                item.getCustomBarcode(),
                item.getCreatedAt(),
                item.getUpdatedAt()
        );
    }
}
