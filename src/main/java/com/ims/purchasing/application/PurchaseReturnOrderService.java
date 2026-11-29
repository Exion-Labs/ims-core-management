package com.ims.purchasing.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditService;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.purchasing.domain.model.PurchaseOrder;
import com.ims.purchasing.domain.model.PurchaseOrderLineItem;
import com.ims.purchasing.domain.model.PurchaseReturnLineItem;
import com.ims.purchasing.domain.model.PurchaseReturnOrder;
import com.ims.purchasing.domain.model.PurchaseReturnSettlement;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnSettlementRepository;
import com.ims.purchasing.spi.PurchaseReturnReadPort;
import com.ims.shared.OrderDiscountCalculator;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.spi.StockOperationsPort;
import com.ims.stock.spi.StockReadPort;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiresFeature(Feature.PURCHASING)
public class PurchaseReturnOrderService implements PurchaseReturnReadPort {

    public record PurchaseReturnLineView(
            UUID id,
            UUID purchaseReturnOrderId,
            UUID stockItemId,
            UUID partId,
            String partIpn,
            String partName,
            String partUnit,
            String serialNumber,
            String batchCode,
            UUID supplierPartId,
            UUID purchaseOrderLineItemId,
            UUID sourceReturnOrderLineId,
            BigDecimal quantity,
            BigDecimal unitDebitPrice,
            BigDecimal lineDebitTotal,
            BigDecimal expectedReplacementQty,
            BigDecimal replacementReceivedQty,
            BigDecimal remainingReplacementQty,
            String reason,
            String notes
    ) {}

    public record PurchaseReturnSettlementView(
            UUID id,
            UUID purchaseReturnOrderId,
            String settlementType,
            BigDecimal amount,
            String currency,
            String paymentMethod,
            String reference,
            Instant settledAt,
            BigDecimal remainingCreditAmount,
            String notes
    ) {}

    public record PurchaseReturnOrderView(
            UUID id,
            String reference,
            UUID supplierId,
            String supplierName,
            UUID purchaseOrderId,
            String purchaseOrderReference,
            String status,
            String resolutionType,
            String currency,
            String tenantBaseCurrency,
            BigDecimal totalReturnValue,
            BigDecimal expectedReplacementValue,
            BigDecimal expectedFinancialDebitTotal,
            BigDecimal settledFinancialTotal,
            BigDecimal remainingDebitBalance,
            String settlementStatus,
            LocalDate shippedDate,
            LocalDate targetDate,
            LocalDate completionDate,
            String trackingNumber,
            String carrier,
            String debitNoteReference,
            String description,
            String notes,
            List<PurchaseReturnLineView> lines,
            List<PurchaseReturnSettlementView> settlements,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record AddReturnLineRequest(
            @NotNull(message = "stockItemId is required") UUID stockItemId,
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @PositiveOrZero(message = "unitDebitPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitDebitPrice,
            @PositiveOrZero(message = "expectedReplacementQty must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal expectedReplacementQty,
            UUID supplierPartId,
            UUID purchaseOrderLineItemId,
            UUID sourceReturnOrderLineId,
            @Size(max = 250) String reason,
            @Size(max = 500) String notes
    ) {}

    public record UpdateReturnLineRequest(
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @PositiveOrZero(message = "unitDebitPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitDebitPrice,
            @PositiveOrZero(message = "expectedReplacementQty must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal expectedReplacementQty,
            @Size(max = 250) String reason,
            @Size(max = 500) String notes
    ) {}

    public record CreatePurchaseReturnCommand(
            @NotNull(message = "supplierId is required") UUID supplierId,
            UUID purchaseOrderId,
            @Size(max = 24) String resolutionType,
            @Size(min = 3, max = 3) String currency,
            LocalDate targetDate,
            @Size(max = 500) String description,
            String notes,
            List<AddReturnLineRequest> lines
    ) {}

    public record ShipPurchaseReturnCommand(
            @Size(max = 128) String trackingNumber,
            @Size(max = 128) String carrier,
            @Size(max = 128) String debitNoteReference,
            LocalDate shippedDate,
            String notes
    ) {}

    public record ReceiveReplacementLineRequest(
            @NotNull(message = "lineItemId is required") UUID lineItemId,
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @NotNull(message = "locationId is required") UUID locationId,
            @Size(max = 100) String batchCode,
            List<@NotBlank @Size(max = 100) String> serialNumbers,
            @Size(max = 500) String notes
    ) {}

    public record UpdateReplacementExpectationCommand(
            @NotNull(message = "expectedReplacementQty is required")
            @PositiveOrZero(message = "expectedReplacementQty must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal expectedReplacementQty
    ) {}

    public record RecordPurchaseReturnSettlementCommand(
            @NotBlank(message = "settlementType is required") @Size(max = 32) String settlementType,
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal amount,
            @Size(max = 32) String paymentMethod,
            @Size(max = 128) String reference,
            @Size(max = 500) String notes
    ) {}

    private final PurchaseReturnOrderRepository rtvRepository;
    private final PurchaseReturnLineItemRepository lineRepository;
    private final PurchaseReturnSettlementRepository settlementRepository;
    private final PurchaseOrderRepository poRepository;
    private final PurchaseOrderLineItemRepository poLineRepository;
    private final PartnerReadPort partnerReadPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final CatalogReadPort catalogReadPort;
    private final StockReadPort stockReadPort;
    private final StockOperationsPort stockOperationsPort;
    private final ReferenceSequenceService sequenceService;
    private final AuditService auditService;
    private final OutboxWriter outboxWriter;

    public PurchaseReturnOrderService(
            PurchaseReturnOrderRepository rtvRepository,
            PurchaseReturnLineItemRepository lineRepository,
            PurchaseReturnSettlementRepository settlementRepository,
            PurchaseOrderRepository poRepository,
            PurchaseOrderLineItemRepository poLineRepository,
            PartnerReadPort partnerReadPort,
            CurrencyConversionPort currencyConversionPort,
            CatalogReadPort catalogReadPort,
            StockReadPort stockReadPort,
            StockOperationsPort stockOperationsPort,
            ReferenceSequenceService sequenceService,
            AuditService auditService,
            OutboxWriter outboxWriter
    ) {
        this.rtvRepository = rtvRepository;
        this.lineRepository = lineRepository;
        this.settlementRepository = settlementRepository;
        this.poRepository = poRepository;
        this.poLineRepository = poLineRepository;
        this.partnerReadPort = partnerReadPort;
        this.currencyConversionPort = currencyConversionPort;
        this.catalogReadPort = catalogReadPort;
        this.stockReadPort = stockReadPort;
        this.stockOperationsPort = stockOperationsPort;
        this.sequenceService = sequenceService;
        this.auditService = auditService;
        this.outboxWriter = outboxWriter;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, LinkedRtvLineSummary> findBySourceReturnOrderLineIds(Collection<UUID> rmaLineIds) {
        Map<UUID, LinkedRtvLineSummary> result = new HashMap<>();
        if (rmaLineIds == null || rmaLineIds.isEmpty()) {
            return result;
        }
        List<PurchaseReturnLineItem> lines = lineRepository.findBySourceReturnOrderLineIdIn(rmaLineIds);
        if (lines.isEmpty()) {
            return result;
        }
        Set<UUID> rtvIds = new HashSet<>();
        for (PurchaseReturnLineItem l : lines) {
            rtvIds.add(l.getPurchaseReturnOrderId());
        }
        Map<UUID, PurchaseReturnOrder> rtvById = new HashMap<>();
        for (PurchaseReturnOrder rtv : rtvRepository.findAllById(rtvIds)) {
            rtvById.put(rtv.getId(), rtv);
        }
        for (PurchaseReturnLineItem l : lines) {
            if (l.getSourceReturnOrderLineId() == null) continue;
            PurchaseReturnOrder rtv = rtvById.get(l.getPurchaseReturnOrderId());
            if (rtv == null || PurchaseReturnOrder.Status.CANCELLED.name().equals(rtv.getStatus())) {
                continue;
            }
            result.putIfAbsent(l.getSourceReturnOrderLineId(), new LinkedRtvLineSummary(
                    rtv.getId(),
                    rtv.getReference(),
                    rtv.getStatus(),
                    l.getId(),
                    l.getQuantity()
            ));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Page<PurchaseReturnOrderView> searchPurchaseReturnOrders(
            String q, String status, UUID supplierId, UUID purchaseOrderId, Pageable pageable
    ) {
        Specification<PurchaseReturnOrder> spec = (root, query, cb) -> {
            List<Predicate> preds = new ArrayList<>();
            if (q != null && !q.isBlank()) {
                String pat = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                preds.add(cb.or(
                        cb.like(cb.lower(root.get("reference")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("description"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("debitNoteReference"), "")), pat)
                ));
            }
            if (status != null && !status.isBlank()) {
                preds.add(cb.equal(root.get("status"), status.trim().toUpperCase(Locale.ROOT)));
            }
            if (supplierId != null) {
                preds.add(cb.equal(root.get("supplierId"), supplierId));
            }
            if (purchaseOrderId != null) {
                preds.add(cb.equal(root.get("purchaseOrderId"), purchaseOrderId));
            }
            return cb.and(preds.toArray(Predicate[]::new));
        };

        Page<PurchaseReturnOrder> page = rtvRepository.findAll(spec, pageable);
        List<PurchaseReturnOrder> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(rtv -> toView(rtv, false, Map.of(), Map.of(), Map.of(), Map.of(), null));
        }

        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        Set<UUID> rtvIds = new HashSet<>();
        Set<UUID> supplierIds = new HashSet<>();
        Set<UUID> poIds = new HashSet<>();
        for (PurchaseReturnOrder rtv : content) {
            rtvIds.add(rtv.getId());
            supplierIds.add(rtv.getSupplierId());
            if (rtv.getPurchaseOrderId() != null) poIds.add(rtv.getPurchaseOrderId());
        }

        Map<UUID, List<PurchaseReturnLineItem>> linesByRtv = new HashMap<>();
        for (PurchaseReturnLineItem l : lineRepository.findByPurchaseReturnOrderIdInOrderByCreatedAtAsc(rtvIds)) {
            linesByRtv.computeIfAbsent(l.getPurchaseReturnOrderId(), k -> new ArrayList<>()).add(l);
        }
        Map<UUID, List<PurchaseReturnSettlement>> settlementsByRtv = new HashMap<>();
        for (PurchaseReturnSettlement s : settlementRepository.findByPurchaseReturnOrderIdInOrderBySettledAtAsc(rtvIds)) {
            settlementsByRtv.computeIfAbsent(s.getPurchaseReturnOrderId(), k -> new ArrayList<>()).add(s);
        }
        Map<UUID, PartnerReadPort.CompanySummary> suppliersById = partnerReadPort.getCompanySummaries(supplierIds);
        Map<UUID, PurchaseOrder> posById = new HashMap<>();
        if (!poIds.isEmpty()) {
            for (PurchaseOrder po : poRepository.findAllById(poIds)) {
                posById.put(po.getId(), po);
            }
        }

        return page.map(rtv -> toView(rtv, false, suppliersById, posById, linesByRtv, settlementsByRtv, baseCurrency));
    }

    @Transactional(readOnly = true)
    public PurchaseReturnOrderView getPurchaseReturnOrder(UUID id) {
        return toView(requireRtv(id), true);
    }

    @Transactional
    public PurchaseReturnOrderView createPurchaseReturnOrder(CreatePurchaseReturnCommand cmd) {
        PartnerReadPort.CompanySummary supplier = partnerReadPort.requireCompanySummary(cmd.supplierId());
        if (!supplier.supplier()) {
            throw new BusinessRuleException("Company is not marked as a supplier");
        }

        PurchaseOrder linkedPo = null;
        if (cmd.purchaseOrderId() != null) {
            linkedPo = poRepository.findById(cmd.purchaseOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Purchase order not found: " + cmd.purchaseOrderId()));
            if (!linkedPo.getSupplierId().equals(supplier.id())) {
                throw new BusinessRuleException("Purchase order does not belong to the selected supplier");
            }
        }

        String resolution = normalizeResolution(cmd.resolutionType());
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        String currency = cmd.currency() != null && !cmd.currency().isBlank()
                ? cmd.currency().trim().toUpperCase(Locale.ROOT)
                : (linkedPo != null ? linkedPo.getCurrency() : baseCurrency);

        PurchaseReturnOrder rtv = new PurchaseReturnOrder();
        rtv.setReference(sequenceService.nextReference("RTV"));
        rtv.setSupplierId(supplier.id());
        rtv.setPurchaseOrderId(linkedPo != null ? linkedPo.getId() : null);
        rtv.setStatus(PurchaseReturnOrder.Status.PENDING.name());
        rtv.setResolutionType(resolution);
        rtv.setCurrency(currency);
        rtv.setTargetDate(cmd.targetDate());
        rtv.setDescription(cmd.description());
        rtv.setNotes(cmd.notes());
        PurchaseReturnOrder saved = rtvRepository.saveAndFlush(rtv);

        if (cmd.lines() != null) {
            for (AddReturnLineRequest lineReq : cmd.lines()) {
                addLineItemInternal(saved, lineReq);
            }
        }

        auditService.record("PurchaseReturnOrder", saved.getId(), "CREATE",
                Map.of("reference", saved.getReference(), "supplierId", saved.getSupplierId().toString()), null);
        outboxWriter.enqueue("purchase_return_order.created", "PurchaseReturnOrder", saved.getId(),
                Map.of("reference", saved.getReference()));
        return toView(saved, true);
    }

    @Transactional
    public PurchaseReturnOrderView addLineItem(UUID rtvId, AddReturnLineRequest cmd) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        requirePending(rtv);
        addLineItemInternal(rtv, cmd);
        return toView(rtv, true);
    }

    @Transactional
    public PurchaseReturnOrderView updateLineItem(UUID rtvId, UUID lineId, UpdateReturnLineRequest cmd) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        requirePending(rtv);
        PurchaseReturnLineItem line = lineRepository.findByIdAndPurchaseReturnOrderIdForUpdate(lineId, rtv.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return line not found: " + lineId));

        StockReadPort.StockItemSnapshot item = stockReadPort.requireStockItemSnapshot(line.getStockItemId());
        validateStockAvailableForRtv(item, cmd.quantity(), line.getQuantity());

        BigDecimal expectedRepl = cmd.expectedReplacementQty() != null
                ? cmd.expectedReplacementQty()
                : line.getExpectedReplacementQty().min(cmd.quantity());
        if (expectedRepl.compareTo(cmd.quantity()) > 0) {
            throw new ValidationException("expectedReplacementQty cannot exceed return quantity");
        }

        line.setQuantity(cmd.quantity());
        if (cmd.unitDebitPrice() != null) {
            line.setUnitDebitPrice(cmd.unitDebitPrice());
        }
        line.setExpectedReplacementQty(expectedRepl);
        if (cmd.reason() != null) line.setReason(cmd.reason());
        if (cmd.notes() != null) line.setNotes(cmd.notes());
        lineRepository.saveAndFlush(line);
        return toView(rtv, true);
    }

    @Transactional
    public PurchaseReturnOrderView deleteLineItem(UUID rtvId, UUID lineId) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        requirePending(rtv);
        PurchaseReturnLineItem line = lineRepository.findByIdAndPurchaseReturnOrderIdForUpdate(lineId, rtv.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return line not found: " + lineId));
        lineRepository.delete(line);
        lineRepository.flush();
        return toView(rtv, true);
    }

    @Transactional
    public PurchaseReturnOrderView shipToSupplier(UUID rtvId, ShipPurchaseReturnCommand cmd) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        requirePending(rtv);

        List<PurchaseReturnLineItem> lines = lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        if (lines.isEmpty()) {
            throw new BusinessRuleException("Cannot ship an empty supplier return order");
        }

        // Deterministic ascending UUID locking to prevent PostgreSQL deadlocks
        lines.stream()
                .map(PurchaseReturnLineItem::getStockItemId)
                .distinct()
                .sorted()
                .forEach(stockOperationsPort::lockStockItemForUpdate);

        for (PurchaseReturnLineItem line : lines) {
            StockReadPort.StockItemSnapshot returned = stockOperationsPort.returnStockToSupplier(
                    line.getStockItemId(),
                    line.getQuantity(),
                    rtv.getSupplierId(),
                    "RTV " + rtv.getReference() + (line.getReason() != null ? " (" + line.getReason() + ")" : "")
            );
            if (!returned.id().equals(line.getStockItemId())) {
                line.setStockItemId(returned.id());
                lineRepository.saveAndFlush(line);
            }
        }

        if (cmd != null) {
            if (cmd.trackingNumber() != null) rtv.setTrackingNumber(cmd.trackingNumber());
            if (cmd.carrier() != null) rtv.setCarrier(cmd.carrier());
            if (cmd.debitNoteReference() != null) rtv.setDebitNoteReference(cmd.debitNoteReference());
            if (cmd.notes() != null) rtv.setNotes(cmd.notes());
            rtv.setShippedDate(cmd.shippedDate() != null ? cmd.shippedDate() : LocalDate.now());
        } else {
            rtv.setShippedDate(LocalDate.now());
        }

        rtv.setStatus(PurchaseReturnOrder.Status.SHIPPED.name());
        PurchaseReturnOrder saved = rtvRepository.saveAndFlush(rtv);
        saved = refreshCompletionStatus(saved, lines, settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(saved.getId()));

        auditService.record("PurchaseReturnOrder", saved.getId(), "STATUS_CHANGE",
                Map.of("status", Map.of("from", "PENDING", "to", saved.getStatus())), null);
        outboxWriter.enqueue("purchase_return_order.shipped", "PurchaseReturnOrder", saved.getId(),
                Map.of("reference", saved.getReference(), "status", saved.getStatus()));
        return toView(saved, true);
    }

    @Transactional
    public PurchaseReturnOrderView receiveReplacements(UUID rtvId, List<ReceiveReplacementLineRequest> requests) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        if (!PurchaseReturnOrder.Status.SHIPPED.name().equals(rtv.getStatus())
                && !PurchaseReturnOrder.Status.IN_PROGRESS.name().equals(rtv.getStatus())) {
            throw new ConflictException("RTV must be SHIPPED or IN_PROGRESS to receive replacements (current: " + rtv.getStatus() + ")");
        }
        if (requests == null || requests.isEmpty()) {
            throw new ValidationException("At least one replacement receive request is required");
        }

        for (ReceiveReplacementLineRequest req : requests) {
            PurchaseReturnLineItem line = lineRepository.findByIdAndPurchaseReturnOrderIdForUpdate(req.lineItemId(), rtv.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Supplier return line not found: " + req.lineItemId()));
            BigDecimal remaining = line.remainingReplacementQty();
            if (req.quantity().compareTo(remaining) > 0) {
                throw new BusinessRuleException("Cannot receive " + req.quantity() + " replacement units; only " + remaining + " expected");
            }

            if (req.serialNumbers() != null && !req.serialNumbers().isEmpty()) {
                if (BigDecimal.valueOf(req.serialNumbers().size()).compareTo(req.quantity()) != 0) {
                    throw new BusinessRuleException("Serial number count must match received replacement quantity");
                }
                for (String sn : req.serialNumbers()) {
                    stockOperationsPort.createStock(new StockOperationsPort.CreateStockSpec(
                            line.getPartId(), req.locationId(), BigDecimal.ONE, sn, req.batchCode(), "OK",
                            null, line.getUnitDebitPrice(), rtv.getCurrency(), null, false, null,
                            req.notes() != null ? req.notes() : "Replacement for " + rtv.getReference()
                    ));
                }
            } else {
                stockOperationsPort.createStock(new StockOperationsPort.CreateStockSpec(
                        line.getPartId(), req.locationId(), req.quantity(), null, req.batchCode(), "OK",
                        null, line.getUnitDebitPrice(), rtv.getCurrency(), null, false, null,
                        req.notes() != null ? req.notes() : "Replacement for " + rtv.getReference()
                ));
            }

            line.setReplacementReceivedQty(line.getReplacementReceivedQty().add(req.quantity()));
            lineRepository.saveAndFlush(line);
        }

        List<PurchaseReturnLineItem> allLines = lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        List<PurchaseReturnSettlement> settlements = settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(rtv.getId());
        rtv.setStatus(PurchaseReturnOrder.Status.IN_PROGRESS.name());
        PurchaseReturnOrder saved = refreshCompletionStatus(rtvRepository.saveAndFlush(rtv), allLines, settlements);

        auditService.record("PurchaseReturnOrder", saved.getId(), "REPLACEMENT_RECEIVED",
                Map.of("status", saved.getStatus()), null);
        return toView(saved, true);
    }

    @Transactional
    public PurchaseReturnOrderView updateReplacementExpectation(
            UUID rtvId, UUID lineId, UpdateReplacementExpectationCommand cmd
    ) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        if (PurchaseReturnOrder.Status.COMPLETE.name().equals(rtv.getStatus())
                || PurchaseReturnOrder.Status.CANCELLED.name().equals(rtv.getStatus())) {
            throw new ConflictException("Cannot modify replacement expectation in status " + rtv.getStatus());
        }
        PurchaseReturnLineItem line = lineRepository.findByIdAndPurchaseReturnOrderIdForUpdate(lineId, rtv.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return line not found: " + lineId));
        if (cmd.expectedReplacementQty().compareTo(line.getReplacementReceivedQty()) < 0) {
            throw new BusinessRuleException("expectedReplacementQty cannot be less than already received (" + line.getReplacementReceivedQty() + ")");
        }
        if (cmd.expectedReplacementQty().compareTo(line.getQuantity()) > 0) {
            throw new ValidationException("expectedReplacementQty cannot exceed return quantity (" + line.getQuantity() + ")");
        }
        line.setExpectedReplacementQty(cmd.expectedReplacementQty());
        lineRepository.saveAndFlush(line);

        List<PurchaseReturnLineItem> allLines = lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        List<PurchaseReturnSettlement> settlements = settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(rtv.getId());
        PurchaseReturnOrder saved = PurchaseReturnOrder.Status.PENDING.name().equals(rtv.getStatus())
                ? rtv
                : refreshCompletionStatus(rtv, allLines, settlements);
        return toView(saved, true);
    }

    @Transactional
    public PurchaseReturnOrderView recordSettlement(UUID rtvId, RecordPurchaseReturnSettlementCommand cmd) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        if (!PurchaseReturnOrder.Status.SHIPPED.name().equals(rtv.getStatus())
                && !PurchaseReturnOrder.Status.IN_PROGRESS.name().equals(rtv.getStatus())) {
            throw new ConflictException("RTV must be SHIPPED or IN_PROGRESS to record supplier settlement (current: " + rtv.getStatus() + ")");
        }

        String settlementType = cmd.settlementType().trim().toUpperCase(Locale.ROOT);
        if (!"SUPPLIER_REFUND".equals(settlementType) && !"SUPPLIER_CREDIT_NOTE".equals(settlementType)) {
            throw new ValidationException("settlementType must be SUPPLIER_REFUND or SUPPLIER_CREDIT_NOTE");
        }
        String method = normalizePaymentMethod(cmd.paymentMethod(), settlementType);

        List<PurchaseReturnLineItem> lines = lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        List<PurchaseReturnSettlement> existing = settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(rtv.getId());
        BigDecimal remainingDebit = computeRemainingDebit(lines, existing);

        if (remainingDebit.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessRuleException("Supplier debit balance is already fully settled");
        }
        BigDecimal amount = cmd.amount().setScale(4, RoundingMode.HALF_UP);
        if (amount.compareTo(remainingDebit) > 0) {
            throw new BusinessRuleException("Settlement amount (" + amount + ") exceeds remaining supplier debit balance (" + remainingDebit + ")");
        }

        PurchaseReturnSettlement settlement = new PurchaseReturnSettlement();
        settlement.setPurchaseReturnOrderId(rtv.getId());
        settlement.setSettlementType(settlementType);
        settlement.setAmount(amount);
        settlement.setCurrency(rtv.getCurrency());
        settlement.setPaymentMethod(method);
        settlement.setReference(cmd.reference());
        settlement.setSettledAt(Instant.now());
        settlement.setRemainingCreditAmount("SUPPLIER_CREDIT_NOTE".equals(settlementType) ? amount : null);
        settlement.setNotes(cmd.notes());
        settlementRepository.saveAndFlush(settlement);

        List<PurchaseReturnSettlement> updatedSettlements = new ArrayList<>(existing);
        updatedSettlements.add(settlement);
        rtv.setStatus(PurchaseReturnOrder.Status.IN_PROGRESS.name());
        PurchaseReturnOrder saved = refreshCompletionStatus(rtvRepository.saveAndFlush(rtv), lines, updatedSettlements);

        auditService.record("PurchaseReturnOrder", saved.getId(), "SETTLEMENT_RECORDED",
                Map.of("type", settlementType, "amount", amount.toPlainString(), "status", saved.getStatus()), null);
        outboxWriter.enqueue("purchase_return_order.settled", "PurchaseReturnOrder", saved.getId(),
                Map.of("reference", saved.getReference(), "settlementType", settlementType, "amount", amount.toPlainString()));
        return toView(saved, true);
    }

    @Transactional
    public PurchaseReturnOrderView cancelOrder(UUID rtvId) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        if (!PurchaseReturnOrder.Status.PENDING.name().equals(rtv.getStatus())) {
            throw new ConflictException("Only PENDING supplier return orders can be cancelled");
        }
        rtv.setStatus(PurchaseReturnOrder.Status.CANCELLED.name());
        PurchaseReturnOrder saved = rtvRepository.saveAndFlush(rtv);
        auditService.record("PurchaseReturnOrder", saved.getId(), "STATUS_CHANGE",
                Map.of("status", Map.of("from", "PENDING", "to", "CANCELLED")), null);
        return toView(saved, true);
    }

    @Transactional(readOnly = true)
    public String renderBasicDocumentHtml(UUID rtvId) {
        PurchaseReturnOrderView rtv = getPurchaseReturnOrder(rtvId);
        StringBuilder rows = new StringBuilder();
        for (PurchaseReturnLineView l : rtv.lines()) {
            rows.append("<tr>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7'>").append(escapeHtml(l.partIpn())).append(" — ").append(escapeHtml(l.partName())).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7;font-family:monospace'>").append(escapeHtml(l.serialNumber() != null ? l.serialNumber() : (l.batchCode() != null ? l.batchCode() : "—"))).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7;text-align:right'>").append(l.quantity()).append(" ").append(escapeHtml(l.partUnit())).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7;text-align:right'>").append(l.unitDebitPrice()).append(" ").append(escapeHtml(rtv.currency())).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7;text-align:right'>").append(l.expectedReplacementQty()).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7;text-align:right;font-weight:600'>").append(l.lineDebitTotal()).append(" ").append(escapeHtml(rtv.currency())).append("</td>")
                    .append("</tr>");
        }
        return """
                <!DOCTYPE html>
                <html><head><meta charset="utf-8"><title>%s</title></head>
                <body style="font-family:Inter,system-ui,sans-serif;color:#18181B;padding:32px;max-width:860px;margin:auto">
                  <div style="display:flex;justify-content:space-between;border-bottom:2px solid #18181B;padding-bottom:16px">
                    <div>
                      <h1 style="margin:0;font-size:22px">SUPPLIER RETURN / DEBIT NOTE %s</h1>
                      <p style="margin:4px 0;color:#52525B">Supplier: <strong>%s</strong></p>
                    </div>
                    <div style="text-align:right;font-size:13px">
                      <div>Status: <strong>%s</strong></div>
                      <div>Resolution: <strong>%s</strong></div>
                      <div>Currency: <strong>%s</strong></div>
                    </div>
                  </div>
                  <table style="width:100%%;border-collapse:collapse;margin-top:24px;font-size:13px">
                    <thead>
                      <tr style="background:#f7f7f8;text-align:left">
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7">Part</th>
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7">Serial / Lot</th>
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7;text-align:right">Qty</th>
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7;text-align:right">Unit Debit</th>
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7;text-align:right">Repl. Expected</th>
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7;text-align:right">Line Total</th>
                      </tr>
                    </thead>
                    <tbody>%s</tbody>
                  </table>
                  <div style="margin-top:24px;text-align:right;font-size:14px;line-height:1.7">
                    <div>Total Return Value: <strong>%s %s</strong></div>
                    <div>Replacement Offset: -%s %s</div>
                    <div>Expected Financial Debit: <strong>%s %s</strong></div>
                    <div>Settled Amount: %s %s</div>
                    <div style="font-size:16px;margin-top:6px">Remaining Debit Balance: <strong>%s %s</strong></div>
                  </div>
                </body></html>
                """.formatted(
                escapeHtml(rtv.reference()),
                escapeHtml(rtv.reference()),
                escapeHtml(rtv.supplierName()),
                escapeHtml(rtv.status()),
                escapeHtml(rtv.resolutionType()),
                escapeHtml(rtv.currency()),
                rows.toString(),
                rtv.totalReturnValue(), escapeHtml(rtv.currency()),
                rtv.expectedReplacementValue(), escapeHtml(rtv.currency()),
                rtv.expectedFinancialDebitTotal(), escapeHtml(rtv.currency()),
                rtv.settledFinancialTotal(), escapeHtml(rtv.currency()),
                rtv.remainingDebitBalance(), escapeHtml(rtv.currency())
        );
    }

    private void addLineItemInternal(PurchaseReturnOrder rtv, AddReturnLineRequest cmd) {
        StockReadPort.StockItemSnapshot item = stockReadPort.requireStockItemSnapshot(cmd.stockItemId());
        BigDecimal qty = cmd.quantity() != null ? cmd.quantity() : item.quantity();
        if (qty.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("quantity must be > 0");
        }
        validateStockAvailableForRtv(item, qty, BigDecimal.ZERO);

        BigDecimal unitDebit = cmd.unitDebitPrice();
        UUID poLineId = cmd.purchaseOrderLineItemId();
        if (unitDebit == null) {
            unitDebit = resolveDefaultUnitDebitPrice(rtv, item, poLineId);
        }

        BigDecimal expectedRepl = cmd.expectedReplacementQty();
        if (expectedRepl == null) {
            expectedRepl = PurchaseReturnOrder.ResolutionType.REPLACEMENT.name().equals(rtv.getResolutionType())
                    ? qty
                    : BigDecimal.ZERO;
        }
        if (expectedRepl.compareTo(qty) > 0) {
            throw new ValidationException("expectedReplacementQty cannot exceed return quantity");
        }

        PurchaseReturnLineItem line = new PurchaseReturnLineItem();
        line.setPurchaseReturnOrderId(rtv.getId());
        line.setStockItemId(item.id());
        line.setPartId(item.partId());
        line.setSupplierPartId(cmd.supplierPartId());
        line.setPurchaseOrderLineItemId(poLineId);
        line.setSourceReturnOrderLineId(cmd.sourceReturnOrderLineId());
        line.setQuantity(qty);
        line.setUnitDebitPrice(unitDebit.setScale(6, RoundingMode.HALF_UP));
        line.setExpectedReplacementQty(expectedRepl);
        line.setReplacementReceivedQty(BigDecimal.ZERO);
        line.setReason(cmd.reason());
        line.setNotes(cmd.notes());
        lineRepository.saveAndFlush(line);
    }

    private void validateStockAvailableForRtv(
            StockReadPort.StockItemSnapshot item,
            BigDecimal requestedQty,
            BigDecimal currentLineQty
    ) {
        if (item.customerId() != null) {
            throw new BusinessRuleException("Stock item is held by a customer; receive customer return first");
        }
        if (item.installedInId() != null || item.building()) {
            throw new BusinessRuleException("Stock item is installed in an assembly or currently in production");
        }
        if ("RETURNED".equals(item.status()) || "DESTROYED".equals(item.status()) || "LOST".equals(item.status())) {
            throw new BusinessRuleException("Stock item in status " + item.status() + " cannot be returned to supplier");
        }
        BigDecimal alreadyPending = lineRepository.sumPendingQuantityByStockItemId(item.id()).subtract(currentLineQty).max(BigDecimal.ZERO);
        BigDecimal remainingAvailable = item.quantity().subtract(alreadyPending).max(BigDecimal.ZERO);
        if (requestedQty.compareTo(remainingAvailable) > 0) {
            throw new BusinessRuleException("Return quantity (" + requestedQty + ") exceeds available lot quantity (" + remainingAvailable + ")");
        }
    }

    private BigDecimal resolveDefaultUnitDebitPrice(
            PurchaseReturnOrder rtv,
            StockReadPort.StockItemSnapshot item,
            UUID poLineId
    ) {
        if (item.purchasePrice() != null && item.purchasePrice().compareTo(BigDecimal.ZERO) > 0) {
            if (item.currency() != null && !item.currency().equalsIgnoreCase(rtv.getCurrency())) {
                return currencyConversionPort.convert(item.purchasePrice(), item.currency(), rtv.getCurrency());
            }
            return item.purchasePrice();
        }
        if (rtv.getPurchaseOrderId() != null) {
            PurchaseOrder po = poRepository.findById(rtv.getPurchaseOrderId()).orElse(null);
            if (po != null) {
                List<PurchaseOrderLineItem> poLines = poLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
                var breakdown = OrderDiscountCalculator.compute(
                        poLines.stream()
                                .map(l -> new OrderDiscountCalculator.LineInput<>(l.getId(), l.getQuantity(), l.getUnitPrice(), l.getDiscountPercent()))
                                .toList(),
                        po.getDiscountType(),
                        po.getDiscountValue()
                );
                Optional<PurchaseOrderLineItem> matched = poLineId != null
                        ? poLines.stream().filter(l -> l.getId().equals(poLineId)).findFirst()
                        : poLines.stream().filter(l -> l.getPartId().equals(item.partId())).findFirst();
                if (matched.isPresent()) {
                    PurchaseOrderLineItem ml = matched.get();
                    var lb = breakdown.linesByKey().get(ml.getId());
                    BigDecimal effPack = lb != null && lb.effectiveUnitPrice() != null ? lb.effectiveUnitPrice() : ml.getUnitPrice();
                    BigDecimal internalCost = ml.getPackQuantity().compareTo(BigDecimal.ZERO) > 0
                            ? effPack.divide(ml.getPackQuantity(), 6, RoundingMode.HALF_UP)
                            : effPack;
                    if (!po.getCurrency().equalsIgnoreCase(rtv.getCurrency())) {
                        return currencyConversionPort.convert(internalCost, po.getCurrency(), rtv.getCurrency());
                    }
                    return internalCost;
                }
            }
        }
        return BigDecimal.ZERO;
    }

    private PurchaseReturnOrder refreshCompletionStatus(
            PurchaseReturnOrder rtv,
            List<PurchaseReturnLineItem> lines,
            List<PurchaseReturnSettlement> settlements
    ) {
        boolean allReplacementsDone = lines.stream()
                .allMatch(l -> l.remainingReplacementQty().compareTo(BigDecimal.ZERO) <= 0);
        BigDecimal remainingDebit = computeRemainingDebit(lines, settlements);
        if (allReplacementsDone && remainingDebit.compareTo(BigDecimal.ZERO) <= 0) {
            rtv.setStatus(PurchaseReturnOrder.Status.COMPLETE.name());
            if (rtv.getCompletionDate() == null) {
                rtv.setCompletionDate(LocalDate.now());
            }
            return rtvRepository.saveAndFlush(rtv);
        }
        return rtv;
    }

    private BigDecimal computeRemainingDebit(List<PurchaseReturnLineItem> lines, List<PurchaseReturnSettlement> settlements) {
        BigDecimal totalReturn = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        BigDecimal expectedReplVal = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        for (PurchaseReturnLineItem l : lines) {
            totalReturn = totalReturn.add(l.getQuantity().multiply(l.getUnitDebitPrice()).setScale(4, RoundingMode.HALF_UP));
            expectedReplVal = expectedReplVal.add(l.getExpectedReplacementQty().multiply(l.getUnitDebitPrice()).setScale(4, RoundingMode.HALF_UP));
        }
        BigDecimal expectedDebit = totalReturn.subtract(expectedReplVal).max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
        BigDecimal settled = settlements.stream()
                .map(PurchaseReturnSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(4, RoundingMode.HALF_UP);
        return expectedDebit.subtract(settled).max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
    }

    private PurchaseReturnOrder requireRtv(UUID id) {
        return rtvRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return order not found: " + id));
    }

    private PurchaseReturnOrder requireRtvForUpdate(UUID id) {
        return rtvRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return order not found: " + id));
    }

    private void requirePending(PurchaseReturnOrder rtv) {
        if (!PurchaseReturnOrder.Status.PENDING.name().equals(rtv.getStatus())) {
            throw new ConflictException("Supplier return order can only be modified in PENDING status (current: " + rtv.getStatus() + ")");
        }
    }

    private String normalizeResolution(String raw) {
        if (raw == null || raw.isBlank()) {
            return PurchaseReturnOrder.ResolutionType.REPLACEMENT.name();
        }
        try {
            return PurchaseReturnOrder.ResolutionType.valueOf(raw.trim().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid resolutionType: " + raw);
        }
    }

    private String normalizePaymentMethod(String raw, String settlementType) {
        if (raw == null || raw.isBlank()) {
            return "SUPPLIER_CREDIT_NOTE".equals(settlementType) ? "CREDIT_NOTE" : "BANK_TRANSFER";
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("CASH", "BANK_TRANSFER", "CHECK", "CREDIT_NOTE", "OTHER").contains(norm)) {
            throw new ValidationException("Invalid paymentMethod: " + raw);
        }
        return norm;
    }

    private PurchaseReturnOrderView toView(PurchaseReturnOrder rtv, boolean includeDetails) {
        Map<UUID, PartnerReadPort.CompanySummary> suppliers = partnerReadPort.getCompanySummaries(List.of(rtv.getSupplierId()));
        Map<UUID, PurchaseOrder> pos = rtv.getPurchaseOrderId() != null
                ? poRepository.findById(rtv.getPurchaseOrderId()).map(p -> Map.of(p.getId(), p)).orElse(Map.of())
                : Map.of();
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        return toView(rtv, includeDetails, suppliers, pos, null, null, baseCurrency);
    }

    private PurchaseReturnOrderView toView(
            PurchaseReturnOrder rtv,
            boolean includeDetails,
            Map<UUID, PartnerReadPort.CompanySummary> suppliersById,
            Map<UUID, PurchaseOrder> posById,
            Map<UUID, List<PurchaseReturnLineItem>> preloadedLines,
            Map<UUID, List<PurchaseReturnSettlement>> preloadedSettlements,
            String baseCurrency
    ) {
        PartnerReadPort.CompanySummary supplier = Optional.ofNullable(suppliersById.get(rtv.getSupplierId()))
                .orElseGet(() -> partnerReadPort.requireCompanySummary(rtv.getSupplierId()));
        PurchaseOrder po = rtv.getPurchaseOrderId() != null ? posById.get(rtv.getPurchaseOrderId()) : null;

        List<PurchaseReturnLineItem> lines = preloadedLines != null
                ? preloadedLines.getOrDefault(rtv.getId(), List.of())
                : lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        List<PurchaseReturnSettlement> settlements = preloadedSettlements != null
                ? preloadedSettlements.getOrDefault(rtv.getId(), List.of())
                : settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(rtv.getId());

        BigDecimal totalReturnValue = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        BigDecimal expectedReplacementValue = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        for (PurchaseReturnLineItem l : lines) {
            totalReturnValue = totalReturnValue.add(l.getQuantity().multiply(l.getUnitDebitPrice()).setScale(4, RoundingMode.HALF_UP));
            expectedReplacementValue = expectedReplacementValue.add(l.getExpectedReplacementQty().multiply(l.getUnitDebitPrice()).setScale(4, RoundingMode.HALF_UP));
        }
        BigDecimal expectedFinancialDebitTotal = totalReturnValue.subtract(expectedReplacementValue).max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
        BigDecimal settledFinancialTotal = settlements.stream()
                .map(PurchaseReturnSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(4, RoundingMode.HALF_UP);
        BigDecimal remainingDebitBalance = expectedFinancialDebitTotal.subtract(settledFinancialTotal).max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);

        String settlementStatus;
        if (expectedFinancialDebitTotal.compareTo(BigDecimal.ZERO) == 0 || remainingDebitBalance.compareTo(BigDecimal.ZERO) == 0) {
            settlementStatus = "SETTLED";
        } else if (settledFinancialTotal.compareTo(BigDecimal.ZERO) > 0) {
            settlementStatus = "PARTIALLY_SETTLED";
        } else {
            settlementStatus = "UNSETTLED";
        }

        List<PurchaseReturnLineView> lineViews = List.of();
        List<PurchaseReturnSettlementView> settlementViews = List.of();
        if (includeDetails) {
            Set<UUID> partIds = new HashSet<>();
            Set<UUID> stockIds = new HashSet<>();
            for (PurchaseReturnLineItem l : lines) {
                partIds.add(l.getPartId());
                stockIds.add(l.getStockItemId());
            }
            Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);
            Map<UUID, StockReadPort.StockItemSnapshot> stockById = stockReadPort.getStockItemSnapshots(stockIds);

            lineViews = lines.stream().map(l -> {
                CatalogReadPort.PartSummary p = partsById.get(l.getPartId());
                StockReadPort.StockItemSnapshot s = stockById.get(l.getStockItemId());
                BigDecimal lineTotal = l.getQuantity().multiply(l.getUnitDebitPrice()).setScale(4, RoundingMode.HALF_UP);
                return new PurchaseReturnLineView(
                        l.getId(),
                        l.getPurchaseReturnOrderId(),
                        l.getStockItemId(),
                        l.getPartId(),
                        p != null ? p.ipn() : "",
                        p != null ? p.name() : "",
                        p != null ? p.unit() : "pcs",
                        s != null ? s.serialNumber() : null,
                        s != null ? s.batchCode() : null,
                        l.getSupplierPartId(),
                        l.getPurchaseOrderLineItemId(),
                        l.getSourceReturnOrderLineId(),
                        l.getQuantity(),
                        l.getUnitDebitPrice(),
                        lineTotal,
                        l.getExpectedReplacementQty(),
                        l.getReplacementReceivedQty(),
                        l.remainingReplacementQty(),
                        l.getReason(),
                        l.getNotes()
                );
            }).toList();

            settlementViews = settlements.stream().map(s -> new PurchaseReturnSettlementView(
                    s.getId(),
                    s.getPurchaseReturnOrderId(),
                    s.getSettlementType(),
                    s.getAmount(),
                    s.getCurrency(),
                    s.getPaymentMethod(),
                    s.getReference(),
                    s.getSettledAt(),
                    s.getRemainingCreditAmount(),
                    s.getNotes()
            )).toList();
        }

        return new PurchaseReturnOrderView(
                rtv.getId(),
                rtv.getReference(),
                rtv.getSupplierId(),
                supplier.name(),
                rtv.getPurchaseOrderId(),
                po != null ? po.getReference() : null,
                rtv.getStatus(),
                rtv.getResolutionType(),
                rtv.getCurrency(),
                baseCurrency,
                totalReturnValue,
                expectedReplacementValue,
                expectedFinancialDebitTotal,
                settledFinancialTotal,
                remainingDebitBalance,
                settlementStatus,
                rtv.getShippedDate(),
                rtv.getTargetDate(),
                rtv.getCompletionDate(),
                rtv.getTrackingNumber(),
                rtv.getCarrier(),
                rtv.getDebitNoteReference(),
                rtv.getDescription(),
                rtv.getNotes(),
                lineViews,
                settlementViews,
                rtv.getCreatedAt(),
                rtv.getUpdatedAt()
        );
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
