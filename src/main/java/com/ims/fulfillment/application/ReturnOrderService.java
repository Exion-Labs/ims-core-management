package com.ims.fulfillment.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditService;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.fulfillment.domain.model.ReturnOrder;
import com.ims.fulfillment.domain.model.ReturnOrderLineItem;
import com.ims.fulfillment.domain.model.ReturnOrderSettlement;
import com.ims.fulfillment.domain.model.SalesOrder;
import com.ims.fulfillment.domain.model.SalesOrderAllocation;
import com.ims.fulfillment.domain.model.SalesOrderLineItem;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderSettlementRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderAllocationRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderRepository;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.PartnerReadPort;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiresFeature(Feature.RETURNS)
public class ReturnOrderService {

    public record ReturnOrderLineView(
            UUID id,
            UUID returnOrderId,
            UUID stockItemId,
            UUID partId,
            String partIpn,
            String partName,
            String partUnit,
            UUID salesOrderLineItemId,
            String serialNumber,
            String batchCode,
            BigDecimal quantity,
            BigDecimal unitCreditPrice,
            boolean priceOverridden,
            BigDecimal lineCreditTotal,
            UUID receivedLocationId,
            String outcome,
            String notes,
            PurchaseReturnReadPort.LinkedRtvLineSummary linkedRtv
    ) {}

    public record ReturnOrderSettlementView(
            UUID id,
            UUID returnOrderId,
            String settlementType,
            BigDecimal amount,
            String currency,
            String paymentMethod,
            String reference,
            Instant settledAt,
            BigDecimal remainingCreditAmount,
            String notes
    ) {}

    public record ReturnOrderView(
            UUID id,
            String reference,
            UUID customerId,
            String customerName,
            UUID salesOrderId,
            String salesOrderReference,
            UUID replacementSalesOrderId,
            String replacementSalesOrderReference,
            BigDecimal replacementOrderTotal,
            String status,
            String resolutionType,
            String currency,
            String tenantBaseCurrency,
            BigDecimal creditSubtotal,
            BigDecimal restockingFee,
            BigDecimal returnCreditTotal,
            BigDecimal netDelta,
            BigDecimal collectedTopUpTotal,
            BigDecimal refundedOrCreditedTotal,
            BigDecimal remainingBalance,
            String settlementStatus,
            String description,
            LocalDate targetDate,
            LocalDate completionDate,
            String notes,
            List<ReturnOrderLineView> lines,
            List<ReturnOrderSettlementView> settlements,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record CreateReturnOrderCommand(
            @NotNull(message = "customerId is required") UUID customerId,
            UUID salesOrderId,
            @Size(max = 24) String resolutionType,
            @Size(min = 3, max = 3) String currency,
            @PositiveOrZero(message = "restockingFee must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal restockingFee,
            @Size(max = 500) String description,
            LocalDate targetDate,
            String notes
    ) {}

    public record UpdateReturnOrderCommand(
            @Size(max = 24) String resolutionType,
            @PositiveOrZero(message = "restockingFee must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal restockingFee,
            @Size(max = 500) String description,
            LocalDate targetDate,
            String notes
    ) {}

    public record AddReturnLineCommand(
            UUID stockItemId,
            UUID partId,
            UUID salesOrderLineItemId,
            @Size(max = 100) String serialNumber,
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal quantity,
            @PositiveOrZero(message = "unitCreditPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitCreditPrice,
            String notes
    ) {}

    public record UpdateReturnLineCommand(
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal quantity,
            @PositiveOrZero(message = "unitCreditPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitCreditPrice,
            String notes
    ) {}

    public record ReceiveReturnLineCommand(
            UUID quarantineLocationId,
            @Size(max = 32) String outcome,
            String notes
    ) {}

    public record CreateOrLinkReplacementOrderCommand(
            UUID existingSalesOrderId,
            @Size(max = 500) String description,
            LocalDate targetDate,
            String notes,
            List<SalesOrderService.AddSalesOrderLineCommand> lines
    ) {}

    public record RecordReturnSettlementCommand(
            @NotBlank(message = "settlementType is required") @Size(max = 32) String settlementType,
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal amount,
            @Size(max = 32) String paymentMethod,
            @Size(max = 128) String reference,
            @Size(max = 500) String notes
    ) {}

    private final ReturnOrderRepository returnOrderRepository;
    private final ReturnOrderLineItemRepository lineItemRepository;
    private final ReturnOrderSettlementRepository settlementRepository;
    private final SalesOrderRepository salesOrderRepository;
    private final SalesOrderLineItemRepository salesOrderLineRepository;
    private final SalesOrderAllocationRepository allocationRepository;
    private final SalesOrderService salesOrderService;
    private final PartnerReadPort partnerReadPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final CatalogReadPort catalogReadPort;
    private final StockReadPort stockReadPort;
    private final StockOperationsPort stockOperationsPort;
    private final PurchaseReturnReadPort purchaseReturnReadPort;
    private final ReferenceSequenceService sequenceService;
    private final AuditService auditService;
    private final OutboxWriter outboxWriter;

    public ReturnOrderService(
            ReturnOrderRepository returnOrderRepository,
            ReturnOrderLineItemRepository lineItemRepository,
            ReturnOrderSettlementRepository settlementRepository,
            SalesOrderRepository salesOrderRepository,
            SalesOrderLineItemRepository salesOrderLineRepository,
            SalesOrderAllocationRepository allocationRepository,
            SalesOrderService salesOrderService,
            PartnerReadPort partnerReadPort,
            CurrencyConversionPort currencyConversionPort,
            CatalogReadPort catalogReadPort,
            StockReadPort stockReadPort,
            StockOperationsPort stockOperationsPort,
            PurchaseReturnReadPort purchaseReturnReadPort,
            ReferenceSequenceService sequenceService,
            AuditService auditService,
            OutboxWriter outboxWriter
    ) {
        this.returnOrderRepository = returnOrderRepository;
        this.lineItemRepository = lineItemRepository;
        this.settlementRepository = settlementRepository;
        this.salesOrderRepository = salesOrderRepository;
        this.salesOrderLineRepository = salesOrderLineRepository;
        this.allocationRepository = allocationRepository;
        this.salesOrderService = salesOrderService;
        this.partnerReadPort = partnerReadPort;
        this.currencyConversionPort = currencyConversionPort;
        this.catalogReadPort = catalogReadPort;
        this.stockReadPort = stockReadPort;
        this.stockOperationsPort = stockOperationsPort;
        this.purchaseReturnReadPort = purchaseReturnReadPort;
        this.sequenceService = sequenceService;
        this.auditService = auditService;
        this.outboxWriter = outboxWriter;
    }

    @Transactional(readOnly = true)
    public Page<ReturnOrderView> searchReturnOrders(String q, String status, Pageable pageable) {
        Specification<ReturnOrder> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (q != null && !q.isBlank()) {
                String pattern = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("reference")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("description"), "")), pattern)
                ));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status.trim().toUpperCase(Locale.ROOT)));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        Page<ReturnOrder> page = returnOrderRepository.findAll(spec, pageable);
        List<ReturnOrder> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(ro -> toView(ro, false, Map.of(), Map.of(), Map.of(), Map.of(), null));
        }
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        Set<UUID> roIds = new HashSet<>();
        Set<UUID> customerIds = new HashSet<>();
        Set<UUID> soIds = new HashSet<>();
        for (ReturnOrder ro : content) {
            roIds.add(ro.getId());
            if (ro.getCustomerId() != null) customerIds.add(ro.getCustomerId());
            if (ro.getSalesOrderId() != null) soIds.add(ro.getSalesOrderId());
            if (ro.getReplacementSalesOrderId() != null) soIds.add(ro.getReplacementSalesOrderId());
        }
        Map<UUID, PartnerReadPort.CompanySummary> customersById = partnerReadPort.getCompanySummaries(customerIds);
        Map<UUID, List<ReturnOrderLineItem>> linesByRo = new HashMap<>();
        for (ReturnOrderLineItem l : lineItemRepository.findByReturnOrderIdInOrderByCreatedAtAsc(roIds)) {
            linesByRo.computeIfAbsent(l.getReturnOrderId(), k -> new ArrayList<>()).add(l);
        }
        Map<UUID, List<ReturnOrderSettlement>> settlementsByRo = new HashMap<>();
        for (ReturnOrderSettlement s : settlementRepository.findByReturnOrderIdInOrderBySettledAtAsc(roIds)) {
            settlementsByRo.computeIfAbsent(s.getReturnOrderId(), k -> new ArrayList<>()).add(s);
        }
        Map<UUID, SalesOrder> sosById = new HashMap<>();
        if (!soIds.isEmpty()) {
            for (SalesOrder so : salesOrderRepository.findAllById(soIds)) {
                sosById.put(so.getId(), so);
            }
        }
        return page.map(ro -> toView(ro, false, customersById, sosById, linesByRo, settlementsByRo, baseCurrency));
    }

    @Transactional(readOnly = true)
    public ReturnOrderView getReturnOrder(UUID id) {
        return toView(requireReturnOrder(id), true);
    }

    @Transactional
    public ReturnOrderView createReturnOrder(CreateReturnOrderCommand cmd) {
        if (cmd.customerId() == null) {
            throw new ValidationException("customerId is required");
        }
        PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(cmd.customerId());
        SalesOrder linkedSo = null;
        if (cmd.salesOrderId() != null) {
            linkedSo = salesOrderRepository.findById(cmd.salesOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Sales order not found: " + cmd.salesOrderId()));
            if (!linkedSo.getCustomerId().equals(customer.id())) {
                throw new BusinessRuleException("Sales order does not belong to this customer");
            }
        }
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        String currency = cmd.currency() != null && !cmd.currency().isBlank()
                ? cmd.currency().trim().toUpperCase(Locale.ROOT)
                : (linkedSo != null ? linkedSo.getCurrency() : baseCurrency);

        ReturnOrder ro = new ReturnOrder();
        ro.setReference(sequenceService.nextReference("RMA"));
        ro.setCustomerId(customer.id());
        ro.setSalesOrderId(linkedSo != null ? linkedSo.getId() : null);
        ro.setStatus("PENDING");
        ro.setCurrency(currency);
        ro.setResolutionType(normalizeResolution(cmd.resolutionType()));
        ro.setRestockingFee(cmd.restockingFee() != null ? cmd.restockingFee().setScale(4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        ro.setDescription(cmd.description());
        ro.setTargetDate(cmd.targetDate());
        ro.setNotes(cmd.notes());
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        auditService.record("ReturnOrder", saved.getId(), "CREATE", Map.of("reference", saved.getReference()), null);
        outboxWriter.enqueue("return_order.created", "ReturnOrder", saved.getId(), Map.of("reference", saved.getReference()));
        return toView(saved, true);
    }

    @Transactional
    public ReturnOrderView updateReturnOrder(UUID id, UpdateReturnOrderCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(id);
        if ("CANCELLED".equals(ro.getStatus())) {
            throw new ConflictException("Cannot update a cancelled return order");
        }
        if (cmd.resolutionType() != null) {
            ro.setResolutionType(normalizeResolution(cmd.resolutionType()));
        }
        if (cmd.restockingFee() != null) {
            ro.setRestockingFee(cmd.restockingFee().setScale(4, RoundingMode.HALF_UP));
        }
        if (cmd.description() != null) ro.setDescription(cmd.description());
        if (cmd.targetDate() != null) ro.setTargetDate(cmd.targetDate());
        if (cmd.notes() != null) ro.setNotes(cmd.notes());
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        return toView(saved, true);
    }

    @Transactional
    public ReturnOrderView addLineItem(UUID returnOrderId, AddReturnLineCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("COMPLETE".equals(ro.getStatus()) || "CANCELLED".equals(ro.getStatus())) {
            throw new BusinessRuleException("Cannot modify return order in status " + ro.getStatus());
        }
        if (cmd.stockItemId() == null && cmd.partId() == null) {
            throw new ValidationException("Either stockItemId (shipped lot) or partId (counter return) is required");
        }

        UUID resolvedPartId;
        UUID resolvedStockId = null;
        String resolvedSerial = cmd.serialNumber();
        BigDecimal qty;

        if (cmd.stockItemId() != null) {
            StockReadPort.StockItemSnapshot item = stockReadPort.requireStockItemSnapshot(cmd.stockItemId());
            if (item.customerId() == null || !item.customerId().equals(ro.getCustomerId())) {
                throw new BusinessRuleException("Stock item is not assigned to this customer");
            }
            qty = cmd.quantity() != null ? cmd.quantity() : item.quantity();
            if (qty.compareTo(BigDecimal.ZERO) <= 0) {
                throw new ValidationException("quantity must be > 0");
            }
            BigDecimal alreadyPending = lineItemRepository.sumPendingQuantityByStockItemId(item.id());
            BigDecimal availableToReturn = item.quantity().subtract(alreadyPending).max(BigDecimal.ZERO);
            if (qty.compareTo(availableToReturn) > 0) {
                throw new BusinessRuleException("Return quantity (" + qty + ") exceeds remaining shipped stock quantity (" + availableToReturn + ")");
            }
            resolvedPartId = item.partId();
            resolvedStockId = item.id();
            if (resolvedSerial == null) {
                resolvedSerial = item.serialNumber();
            }
        } else {
            CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(cmd.partId());
            resolvedPartId = part.id();
            qty = cmd.quantity() != null ? cmd.quantity() : BigDecimal.ONE;
            if (qty.compareTo(BigDecimal.ZERO) <= 0) {
                throw new ValidationException("quantity must be > 0");
            }
        }

        SalesOrderLineItem matchedSoLine = resolveSalesOrderLine(ro, resolvedStockId, resolvedPartId, cmd.salesOrderLineItemId());
        BigDecimal unitCredit;
        boolean priceOverridden = cmd.unitCreditPrice() != null;
        if (priceOverridden) {
            unitCredit = cmd.unitCreditPrice().setScale(6, RoundingMode.HALF_UP);
        } else if (matchedSoLine != null) {
            unitCredit = computeEffectiveUnitPriceFromSoLine(matchedSoLine, ro.getCurrency());
        } else {
            unitCredit = BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP);
        }

        ReturnOrderLineItem line = new ReturnOrderLineItem();
        line.setReturnOrderId(ro.getId());
        line.setStockItemId(resolvedStockId);
        line.setPartId(resolvedPartId);
        line.setSalesOrderLineItemId(matchedSoLine != null ? matchedSoLine.getId() : null);
        line.setSerialNumber(resolvedSerial);
        line.setQuantity(qty);
        line.setUnitCreditPrice(unitCredit);
        line.setPriceOverridden(priceOverridden);
        line.setOutcome("PENDING");
        line.setNotes(cmd.notes());
        lineItemRepository.saveAndFlush(line);

        if ("PENDING".equals(ro.getStatus())) {
            ro.setStatus("IN_PROGRESS");
            returnOrderRepository.saveAndFlush(ro);
        }
        return toView(ro, true);
    }

    @Transactional
    public ReturnOrderView updateLineItem(UUID returnOrderId, UUID lineId, UpdateReturnLineCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("COMPLETE".equals(ro.getStatus()) || "CANCELLED".equals(ro.getStatus())) {
            throw new BusinessRuleException("Cannot modify return order in status " + ro.getStatus());
        }
        ReturnOrderLineItem line = lineItemRepository.findById(lineId)
                .filter(l -> l.getReturnOrderId().equals(ro.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Return order line not found"));
        if (!"PENDING".equals(line.getOutcome())) {
            throw new ConflictException("Cannot edit a return line after it has been received (" + line.getOutcome() + ")");
        }
        if (line.getStockItemId() != null) {
            StockReadPort.StockItemSnapshot item = stockReadPort.requireStockItemSnapshot(line.getStockItemId());
            BigDecimal otherPending = lineItemRepository.sumPendingQuantityByStockItemId(item.id())
                    .subtract(line.getQuantity()).max(BigDecimal.ZERO);
            BigDecimal available = item.quantity().subtract(otherPending).max(BigDecimal.ZERO);
            if (cmd.quantity().compareTo(available) > 0) {
                throw new BusinessRuleException("Return quantity (" + cmd.quantity() + ") exceeds remaining shipped stock (" + available + ")");
            }
        }
        line.setQuantity(cmd.quantity());
        if (cmd.unitCreditPrice() != null) {
            line.setUnitCreditPrice(cmd.unitCreditPrice().setScale(6, RoundingMode.HALF_UP));
            line.setPriceOverridden(true);
        }
        if (cmd.notes() != null) line.setNotes(cmd.notes());
        lineItemRepository.saveAndFlush(line);
        return toView(ro, true);
    }

    @Transactional
    public ReturnOrderView deleteLineItem(UUID returnOrderId, UUID lineId) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("COMPLETE".equals(ro.getStatus()) || "CANCELLED".equals(ro.getStatus())) {
            throw new BusinessRuleException("Cannot modify return order in status " + ro.getStatus());
        }
        ReturnOrderLineItem line = lineItemRepository.findById(lineId)
                .filter(l -> l.getReturnOrderId().equals(ro.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Return order line not found"));
        if (!"PENDING".equals(line.getOutcome())) {
            throw new ConflictException("Cannot delete a return line after it has been received (" + line.getOutcome() + ")");
        }
        lineItemRepository.delete(line);
        lineItemRepository.flush();
        return toView(ro, true);
    }

    @Transactional
    public ReturnOrderView receiveLineItem(UUID returnOrderId, UUID lineId, ReceiveReturnLineCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("CANCELLED".equals(ro.getStatus())) {
            throw new ConflictException("Cannot receive lines on a cancelled return order");
        }
        ReturnOrderLineItem line = lineItemRepository.findById(lineId)
                .filter(l -> l.getReturnOrderId().equals(ro.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Return order line not found"));
        if (!"PENDING".equals(line.getOutcome())) {
            throw new ConflictException("Return line has already been dispositioned (" + line.getOutcome() + ")");
        }

        String outcome = cmd.outcome() != null ? cmd.outcome().trim().toUpperCase(Locale.ROOT) : "QUARANTINED";
        String targetStatus = switch (outcome) {
            case "OK", "RESTOCK", "RETURN" -> "OK";
            case "SCRAP", "DAMAGED" -> "DAMAGED";
            case "REJECTED" -> "REJECTED";
            default -> "QUARANTINED";
        };
        String trackingNote = "RMA " + ro.getReference() + " (" + outcome + ")" + (cmd.notes() != null ? ": " + cmd.notes() : "");

        if (line.getStockItemId() != null) {
            StockReadPort.StockItemSnapshot returned = stockOperationsPort.returnStockItemFromCustomer(
                    line.getStockItemId(),
                    line.getQuantity(),
                    cmd.quarantineLocationId(),
                    targetStatus,
                    trackingNote
            );
            line.setStockItemId(returned.id());
        } else {
            if (cmd.quarantineLocationId() == null) {
                throw new ValidationException("Receiving location is required for walk-in counter returns");
            }
            StockReadPort.StockItemView created = stockOperationsPort.createStock(new StockOperationsPort.CreateStockSpec(
                    line.getPartId(),
                    cmd.quarantineLocationId(),
                    line.getQuantity(),
                    line.getSerialNumber(),
                    null,
                    targetStatus,
                    null,
                    null,
                    ro.getCurrency(),
                    null,
                    false,
                    null,
                    trackingNote
            ));
            line.setStockItemId(created.id());
        }

        line.setReceivedLocationId(cmd.quarantineLocationId());
        line.setOutcome(outcome);
        if (cmd.notes() != null) line.setNotes(cmd.notes());
        lineItemRepository.saveAndFlush(line);

        List<ReturnOrderLineItem> allLines = lineItemRepository.findByReturnOrderIdOrderByCreatedAtAsc(ro.getId());
        boolean allProcessed = !allLines.isEmpty() && allLines.stream().noneMatch(l -> "PENDING".equals(l.getOutcome()));
        if (allProcessed) {
            ro.setStatus("COMPLETE");
            ro.setCompletionDate(LocalDate.now());
        } else {
            ro.setStatus("IN_PROGRESS");
        }
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        auditService.record("ReturnOrder", saved.getId(), "STATUS_CHANGE",
                Map.of("outcome", line.getOutcome(), "status", saved.getStatus()), null);
        return toView(saved, true);
    }

    @Transactional
    public ReturnOrderView createOrLinkReplacementOrder(UUID returnOrderId, CreateOrLinkReplacementOrderCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("CANCELLED".equals(ro.getStatus())) {
            throw new ConflictException("Cannot link a replacement order to a cancelled return order");
        }
        if (ro.getReplacementSalesOrderId() != null) {
            throw new ConflictException("Return order already has a linked replacement sales order");
        }

        UUID replacementSoId;
        if (cmd != null && cmd.existingSalesOrderId() != null) {
            SalesOrder existing = salesOrderRepository.findById(cmd.existingSalesOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Sales order not found: " + cmd.existingSalesOrderId()));
            if (!existing.getCustomerId().equals(ro.getCustomerId())) {
                throw new BusinessRuleException("Replacement sales order must belong to the same customer");
            }
            if (!existing.getCurrency().equalsIgnoreCase(ro.getCurrency())) {
                throw new BusinessRuleException("Replacement sales order currency (" + existing.getCurrency() + ") must match RMA currency (" + ro.getCurrency() + ")");
            }
            if ("CANCELLED".equals(existing.getStatus())) {
                throw new BusinessRuleException("Cannot link a cancelled sales order as replacement");
            }
            replacementSoId = existing.getId();
        } else {
            String desc = cmd != null && cmd.description() != null && !cmd.description().isBlank()
                    ? cmd.description()
                    : "Replacement for " + ro.getReference();
            SalesOrderService.SalesOrderView created = salesOrderService.createSalesOrder(
                    new SalesOrderService.CreateSalesOrderCommand(
                            ro.getCustomerId(),
                            ro.getReference(),
                            desc,
                            ro.getCurrency(),
                            cmd != null ? cmd.targetDate() : null,
                            cmd != null ? cmd.notes() : null,
                            "NONE",
                            BigDecimal.ZERO
                    )
            );
            if (cmd != null && cmd.lines() != null) {
                for (SalesOrderService.AddSalesOrderLineCommand lineCmd : cmd.lines()) {
                    salesOrderService.addLineItem(created.id(), lineCmd);
                }
            }
            replacementSoId = created.id();
        }

        ro.setReplacementSalesOrderId(replacementSoId);
        if (ReturnOrder.ResolutionType.REFUND.name().equals(ro.getResolutionType())
                || ReturnOrder.ResolutionType.STORE_CREDIT.name().equals(ro.getResolutionType())) {
            ro.setResolutionType(ReturnOrder.ResolutionType.EXCHANGE.name());
        }
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        auditService.record("ReturnOrder", saved.getId(), "REPLACEMENT_LINKED",
                Map.of("replacementSalesOrderId", replacementSoId.toString()), null);
        return toView(saved, true);
    }

    @Transactional
    public ReturnOrderView recordSettlement(UUID returnOrderId, RecordReturnSettlementCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("CANCELLED".equals(ro.getStatus())) {
            throw new ConflictException("Cannot record settlement on a cancelled return order");
        }

        String settlementType = cmd.settlementType().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("CUSTOMER_REFUND", "CUSTOMER_PAYMENT", "STORE_CREDIT").contains(settlementType)) {
            throw new ValidationException("settlementType must be CUSTOMER_REFUND, CUSTOMER_PAYMENT, or STORE_CREDIT");
        }
        String method = normalizePaymentMethod(cmd.paymentMethod(), settlementType);

        ReturnOrderView current = toView(ro, true);
        BigDecimal remaining = current.remainingBalance();
        BigDecimal amount = cmd.amount().setScale(4, RoundingMode.HALF_UP);

        if ("CUSTOMER_PAYMENT".equals(settlementType)) {
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessRuleException("No top-up payment is due from the customer (remainingBalance: " + remaining + ")");
            }
            if (amount.compareTo(remaining) > 0) {
                throw new BusinessRuleException("Top-up payment (" + amount + ") exceeds balance due from customer (" + remaining + ")");
            }
        } else {
            if (remaining.compareTo(BigDecimal.ZERO) >= 0) {
                throw new BusinessRuleException("No refund or store credit is due to the customer (remainingBalance: " + remaining + ")");
            }
            BigDecimal refundDue = remaining.abs();
            if (amount.compareTo(refundDue) > 0) {
                throw new BusinessRuleException("Refund/credit amount (" + amount + ") exceeds credit due to customer (" + refundDue + ")");
            }
        }

        ReturnOrderSettlement settlement = new ReturnOrderSettlement();
        settlement.setReturnOrderId(ro.getId());
        settlement.setSettlementType(settlementType);
        settlement.setAmount(amount);
        settlement.setCurrency(ro.getCurrency());
        settlement.setPaymentMethod(method);
        settlement.setReference(cmd.reference());
        settlement.setSettledAt(Instant.now());
        settlement.setRemainingCreditAmount("STORE_CREDIT".equals(settlementType) ? amount : null);
        settlement.setNotes(cmd.notes());
        settlementRepository.saveAndFlush(settlement);

        auditService.record("ReturnOrder", ro.getId(), "SETTLEMENT_RECORDED",
                Map.of("type", settlementType, "amount", amount.toPlainString()), null);
        outboxWriter.enqueue("return_order.settled", "ReturnOrder", ro.getId(),
                Map.of("reference", ro.getReference(), "settlementType", settlementType, "amount", amount.toPlainString()));
        return toView(ro, true);
    }

    @Transactional
    public ReturnOrderView cancelReturnOrder(UUID returnOrderId) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("CANCELLED".equals(ro.getStatus())) {
            throw new ConflictException("Return order is already cancelled");
        }
        List<ReturnOrderLineItem> lines = lineItemRepository.findByReturnOrderIdOrderByCreatedAtAsc(ro.getId());
        boolean anyReceived = lines.stream().anyMatch(l -> !"PENDING".equals(l.getOutcome()));
        if (anyReceived) {
            throw new BusinessRuleException("Cannot cancel a return order after physical stock has been received");
        }
        if (!settlementRepository.findByReturnOrderIdOrderBySettledAtAsc(ro.getId()).isEmpty()) {
            throw new BusinessRuleException("Cannot cancel a return order with recorded financial settlements");
        }
        ro.setStatus("CANCELLED");
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        auditService.record("ReturnOrder", saved.getId(), "STATUS_CHANGE", Map.of("status", "CANCELLED"), null);
        return toView(saved, true);
    }

    @Transactional(readOnly = true)
    public String renderBasicDocumentHtml(UUID returnOrderId) {
        ReturnOrderView ro = getReturnOrder(returnOrderId);
        StringBuilder rows = new StringBuilder();
        for (ReturnOrderLineView l : ro.lines()) {
            rows.append("<tr>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7'>").append(escapeHtml(l.partIpn())).append(" — ").append(escapeHtml(l.partName())).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7'>").append(escapeHtml(l.outcome())).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7;text-align:right'>").append(l.quantity()).append(" ").append(escapeHtml(l.partUnit())).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7;text-align:right'>").append(l.unitCreditPrice()).append(" ").append(escapeHtml(ro.currency())).append("</td>")
                    .append("<td style='padding:8px;border-bottom:1px solid #e4e4e7;text-align:right;font-weight:600'>").append(l.lineCreditTotal()).append(" ").append(escapeHtml(ro.currency())).append("</td>")
                    .append("</tr>");
        }
        return """
                <!DOCTYPE html>
                <html><head><meta charset="utf-8"><title>%s</title></head>
                <body style="font-family:Inter,system-ui,sans-serif;color:#18181B;padding:32px;max-width:860px;margin:auto">
                  <div style="display:flex;justify-content:space-between;border-bottom:2px solid #18181B;padding-bottom:16px">
                    <div>
                      <h1 style="margin:0;font-size:22px">RETURN CREDIT / EXCHANGE %s</h1>
                      <p style="margin:4px 0;color:#52525B">Customer: <strong>%s</strong></p>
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
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7">Outcome</th>
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7;text-align:right">Qty</th>
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7;text-align:right">Unit Credit</th>
                        <th style="padding:8px;border-bottom:1px solid #e4e4e7;text-align:right">Line Credit</th>
                      </tr>
                    </thead>
                    <tbody>%s</tbody>
                  </table>
                  <div style="margin-top:24px;text-align:right;font-size:14px;line-height:1.7">
                    <div>Return Credit Total: <strong>%s %s</strong></div>
                    <div>Replacement Order Total: %s %s</div>
                    <div style="font-size:16px;margin-top:6px">Remaining Balance: <strong>%s %s</strong> (%s)</div>
                  </div>
                </body></html>
                """.formatted(
                escapeHtml(ro.reference()),
                escapeHtml(ro.reference()),
                escapeHtml(ro.customerName()),
                escapeHtml(ro.status()),
                escapeHtml(ro.resolutionType()),
                escapeHtml(ro.currency()),
                rows.toString(),
                ro.returnCreditTotal(), escapeHtml(ro.currency()),
                ro.replacementOrderTotal(), escapeHtml(ro.currency()),
                ro.remainingBalance(), escapeHtml(ro.currency()), escapeHtml(ro.settlementStatus())
        );
    }

    private SalesOrderLineItem resolveSalesOrderLine(
            ReturnOrder ro,
            UUID stockItemId,
            UUID partId,
            UUID explicitSoLineId
    ) {
        if (explicitSoLineId != null) {
            SalesOrderLineItem line = salesOrderLineRepository.findById(explicitSoLineId)
                    .orElseThrow(() -> new ResourceNotFoundException("Sales order line not found: " + explicitSoLineId));
            SalesOrder so = salesOrderRepository.findById(line.getSalesOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Sales order not found"));
            if (!so.getCustomerId().equals(ro.getCustomerId()) || !line.getPartId().equals(partId)) {
                throw new BusinessRuleException("Sales order line does not match return customer or part");
            }
            return line;
        }

        if (stockItemId != null) {
            StockReadPort.StockItemSnapshot snap = stockReadPort.requireStockItemSnapshot(stockItemId);
            List<UUID> lookupIds = snap.parentItemId() != null
                    ? List.of(snap.id(), snap.parentItemId())
                    : List.of(snap.id());
            List<SalesOrderAllocation> allocs = allocationRepository.findByStockItemIdInAndShippedTrue(lookupIds);
            if (!allocs.isEmpty()) {
                List<UUID> soLineIds = allocs.stream().map(SalesOrderAllocation::getLineItemId).distinct().toList();
                List<SalesOrderLineItem> candidates = salesOrderLineRepository.findAllById(soLineIds);
                if (ro.getSalesOrderId() != null) {
                    Optional<SalesOrderLineItem> onLinkedSo = candidates.stream()
                            .filter(l -> l.getSalesOrderId().equals(ro.getSalesOrderId()))
                            .findFirst();
                    if (onLinkedSo.isPresent()) return onLinkedSo.get();
                }
                if (!candidates.isEmpty()) return candidates.get(0);
            }
        }

        if (ro.getSalesOrderId() != null) {
            return salesOrderLineRepository.findBySalesOrderIdOrderByCreatedAtAsc(ro.getSalesOrderId()).stream()
                    .filter(l -> l.getPartId().equals(partId))
                    .findFirst()
                    .orElse(null);
        }
        return null;
    }

    private BigDecimal computeEffectiveUnitPriceFromSoLine(SalesOrderLineItem soLine, String targetCurrency) {
        SalesOrder so = salesOrderRepository.findById(soLine.getSalesOrderId()).orElse(null);
        if (so == null) return BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP);
        List<SalesOrderLineItem> soLines = salesOrderLineRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        var breakdown = computeSalesOrderBreakdown(so, soLines);
        var lb = breakdown.linesByKey().get(soLine.getId());
        BigDecimal unit = lb != null && lb.effectiveUnitPrice() != null ? lb.effectiveUnitPrice() : BigDecimal.ZERO;
        if (!so.getCurrency().equalsIgnoreCase(targetCurrency)) {
            return currencyConversionPort.convert(unit, so.getCurrency(), targetCurrency).setScale(6, RoundingMode.HALF_UP);
        }
        return unit.setScale(6, RoundingMode.HALF_UP);
    }

    private OrderDiscountCalculator.OrderBreakdown<UUID> computeSalesOrderBreakdown(SalesOrder so, List<SalesOrderLineItem> lines) {
        List<OrderDiscountCalculator.LineInput<UUID>> inputs = lines.stream().map(line -> {
            BigDecimal normalizedPrice = line.getSalePrice();
            if (normalizedPrice != null
                    && line.getSalePriceCurrency() != null
                    && !line.getSalePriceCurrency().equalsIgnoreCase(so.getCurrency())) {
                normalizedPrice = currencyConversionPort.convert(normalizedPrice, line.getSalePriceCurrency(), so.getCurrency());
            }
            return new OrderDiscountCalculator.LineInput<>(line.getId(), line.getQuantity(), normalizedPrice, line.getDiscountPercent());
        }).toList();
        return OrderDiscountCalculator.compute(inputs, so.getDiscountType(), so.getDiscountValue());
    }

    private ReturnOrder requireReturnOrder(UUID id) {
        return returnOrderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Return order not found"));
    }

    private ReturnOrder requireReturnOrderForUpdate(UUID id) {
        return returnOrderRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Return order not found"));
    }

    private String normalizeResolution(String raw) {
        if (raw == null || raw.isBlank()) {
            return ReturnOrder.ResolutionType.REFUND.name();
        }
        try {
            return ReturnOrder.ResolutionType.valueOf(raw.trim().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid resolutionType: " + raw);
        }
    }

    private String normalizePaymentMethod(String raw, String settlementType) {
        if (raw == null || raw.isBlank()) {
            return "STORE_CREDIT".equals(settlementType) ? "STORE_CREDIT" : "CASH";
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("CASH", "CARD", "BANK_TRANSFER", "CHECK", "STORE_CREDIT", "OTHER").contains(norm)) {
            throw new ValidationException("Invalid paymentMethod: " + raw);
        }
        return norm;
    }

    private ReturnOrderView toView(ReturnOrder ro, boolean includeLines) {
        Map<UUID, PartnerReadPort.CompanySummary> customers = ro.getCustomerId() != null
                ? partnerReadPort.getCompanySummaries(List.of(ro.getCustomerId()))
                : Map.of();
        Map<UUID, SalesOrder> sos = new HashMap<>();
        if (ro.getSalesOrderId() != null) {
            salesOrderRepository.findById(ro.getSalesOrderId()).ifPresent(so -> sos.put(so.getId(), so));
        }
        if (ro.getReplacementSalesOrderId() != null) {
            salesOrderRepository.findById(ro.getReplacementSalesOrderId()).ifPresent(so -> sos.put(so.getId(), so));
        }
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        return toView(ro, includeLines, customers, sos, null, null, baseCurrency);
    }

    private ReturnOrderView toView(
            ReturnOrder ro,
            boolean includeLines,
            Map<UUID, PartnerReadPort.CompanySummary> customersById,
            Map<UUID, SalesOrder> sosById,
            Map<UUID, List<ReturnOrderLineItem>> preloadedLines,
            Map<UUID, List<ReturnOrderSettlement>> preloadedSettlements,
            String baseCurrency
    ) {
        PartnerReadPort.CompanySummary customer = Optional.ofNullable(customersById.get(ro.getCustomerId()))
                .orElseGet(() -> partnerReadPort.requireCompanySummary(ro.getCustomerId()));
        SalesOrder origSo = ro.getSalesOrderId() != null ? sosById.get(ro.getSalesOrderId()) : null;
        SalesOrder replSo = ro.getReplacementSalesOrderId() != null ? sosById.get(ro.getReplacementSalesOrderId()) : null;

        List<ReturnOrderLineItem> lines = preloadedLines != null
                ? preloadedLines.getOrDefault(ro.getId(), List.of())
                : lineItemRepository.findByReturnOrderIdOrderByCreatedAtAsc(ro.getId());
        List<ReturnOrderSettlement> settlements = preloadedSettlements != null
                ? preloadedSettlements.getOrDefault(ro.getId(), List.of())
                : settlementRepository.findByReturnOrderIdOrderBySettledAtAsc(ro.getId());

        // Preload original SO breakdowns for exact penny-remainder preservation on full-line returns
        Map<UUID, OrderDiscountCalculator.OrderBreakdown<UUID>> soBreakdowns = new HashMap<>();
        Map<UUID, SalesOrderLineItem> soLinesById = new HashMap<>();
        Set<UUID> linkedSoLineIds = new HashSet<>();
        for (ReturnOrderLineItem l : lines) {
            if (l.getSalesOrderLineItemId() != null) linkedSoLineIds.add(l.getSalesOrderLineItemId());
        }
        if (!linkedSoLineIds.isEmpty()) {
            for (SalesOrderLineItem sol : salesOrderLineRepository.findAllById(linkedSoLineIds)) {
                soLinesById.put(sol.getId(), sol);
                if (!soBreakdowns.containsKey(sol.getSalesOrderId())) {
                    SalesOrder so = sosById.getOrDefault(sol.getSalesOrderId(),
                            salesOrderRepository.findById(sol.getSalesOrderId()).orElse(null));
                    if (so != null) {
                        soBreakdowns.put(so.getId(), computeSalesOrderBreakdown(
                                so, salesOrderLineRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId())));
                        sosById.putIfAbsent(so.getId(), so);
                    }
                }
            }
        }

        BigDecimal creditSubtotal = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        Map<UUID, BigDecimal> lineTotals = new HashMap<>();
        for (ReturnOrderLineItem l : lines) {
            BigDecimal lineTotal;
            if ("REJECTED".equals(l.getOutcome())) {
                lineTotal = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
            } else if (!l.isPriceOverridden() && l.getSalesOrderLineItemId() != null) {
                SalesOrderLineItem sol = soLinesById.get(l.getSalesOrderLineItemId());
                SalesOrder so = sol != null ? sosById.get(sol.getSalesOrderId()) : null;
                var bd = sol != null ? soBreakdowns.get(sol.getSalesOrderId()) : null;
                var lb = bd != null ? bd.linesByKey().get(sol.getId()) : null;
                if (sol != null && so != null && lb != null
                        && l.getQuantity().compareTo(sol.getQuantity()) == 0
                        && so.getCurrency().equalsIgnoreCase(ro.getCurrency())) {
                    lineTotal = lb.effectiveLineTotal().setScale(4, RoundingMode.HALF_UP);
                } else {
                    lineTotal = l.getQuantity().multiply(l.getUnitCreditPrice()).setScale(4, RoundingMode.HALF_UP);
                }
            } else {
                lineTotal = l.getQuantity().multiply(l.getUnitCreditPrice()).setScale(4, RoundingMode.HALF_UP);
            }
            lineTotals.put(l.getId(), lineTotal);
            creditSubtotal = creditSubtotal.add(lineTotal);
        }

        BigDecimal restockingFee = (ro.getRestockingFee() != null ? ro.getRestockingFee() : BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
        BigDecimal returnCreditTotal = creditSubtotal.subtract(restockingFee).max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);

        BigDecimal replacementOrderTotal = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        if (replSo != null && !"CANCELLED".equals(replSo.getStatus())) {
            List<SalesOrderLineItem> replLines = salesOrderLineRepository.findBySalesOrderIdOrderByCreatedAtAsc(replSo.getId());
            BigDecimal replInSoCurrency = computeSalesOrderBreakdown(replSo, replLines).netMerchandiseTotal();
            replacementOrderTotal = replSo.getCurrency().equalsIgnoreCase(ro.getCurrency())
                    ? replInSoCurrency.setScale(4, RoundingMode.HALF_UP)
                    : currencyConversionPort.convert(replInSoCurrency, replSo.getCurrency(), ro.getCurrency()).setScale(4, RoundingMode.HALF_UP);
        }

        BigDecimal netDelta = replacementOrderTotal.subtract(returnCreditTotal).setScale(4, RoundingMode.HALF_UP);
        BigDecimal collectedTopUp = settlements.stream()
                .filter(s -> "CUSTOMER_PAYMENT".equals(s.getSettlementType()))
                .map(ReturnOrderSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(4, RoundingMode.HALF_UP);
        BigDecimal refundedOrCredited = settlements.stream()
                .filter(s -> "CUSTOMER_REFUND".equals(s.getSettlementType()) || "STORE_CREDIT".equals(s.getSettlementType()))
                .map(ReturnOrderSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(4, RoundingMode.HALF_UP);
        BigDecimal remainingBalance = netDelta.subtract(collectedTopUp).add(refundedOrCredited).setScale(4, RoundingMode.HALF_UP);

        String settlementStatus;
        if (remainingBalance.compareTo(BigDecimal.ZERO) == 0) {
            settlementStatus = "SETTLED";
        } else if (collectedTopUp.compareTo(BigDecimal.ZERO) > 0 || refundedOrCredited.compareTo(BigDecimal.ZERO) > 0) {
            settlementStatus = "PARTIALLY_SETTLED";
        } else {
            settlementStatus = "UNSETTLED";
        }

        List<ReturnOrderLineView> lineViews = List.of();
        List<ReturnOrderSettlementView> settlementViews = List.of();
        if (includeLines) {
            Set<UUID> stockIds = new HashSet<>();
            Set<UUID> partIds = new HashSet<>();
            Set<UUID> rmaLineIds = new HashSet<>();
            for (ReturnOrderLineItem l : lines) {
                if (l.getStockItemId() != null) stockIds.add(l.getStockItemId());
                partIds.add(l.getPartId());
                rmaLineIds.add(l.getId());
            }
            Map<UUID, StockReadPort.StockItemSnapshot> stockById = stockReadPort.getStockItemSnapshots(stockIds);
            Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);
            Map<UUID, PurchaseReturnReadPort.LinkedRtvLineSummary> linkedRtvs = purchaseReturnReadPort.findBySourceReturnOrderLineIds(rmaLineIds);

            lineViews = lines.stream().map(line -> {
                StockReadPort.StockItemSnapshot si = line.getStockItemId() != null ? stockById.get(line.getStockItemId()) : null;
                CatalogReadPort.PartSummary part = partsById.get(line.getPartId());
                return new ReturnOrderLineView(
                        line.getId(),
                        line.getReturnOrderId(),
                        line.getStockItemId(),
                        line.getPartId(),
                        part != null ? part.ipn() : "",
                        part != null ? part.name() : "",
                        part != null ? part.unit() : "pcs",
                        line.getSalesOrderLineItemId(),
                        line.getSerialNumber() != null ? line.getSerialNumber() : (si != null ? si.serialNumber() : null),
                        si != null ? si.batchCode() : null,
                        line.getQuantity(),
                        line.getUnitCreditPrice(),
                        line.isPriceOverridden(),
                        lineTotals.getOrDefault(line.getId(), BigDecimal.ZERO),
                        line.getReceivedLocationId(),
                        line.getOutcome(),
                        line.getNotes(),
                        linkedRtvs.get(line.getId())
                );
            }).toList();

            settlementViews = settlements.stream().map(s -> new ReturnOrderSettlementView(
                    s.getId(),
                    s.getReturnOrderId(),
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

        return new ReturnOrderView(
                ro.getId(),
                ro.getReference(),
                ro.getCustomerId(),
                customer.name(),
                ro.getSalesOrderId(),
                origSo != null ? origSo.getReference() : null,
                ro.getReplacementSalesOrderId(),
                replSo != null ? replSo.getReference() : null,
                replacementOrderTotal,
                ro.getStatus(),
                ro.getResolutionType(),
                ro.getCurrency(),
                baseCurrency,
                creditSubtotal,
                restockingFee,
                returnCreditTotal,
                netDelta,
                collectedTopUp,
                refundedOrCredited,
                remainingBalance,
                settlementStatus,
                ro.getDescription(),
                ro.getTargetDate(),
                ro.getCompletionDate(),
                ro.getNotes(),
                lineViews,
                settlementViews,
                ro.getCreatedAt(),
                ro.getUpdatedAt()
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
