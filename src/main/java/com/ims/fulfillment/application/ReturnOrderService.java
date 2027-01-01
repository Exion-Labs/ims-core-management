package com.ims.fulfillment.application;

import com.ims.accounting.spi.MoneyAccountPort;
import com.ims.accounting.spi.SalesPostingPort;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.FulfillmentAuditEntry;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.ReturnOrderSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.RmaLineSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.RmaSettlementSnapshot;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.common.time.BusinessDateService;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.fulfillment.domain.model.ReturnOrder;
import com.ims.fulfillment.domain.model.ReturnOrderLineItem;
import com.ims.fulfillment.domain.model.ReturnOrderSettlement;
import com.ims.fulfillment.domain.model.SalesOrder;
import com.ims.fulfillment.domain.model.SalesOrderAllocation;
import com.ims.fulfillment.domain.model.SalesOrderLineItem;
import com.ims.fulfillment.domain.model.SalesOrderPayment;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderSettlementRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderAllocationRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderPaymentRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderRepository;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.CustomerProvisioningPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.purchasing.spi.PurchaseReturnReadPort;
import com.ims.shared.HtmlDocumentBuilder;
import com.ims.shared.Money;
import com.ims.shared.OrderDiscountCalculator;
import com.ims.shared.PaymentTermsUtils;
import com.ims.shared.WalkInGuest;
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
            String notes,
            boolean voided,
            Instant voidedAt,
            String voidReason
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
            BigDecimal replacementOrderPaid,
            BigDecimal replacementCreditApplied,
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
            BigDecimal originalSoTotalAmount,
            BigDecimal originalSoPaidAmount,
            BigDecimal originalSoBalanceDue,
            BigDecimal maxInvoiceOffsetAmount,
            BigDecimal maxRefundOrCreditAmount,
            BigDecimal customerOpenReceivableInBase,
            String description,
            LocalDate targetDate,
            LocalDate completionDate,
            String notes,
            List<ReturnOrderLineView> lines,
            List<ReturnOrderSettlementView> settlements,
            Instant createdAt,
            Instant updatedAt,
            String guestName
    ) {}

    public record CreateReturnOrderCommand(
            @NotNull(message = "customerId is required") UUID customerId,
            UUID salesOrderId,
            @Size(max = 24) String resolutionType,
            @Size(min = 3, max = 3) String currency,
            @PositiveOrZero(message = "restockingFee must be >= 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal restockingFee,
            @Size(max = 500) String description,
            LocalDate targetDate,
            String notes
    ) {}

    public record UpdateReturnOrderCommand(
            @Size(max = 24) String resolutionType,
            @PositiveOrZero(message = "restockingFee must be >= 0")
            @Digits(integer = 15, fraction = 2)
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
            String notes,
            @PositiveOrZero(message = "unitCost must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitCost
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
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount,
            @Size(max = 32) String paymentMethod,
            @Size(max = 128) String reference,
            @Size(max = 500) String notes,
            UUID moneyAccountId
    ) {}

    private final ReturnOrderRepository returnOrderRepository;
    private final ReturnOrderLineItemRepository lineItemRepository;
    private final ReturnOrderSettlementRepository settlementRepository;
    private final SalesOrderRepository salesOrderRepository;
    private final SalesOrderLineItemRepository salesOrderLineRepository;
    private final SalesOrderAllocationRepository allocationRepository;
    private final SalesOrderPaymentRepository salesOrderPaymentRepository;
    private final SalesOrderService salesOrderService;
    private final PartnerReadPort partnerReadPort;
    private final CustomerProvisioningPort customerProvisioningPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final CatalogReadPort catalogReadPort;
    private final StockReadPort stockReadPort;
    private final StockOperationsPort stockOperationsPort;
    private final PurchaseReturnReadPort purchaseReturnReadPort;
    private final ReferenceSequenceService sequenceService;
    private final AuditRecorder auditRecorder;
    private final BusinessDateService businessDates;
    private final OutboxWriter outboxWriter;
    private final MoneyAccountPort moneyAccounts;
    private final SalesPostingPort ledger;

    public ReturnOrderService(
            ReturnOrderRepository returnOrderRepository,
            ReturnOrderLineItemRepository lineItemRepository,
            ReturnOrderSettlementRepository settlementRepository,
            SalesOrderRepository salesOrderRepository,
            SalesOrderLineItemRepository salesOrderLineRepository,
            SalesOrderAllocationRepository allocationRepository,
            SalesOrderPaymentRepository salesOrderPaymentRepository,
            SalesOrderService salesOrderService,
            PartnerReadPort partnerReadPort,
            CustomerProvisioningPort customerProvisioningPort,
            CurrencyConversionPort currencyConversionPort,
            CatalogReadPort catalogReadPort,
            StockReadPort stockReadPort,
            StockOperationsPort stockOperationsPort,
            PurchaseReturnReadPort purchaseReturnReadPort,
            ReferenceSequenceService sequenceService,
            AuditRecorder auditRecorder,
            BusinessDateService businessDates,
            OutboxWriter outboxWriter,
            MoneyAccountPort moneyAccounts,
            SalesPostingPort ledger
    ) {
        this.returnOrderRepository = returnOrderRepository;
        this.lineItemRepository = lineItemRepository;
        this.settlementRepository = settlementRepository;
        this.salesOrderRepository = salesOrderRepository;
        this.salesOrderLineRepository = salesOrderLineRepository;
        this.allocationRepository = allocationRepository;
        this.salesOrderPaymentRepository = salesOrderPaymentRepository;
        this.salesOrderService = salesOrderService;
        this.partnerReadPort = partnerReadPort;
        this.customerProvisioningPort = customerProvisioningPort;
        this.currencyConversionPort = currencyConversionPort;
        this.catalogReadPort = catalogReadPort;
        this.stockReadPort = stockReadPort;
        this.stockOperationsPort = stockOperationsPort;
        this.purchaseReturnReadPort = purchaseReturnReadPort;
        this.sequenceService = sequenceService;
        this.auditRecorder = auditRecorder;
        this.businessDates = businessDates;
        this.outboxWriter = outboxWriter;
        this.moneyAccounts = moneyAccounts;
        this.ledger = ledger;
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
        if (customer.walkIn() && cmd.salesOrderId() == null) {
            throw new BusinessRuleException("WALK_IN_RETURN_ORDER_REQUIRED",
                    "Select the original sales order. The walk-in record is shared by unrelated guests.");
        }
        SalesOrder linkedSo = null;
        if (cmd.salesOrderId() != null) {
            linkedSo = salesOrderRepository.findById(cmd.salesOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Sales order not found: " + cmd.salesOrderId()));
            if (!linkedSo.getCustomerId().equals(customer.id())) {
                throw new BusinessRuleException("Sales order does not belong to this customer");
            }
        }
        String currency = currencyConversionPort.requireTenantBaseCurrency(cmd.currency());
        if (linkedSo != null && !linkedSo.getCurrency().equalsIgnoreCase(currency)) {
            throw new BusinessRuleException("RMA currency (" + currency + ") must match linked sales order currency (" + linkedSo.getCurrency() + ")");
        }

        ReturnOrder ro = new ReturnOrder();
        ro.setReference(sequenceService.nextReference("RMA"));
        ro.setCustomerId(customer.id());
        ro.setSalesOrderId(linkedSo != null ? linkedSo.getId() : null);
        ro.setStatus("PENDING");
        ro.setCurrency(currency);
        ro.setResolutionType(normalizeResolution(cmd.resolutionType()));
        ro.setRestockingFee(cmd.restockingFee() != null ? cmd.restockingFee().setScale(Money.SCALE, Money.ROUNDING) : BigDecimal.ZERO);
        ro.setDescription(cmd.description());
        ro.setTargetDate(cmd.targetDate());
        ro.setNotes(cmd.notes());
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        ReturnOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.createRma(toRmaSnapshot(view)));
        outboxWriter.enqueue("return_order.created", "ReturnOrder", saved.getId(), Map.of("reference", saved.getReference()));
        return view;
    }

    @Transactional
    public ReturnOrderView updateReturnOrder(UUID id, UpdateReturnOrderCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(id);
        if ("CANCELLED".equals(ro.getStatus())) {
            throw new ConflictException("Cannot update a cancelled return order");
        }
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));
        String resolutionType = cmd.resolutionType() != null ? normalizeResolution(cmd.resolutionType()) : ro.getResolutionType();
        BigDecimal restockingFee = cmd.restockingFee() != null
                ? cmd.restockingFee().setScale(Money.SCALE, Money.ROUNDING) : ro.getRestockingFee();
        if (!resolutionType.equals(ro.getResolutionType()) || restockingFee.compareTo(ro.getRestockingFee()) != 0) {
            assertCreditTermsEditable(ro);
        }
        ro.setResolutionType(resolutionType);
        ro.setRestockingFee(restockingFee);
        if (cmd.description() != null) ro.setDescription(cmd.description());
        if (cmd.targetDate() != null) ro.setTargetDate(cmd.targetDate());
        if (cmd.notes() != null) ro.setNotes(cmd.notes());
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        refreshExchangeCredit(ro);
        ReturnOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.editRma(before, toRmaSnapshot(view)));
        return view;
    }

    /** The guest of the original order, or null for a registered customer. */
    private WalkInGuest guestOf(ReturnOrder ro) {
        if (!customerProvisioningPort.isWalkInCustomer(ro.getCustomerId())) {
            return null;
        }
        return Optional.ofNullable(ro.getSalesOrderId())
                .flatMap(salesOrderRepository::findById)
                .filter(SalesOrder::isWalkIn)
                .map(so -> new WalkInGuest(so.getGuestName(), so.getGuestPhone()))
                // Returns from earlier versions may not refer to an order.
                .orElseGet(() -> new WalkInGuest("Walk-in guest", null));
    }

    private void assertCreditTermsEditable(ReturnOrder ro) {
        if ("COMPLETE".equals(ro.getStatus())) {
            throw new ConflictException("Cannot change the restocking fee or resolution after the return is complete");
        }
        boolean settled = settlementRepository.findByReturnOrderIdOrderBySettledAtAsc(ro.getId()).stream()
                .anyMatch(ReturnOrderService::isManualSettlement);
        if (settled) {
            throw new ConflictException("Cannot change the restocking fee or resolution while the return has an active settlement; void it first");
        }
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
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));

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
            if (part.isService()) {
                throw new BusinessRuleException("SERVICE_CANNOT_BE_RETURNED: '" + part.ipn() + "' is a service and cannot be returned to stock");
            }
            resolvedPartId = part.id();
            qty = cmd.quantity() != null ? cmd.quantity() : BigDecimal.ONE;
            if (qty.compareTo(BigDecimal.ZERO) <= 0) {
                throw new ValidationException("quantity must be > 0");
            }
        }

        SalesOrderLineItem matchedSoLine = resolveSalesOrderLine(ro, resolvedStockId, resolvedPartId, cmd.salesOrderLineItemId());
        if (customerProvisioningPort.isWalkInCustomer(ro.getCustomerId())
                && (matchedSoLine == null || !matchedSoLine.getSalesOrderId().equals(ro.getSalesOrderId()))) {
            throw new BusinessRuleException("WALK_IN_RETURN_LINE",
                    "The item is not on the original sales order. The walk-in record is shared by unrelated guests.");
        }
        BigDecimal unitCredit;
        boolean priceOverridden = cmd.unitCreditPrice() != null;
        if (priceOverridden) {
            unitCredit = cmd.unitCreditPrice().setScale(6, RoundingMode.HALF_UP);
        } else if (matchedSoLine != null) {
            unitCredit = computeEffectiveUnitPriceFromSoLine(matchedSoLine, ro.getCurrency());
        } else {
            unitCredit = null;
        }
        if (unitCredit == null) {
            throw new ValidationException("unitCreditPrice is required because no sales order price is available "
                    + "(enter 0 if no credit is due)");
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
        ReturnOrderView view = toView(ro, true);
        auditRecorder.record(FulfillmentAuditEntry.editRma(before, toRmaSnapshot(view)));
        return view;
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
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));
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
        ReturnOrderView view = toView(ro, true);
        auditRecorder.record(FulfillmentAuditEntry.editRma(before, toRmaSnapshot(view)));
        return view;
    }

    /** Enters the credit price of a line that was saved at zero because the price was missing, even after receipt. */
    @Transactional
    public ReturnOrderView enterMissingLinePrice(UUID returnOrderId, UUID lineId, BigDecimal unitCreditPrice, String reason) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        ReturnOrderLineItem line = lineItemRepository.findById(lineId)
                .filter(l -> l.getReturnOrderId().equals(ro.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Return order line not found"));
        if ("CANCELLED".equals(ro.getStatus()) || line.getUnitCreditPrice().signum() != 0) {
            throw new ConflictException("A price has already been entered, or the return is cancelled");
        }
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));
        line.setUnitCreditPrice(unitCreditPrice);
        line.setPriceOverridden(true);
        line.setCreditAmount(null);
        lineItemRepository.saveAndFlush(line);
        refreshExchangeCredit(ro);
        ReturnOrderView view = toView(ro, true);
        auditRecorder.record(FulfillmentAuditEntry.rmaAction(
                AuditAction.ENTER_MISSING_PRICE, before, toRmaSnapshot(view), reason, Map.of("lineId", lineId.toString())));
        return view;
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
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));
        lineItemRepository.delete(line);
        lineItemRepository.flush();
        ReturnOrderView view = toView(ro, true);
        auditRecorder.record(FulfillmentAuditEntry.editRma(before, toRmaSnapshot(view)));
        return view;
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
        ReturnOrderView current = toView(ro, true);
        ReturnOrderSnapshot before = toRmaSnapshot(current);

        String outcome = cmd.outcome() != null ? cmd.outcome().trim().toUpperCase(Locale.ROOT) : "QUARANTINED";
        String targetStatus = switch (outcome) {
            case "OK", "RESTOCK", "RETURN" -> "OK";
            case "SCRAP", "DAMAGED" -> "DAMAGED";
            case "REJECTED" -> "REJECTED";
            default -> "QUARANTINED";
        };
        String trackingNote = "RMA " + ro.getReference() + " (" + outcome + ")" + (cmd.notes() != null ? ": " + cmd.notes() : "");

        boolean soldOnOrder = line.getStockItemId() != null || line.getSalesOrderLineItemId() != null;
        if (soldOnOrder && cmd.unitCost() != null) {
            throw new BusinessRuleException("The cost of goods sold on an order comes from the original shipment; "
                    + "use Correct cost on the stock item if that cost is wrong");
        }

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
                    soldOnOrder ? originalUnitCost(line) : cmd.unitCost(),
                    ro.getCurrency(),
                    null,
                    false,
                    null,
                    trackingNote
            ));
            line.setStockItemId(created.id());
        }

        BigDecimal credit = "REJECTED".equals(outcome) ? Money.ZERO : current.lines().stream()
                .filter(l -> l.id().equals(line.getId())).findFirst().orElseThrow().lineCreditTotal();
        line.setCreditAmount(credit);
        line.setReceivedLocationId(cmd.quarantineLocationId());
        line.setOutcome(outcome);
        if (cmd.notes() != null) line.setNotes(cmd.notes());
        lineItemRepository.saveAndFlush(line);
        UUID soldOnOrderId = line.getSalesOrderLineItemId() == null ? ro.getSalesOrderId()
                : salesOrderLineRepository.findById(line.getSalesOrderLineItemId()).orElseThrow().getSalesOrderId();
        if (soldOnOrderId != null) {
            salesOrderService.assertCreditsWithinDelivered(soldOnOrderId);
        }

        List<ReturnOrderLineItem> allLines = lineItemRepository.findByReturnOrderIdOrderByCreatedAtAsc(ro.getId());
        boolean allProcessed = !allLines.isEmpty() && allLines.stream().noneMatch(l -> "PENDING".equals(l.getOutcome()));
        if (allProcessed) {
            ro.setStatus("COMPLETE");
            ro.setCompletionDate(businessDates.today());
        } else {
            ro.setStatus("IN_PROGRESS");
        }
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        ledger.returnReceived(ledgerReturn(ro), line.getId(), line.getPartId(), businessDates.today(), credit,
                Money.round(stockReadPort.requireStockItemSnapshot(line.getStockItemId()).bookValue()));
        refreshExchangeCredit(ro);
        ReturnOrderView view = toView(saved, true);
        recordRestockingFee(ro, view);
        auditRecorder.record(FulfillmentAuditEntry.rmaAction(
                AuditAction.RECEIVE, before, toRmaSnapshot(view), null,
                Map.of("outcome", line.getOutcome(), "lineId", line.getId().toString())
        ));
        return view;
    }

    /**
     * Records the credit and the fee of goods returned to an earlier version, and applies exchange credit that was left
     * on the return. Called when the books start.
     */
    @Transactional
    public void recordMissingAmounts() {
        for (UUID id : returnOrderRepository.findWithMissingAmounts()) {
            ReturnOrder ro = requireReturnOrderForUpdate(id);
            ReturnOrderView view = toView(ro, true);
            List<ReturnOrderLineItem> lines = lineItemRepository.findByReturnOrderIdOrderByCreatedAtAsc(id);
            for (ReturnOrderLineItem line : lines) {
                if (!"PENDING".equals(line.getOutcome()) && line.getCreditAmount() == null) {
                    line.setCreditAmount(view.lines().stream().filter(l -> l.id().equals(line.getId())).findFirst().orElseThrow()
                            .lineCreditTotal());
                }
            }
            lineItemRepository.saveAllAndFlush(lines);
            if (ro.getRecognizedFee() == null) {
                recordRestockingFee(ro, view);
            }
        }
        returnOrderRepository.findReplacementOrderIds().forEach(salesOrderService::refreshExchangeCredit);
    }

    /** The fee is income once the return is complete or has a settlement. It is taken back if that no longer applies. */
    private void recordRestockingFee(ReturnOrder ro, ReturnOrderView view) {
        boolean due = "COMPLETE".equals(ro.getStatus()) || view.settlements().stream()
                .anyMatch(s -> !s.voided() && !ReturnOrderSettlement.REPLACEMENT_ORDER_CREDIT.equals(s.settlementType()));
        BigDecimal fee = due ? view.restockingFee().min(view.creditSubtotal()) : Money.ZERO;
        BigDecimal change = ro.getRecognizedFee() != null ? fee.subtract(ro.getRecognizedFee()) : Money.ZERO;
        ro.setRecognizedFee(fee);
        returnOrderRepository.saveAndFlush(ro);
        if (change.signum() != 0) {
            ledger.restockingFeeChanged(ledgerReturn(ro), businessDates.today(), change);
        }
    }

    private static SalesPostingPort.Return ledgerReturn(ReturnOrder ro) {
        return new SalesPostingPort.Return(ro.getId(), ro.getReference(), ro.getCustomerId());
    }

    /** The amount is what the customer pays, so a refund is negative. */
    private static SalesPostingPort.Settlement ledgerSettlement(ReturnOrderSettlement settlement) {
        BigDecimal amount = Money.round(settlement.getAmount());
        return new SalesPostingPort.Settlement(settlement.getId(),
                "CUSTOMER_REFUND".equals(settlement.getSettlementType()) ? amount.negate() : amount, settlement.getMoneyAccountId());
    }

    private static boolean movesMoney(String settlementType) {
        return "CUSTOMER_REFUND".equals(settlementType) || "CUSTOMER_PAYMENT".equals(settlementType);
    }

    /**
     * The cost of the lots shipped for the order line. The result is null (unknown) when any of those costs is unknown,
     * or when the lots had different costs and the serial number does not show which one came back.
     */
    private BigDecimal originalUnitCost(ReturnOrderLineItem line) {
        List<UUID> shippedIds = allocationRepository.findByLineItemIdOrderByCreatedAtAsc(line.getSalesOrderLineItemId()).stream()
                .filter(SalesOrderAllocation::isShipped)
                .map(SalesOrderAllocation::getStockItemId)
                .distinct()
                .toList();
        Collection<StockReadPort.StockItemSnapshot> lots = stockReadPort.getStockItemSnapshots(shippedIds).values();
        if (line.getSerialNumber() != null) {
            Optional<StockReadPort.StockItemSnapshot> sameSerial = lots.stream()
                    .filter(l -> line.getSerialNumber().equalsIgnoreCase(l.serialNumber()))
                    .findFirst();
            if (sameSerial.isPresent()) {
                return sameSerial.get().purchasePrice();
            }
        }
        if (lots.isEmpty() || lots.stream().anyMatch(l -> l.purchasePrice() == null)) {
            return null;
        }
        BigDecimal cost = lots.iterator().next().purchasePrice();
        return lots.stream().allMatch(l -> l.purchasePrice().compareTo(cost) == 0) ? cost : null;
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
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));

        UUID replacementSoId;
        if (cmd != null && cmd.existingSalesOrderId() != null && cmd.existingSalesOrderId().equals(ro.getSalesOrderId())) {
            throw new BusinessRuleException("The original sales order cannot be its own replacement");
        }
        if (cmd != null && cmd.existingSalesOrderId() != null) {
            SalesOrder existing = salesOrderRepository.findById(cmd.existingSalesOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Sales order not found: " + cmd.existingSalesOrderId()));
            if (!existing.getCustomerId().equals(ro.getCustomerId())) {
                throw new BusinessRuleException("Replacement sales order must belong to the same customer");
            }
            if (existing.isWalkIn() && !guestOf(ro).name().equalsIgnoreCase(existing.getGuestName())) {
                throw new BusinessRuleException("Replacement sales order must belong to the same walk-in guest");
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
            WalkInGuest guest = guestOf(ro);
            var order = new SalesOrderService.CreateSalesOrderCommand(
                    guest != null ? null : ro.getCustomerId(),
                    ro.getReference(),
                    desc,
                    ro.getCurrency(),
                    cmd != null ? cmd.targetDate() : null,
                    cmd != null ? cmd.notes() : null,
                    "NONE",
                    BigDecimal.ZERO,
                    null,
                    null
            );
            SalesOrderService.SalesOrderView created = guest != null
                    ? salesOrderService.createWalkInOrder(guest, order)
                    : salesOrderService.createSalesOrder(order);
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
        refreshExchangeCredit(ro);
        ReturnOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.rmaAction(
                AuditAction.LINK_REPLACEMENT, before, toRmaSnapshot(view), null,
                Map.of("replacementSalesOrderId", replacementSoId.toString())
        ));
        return view;
    }

    @Transactional
    public ReturnOrderView recordSettlement(UUID returnOrderId, RecordReturnSettlementCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("CANCELLED".equals(ro.getStatus())) {
            throw new ConflictException("Cannot record settlement on a cancelled return order");
        }
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));

        String settlementType = cmd.settlementType().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("CUSTOMER_REFUND", "CUSTOMER_PAYMENT", "STORE_CREDIT", "INVOICE_BALANCE_OFFSET").contains(settlementType)) {
            throw new ValidationException("settlementType must be CUSTOMER_REFUND, CUSTOMER_PAYMENT, STORE_CREDIT, or INVOICE_BALANCE_OFFSET");
        }
        String method = normalizePaymentMethod(cmd.paymentMethod(), settlementType);
        moneyAccounts.check(cmd.moneyAccountId(), movesMoney(settlementType));
        if ("STORE_CREDIT".equals(settlementType) && customerProvisioningPort.isWalkInCustomer(ro.getCustomerId())) {
            throw new BusinessRuleException("WALK_IN_STORE_CREDIT",
                    "Store credit cannot be kept for a walk-in guest because the record is shared. Refund the guest instead.");
        }

        SalesOrder linkedSo = null;
        if ("INVOICE_BALANCE_OFFSET".equals(settlementType)) {
            if (ro.getSalesOrderId() == null) {
                throw new BusinessRuleException("INVOICE_BALANCE_OFFSET requires a linked salesOrderId on the RMA");
            }
            linkedSo = salesOrderRepository.findByIdForUpdate(ro.getSalesOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Linked sales order not found"));
            if ("CANCELLED".equals(linkedSo.getStatus())) {
                throw new ConflictException("Cannot offset against a cancelled sales order");
            }
            if (!linkedSo.getCurrency().equalsIgnoreCase(ro.getCurrency())) {
                throw new BusinessRuleException("Linked sales order currency (" + linkedSo.getCurrency() + ") does not match RMA currency (" + ro.getCurrency() + ")");
            }
        } else if (("CUSTOMER_REFUND".equals(settlementType) || "STORE_CREDIT".equals(settlementType))
                && ro.getSalesOrderId() != null) {
            linkedSo = salesOrderRepository.findByIdForUpdate(ro.getSalesOrderId()).orElse(null);
        }

        ReturnOrderView current = toView(ro, true);
        BigDecimal remaining = current.remainingBalance();
        BigDecimal amount = cmd.amount().setScale(Money.SCALE, Money.ROUNDING);

        if ("CUSTOMER_PAYMENT".equals(settlementType)) {
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessRuleException("No top-up payment is due from the customer (remainingBalance: " + remaining + ")");
            }
            if (amount.compareTo(remaining) > 0) {
                throw new BusinessRuleException("Top-up payment (" + amount + ") exceeds balance due from customer (" + remaining + ")");
            }
        } else if ("INVOICE_BALANCE_OFFSET".equals(settlementType)) {
            if (remaining.compareTo(BigDecimal.ZERO) >= 0) {
                throw new BusinessRuleException("No credit is due to the customer (remainingBalance: " + remaining + ")");
            }
            BigDecimal maxOffset = current.maxInvoiceOffsetAmount() != null ? current.maxInvoiceOffsetAmount() : BigDecimal.ZERO;
            if (amount.compareTo(maxOffset) > 0) {
                throw new BusinessRuleException("Offset amount (" + amount + ") exceeds max invoice balance offset (" + maxOffset + ")");
            }

            ReturnOrderSettlement settlement = new ReturnOrderSettlement();
            settlement.setReturnOrderId(ro.getId());
            settlement.populate(
                    settlementType,
                    amount,
                    ro.getCurrency(),
                    method,
                    cmd.reference() != null ? cmd.reference() : linkedSo.getReference(),
                    null,
                    cmd.notes()
            );
            settlement = settlementRepository.saveAndFlush(settlement);

            SalesOrderPayment sop = new SalesOrderPayment();
            sop.setSalesOrderId(linkedSo.getId());
            sop.setAmount(amount);
            sop.setCurrency(linkedSo.getCurrency());
            sop.setPaymentMethod("RMA_OFFSET");
            sop.setSourceRmaSettlementId(settlement.getId());
            sop.setReference(ro.getReference());
            sop.setPaidAt(settlement.getSettledAt());
            sop.setNotes(cmd.notes());
            salesOrderPaymentRepository.saveAndFlush(sop);
            ledger.paymentRecorded(SalesOrderService.ledgerOrder(linkedSo), SalesOrderService.ledgerPayment(sop),
                    businessDates.toDate(sop.getPaidAt()));

            syncSalesOrderPaymentStatus(linkedSo);
            refreshExchangeCredit(ro);

            ReturnOrderView view = toView(ro, true);
            recordRestockingFee(ro, view);
            auditRecorder.record(FulfillmentAuditEntry.rmaAction(
                    AuditAction.RECORD_SETTLEMENT, before, toRmaSnapshot(view), null,
                    Map.of("type", settlementType, "amount", amount.toPlainString(), "salesOrderId", linkedSo.getId().toString())
            ));
            outboxWriter.enqueue("return_order.settled", "ReturnOrder", ro.getId(),
                    Map.of("reference", ro.getReference(), "settlementType", settlementType, "amount", amount.toPlainString()));
            return view;
        } else {
            if (remaining.compareTo(BigDecimal.ZERO) >= 0) {
                throw new BusinessRuleException("No refund or store credit is due to the customer (remainingBalance: " + remaining + ")");
            }
            BigDecimal refundDue = remaining.abs();
            if (amount.compareTo(refundDue) > 0) {
                throw new BusinessRuleException("Refund/credit amount (" + amount + ") exceeds credit due to customer (" + refundDue + ")");
            }
            if (current.maxRefundOrCreditAmount() != null && amount.compareTo(current.maxRefundOrCreditAmount()) > 0) {
                throw new BusinessRuleException(
                        "Refund/store credit (" + amount + ") exceeds eligible paid amount (" + current.maxRefundOrCreditAmount()
                                + "); offset the unpaid invoice balance (" + current.originalSoBalanceDue() + ") first"
                );
            }
        }

        ReturnOrderSettlement settlement = new ReturnOrderSettlement();
        settlement.setReturnOrderId(ro.getId());
        settlement.populate(
                settlementType,
                amount,
                ro.getCurrency(),
                method,
                cmd.reference(),
                "STORE_CREDIT".equals(settlementType) ? amount : null,
                cmd.notes()
        );
        settlement.setMoneyAccountId(cmd.moneyAccountId());
        settlementRepository.saveAndFlush(settlement);
        if (movesMoney(settlementType)) {
            ledger.returnSettled(ledgerReturn(ro), ledgerSettlement(settlement), businessDates.toDate(settlement.getSettledAt()));
        }
        refreshExchangeCredit(ro);

        ReturnOrderView view = toView(ro, true);
        recordRestockingFee(ro, view);
        auditRecorder.record(FulfillmentAuditEntry.rmaAction(
                AuditAction.RECORD_SETTLEMENT, before, toRmaSnapshot(view), null,
                Map.of("type", settlementType, "amount", amount.toPlainString())
        ));
        outboxWriter.enqueue("return_order.settled", "ReturnOrder", ro.getId(),
                Map.of("reference", ro.getReference(), "settlementType", settlementType, "amount", amount.toPlainString()));
        return view;
    }

    @Transactional
    public ReturnOrderView voidSettlement(UUID returnOrderId, UUID settlementId, SalesOrderService.VoidPaymentCommand cmd) {
        ReturnOrder ro = requireReturnOrderForUpdate(returnOrderId);
        if ("CANCELLED".equals(ro.getStatus())) {
            throw new ConflictException("Cannot void settlement on a cancelled return order");
        }
        ReturnOrderSettlement preCheck = settlementRepository.findById(settlementId)
                .filter(s -> s.getReturnOrderId().equals(ro.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Return order settlement not found: " + settlementId));
        if (preCheck.isVoided()) {
            throw new ConflictException("Settlement is already voided");
        }
        if (ReturnOrderSettlement.REPLACEMENT_ORDER_CREDIT.equals(preCheck.getSettlementType())) {
            throw new BusinessRuleException("The credit of an exchange is applied automatically; change the return or the replacement order instead");
        }

        UUID returnedThrough = cmd != null ? cmd.moneyAccountId() : null;
        moneyAccounts.checkVoid(preCheck.getMoneyAccountId(), returnedThrough, movesMoney(preCheck.getSettlementType()));

        // Lock linked SalesOrder before ReturnOrderSettlement to match SalesOrderService.voidPayment lock order
        SalesOrder linkedSo = null;
        if ("INVOICE_BALANCE_OFFSET".equals(preCheck.getSettlementType())) {
            UUID linkedSoId = salesOrderPaymentRepository.findBySourceRmaSettlementIdAndVoidedFalse(preCheck.getId())
                    .map(SalesOrderPayment::getSalesOrderId)
                    .orElse(ro.getSalesOrderId());
            if (linkedSoId != null) {
                linkedSo = salesOrderRepository.findByIdForUpdate(linkedSoId).orElse(null);
            }
        }

        ReturnOrderSettlement settlement = settlementRepository.findByIdForUpdate(settlementId)
                .filter(s -> s.getReturnOrderId().equals(ro.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Return order settlement not found: " + settlementId));
        if (settlement.isVoided()) {
            throw new ConflictException("Settlement is already voided");
        }
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));

        if ("STORE_CREDIT".equals(settlement.getSettlementType())) {
            BigDecimal rem = settlement.getRemainingCreditAmount() != null ? settlement.getRemainingCreditAmount() : BigDecimal.ZERO;
            if (rem.compareTo(settlement.getAmount()) < 0) {
                throw new BusinessRuleException("Cannot void STORE_CREDIT that has already been partially or fully redeemed on a sales order");
            }
        }

        String reason = cmd != null && cmd.reason() != null && !cmd.reason().isBlank() ? cmd.reason().trim() : null;
        Instant now = Instant.now();

        if ("INVOICE_BALANCE_OFFSET".equals(settlement.getSettlementType())) {
            final SalesOrder lockedSo = linkedSo;
            salesOrderPaymentRepository.findBySourceRmaSettlementIdAndVoidedFalse(settlement.getId())
                    .ifPresent(sop -> {
                        SalesOrder soToSync = lockedSo != null && lockedSo.getId().equals(sop.getSalesOrderId())
                                ? lockedSo
                                : salesOrderRepository.findByIdForUpdate(sop.getSalesOrderId()).orElse(null);
                        sop.setVoided(true);
                        sop.setVoidedAt(now);
                        sop.setVoidReason(reason);
                        salesOrderPaymentRepository.saveAndFlush(sop);
                        if (soToSync != null) {
                            ledger.paymentVoided(SalesOrderService.ledgerOrder(soToSync), SalesOrderService.ledgerPayment(sop), null,
                                    businessDates.toDate(now));
                            syncSalesOrderPaymentStatus(soToSync);
                        }
                    });
        }

        settlement.setVoided(true);
        settlement.setVoidedAt(now);
        settlement.setVoidReason(reason);
        settlementRepository.saveAndFlush(settlement);
        if (movesMoney(settlement.getSettlementType())) {
            ledger.returnSettlementVoided(ledgerReturn(ro), ledgerSettlement(settlement), returnedThrough, businessDates.toDate(now));
        }
        refreshExchangeCredit(ro);

        ReturnOrderView view = toView(ro, true);
        recordRestockingFee(ro, view);
        auditRecorder.record(FulfillmentAuditEntry.rmaAction(
                AuditAction.VOID_SETTLEMENT, before, toRmaSnapshot(view), reason,
                Map.of("settlementId", settlement.getId().toString(), "amount", settlement.getAmount().toPlainString())
        ));
        return view;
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
        boolean hasActiveSettlements = settlementRepository.findByReturnOrderIdOrderBySettledAtAsc(ro.getId()).stream()
                .anyMatch(s -> !s.isVoided());
        if (hasActiveSettlements) {
            throw new BusinessRuleException("Cannot cancel a return order with recorded financial settlements");
        }
        ReturnOrderSnapshot before = toRmaSnapshot(toView(ro, true));
        ro.setStatus("CANCELLED");
        ReturnOrder saved = returnOrderRepository.saveAndFlush(ro);
        ReturnOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.rmaAction(AuditAction.CANCEL, before, toRmaSnapshot(view), null, Map.of()));
        return view;
    }

    private ReturnOrderSnapshot toRmaSnapshot(ReturnOrderView v) {
        List<RmaLineSnapshot> lineSnaps = v.lines() != null ? v.lines().stream().map(l -> new RmaLineSnapshot(
                l.id(), l.partId(), l.partIpn(), l.stockItemId(), l.quantity(),
                l.receivedLocationId() != null ? l.quantity() : BigDecimal.ZERO,
                l.unitCreditPrice(), null, l.outcome()
        )).toList() : List.of();
        List<RmaSettlementSnapshot> settleSnaps = v.settlements() != null ? v.settlements().stream().map(s -> new RmaSettlementSnapshot(
                s.id(), s.settlementType(), s.amount(), s.remainingCreditAmount(),
                s.currency(), s.reference(), s.voided(), s.voidReason()
        )).toList() : List.of();
        return new ReturnOrderSnapshot(
                v.id(), v.reference(), v.customerId(), v.customerName(), v.salesOrderId(),
                v.salesOrderReference(), v.replacementSalesOrderId(), v.status(), v.currency(),
                v.returnCreditTotal(), v.targetDate(), v.notes(), lineSnaps, settleSnaps
        );
    }

    @Transactional(readOnly = true)
    public String renderBasicDocumentHtml(UUID returnOrderId) {
        ReturnOrderView ro = getReturnOrder(returnOrderId);
        String escCurrency = HtmlDocumentBuilder.escape(ro.currency());
        StringBuilder rows = new StringBuilder();
        for (ReturnOrderLineView l : ro.lines()) {
            rows.append("<tr>")
                    .append(HtmlDocumentBuilder.tdLeft(HtmlDocumentBuilder.escape(l.partIpn()) + " — " + HtmlDocumentBuilder.escape(l.partName())))
                    .append(HtmlDocumentBuilder.tdLeft(HtmlDocumentBuilder.escape(l.outcome())))
                    .append(HtmlDocumentBuilder.tdRight(l.quantity() + " " + HtmlDocumentBuilder.escape(l.partUnit())))
                    .append(HtmlDocumentBuilder.tdRight(HtmlDocumentBuilder.formatMoney(l.unitCreditPrice()) + " " + escCurrency))
                    .append(HtmlDocumentBuilder.tdRightBold(HtmlDocumentBuilder.formatMoney(l.lineCreditTotal()) + " " + escCurrency))
                    .append("</tr>");
        }
        String totalsHtml = """
                <div>Return Credit Total: <strong>%s %s</strong></div>
                <div>Replacement Order Total: %s %s</div>
                <div>Paid on Replacement Order: %s %s</div>
                <div style="font-size:16px;margin-top:6px">Remaining Balance: <strong>%s %s</strong> (%s)</div>
                """.formatted(
                HtmlDocumentBuilder.formatMoney(ro.returnCreditTotal()), escCurrency,
                HtmlDocumentBuilder.formatMoney(ro.replacementOrderTotal()), escCurrency,
                HtmlDocumentBuilder.formatMoney(ro.replacementOrderPaid()), escCurrency,
                HtmlDocumentBuilder.formatMoney(ro.remainingBalance()), escCurrency, HtmlDocumentBuilder.escape(ro.settlementStatus())
        );
        return HtmlDocumentBuilder.renderDocument(new HtmlDocumentBuilder.DocumentSpec(
                new HtmlDocumentBuilder.DocumentHeader(
                        ro.reference(),
                        "RETURN CREDIT / EXCHANGE " + ro.reference(),
                        "Customer",
                        ro.guestName() != null ? ro.guestName() : ro.customerName(),
                        ro.status(),
                        ro.resolutionType(),
                        ro.currency()
                ),
                List.of(
                        new HtmlDocumentBuilder.TableColumn("Part", false),
                        new HtmlDocumentBuilder.TableColumn("Outcome", false),
                        new HtmlDocumentBuilder.TableColumn("Qty", true),
                        new HtmlDocumentBuilder.TableColumn("Unit Credit", true),
                        new HtmlDocumentBuilder.TableColumn("Line Credit", true)
                ),
                rows.toString(),
                totalsHtml
        ));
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
        if (so == null) return null;
        List<SalesOrderLineItem> soLines = salesOrderLineRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        var breakdown = computeSalesOrderBreakdown(so, soLines);
        var lb = breakdown.linesByKey().get(soLine.getId());
        BigDecimal unit = lb != null ? lb.effectiveUnitPrice() : null;
        if (unit == null) return null;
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
            return new OrderDiscountCalculator.LineInput<>(line.getId(), line.getQuantity(), normalizedPrice,
                    line.getDiscountPercent(), line.getOrderDiscountPerUnit(), line.getOrderDiscountUnits());
        }).toList();
        return OrderDiscountCalculator.compute(inputs, so.getDiscountType(), so.getDiscountValue());
    }

    private ReturnOrder requireReturnOrder(UUID id) {
        return returnOrderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Return order not found"));
    }

    /** Locks the replacement order too, because a change to the return can change the credit applied to it. */
    private ReturnOrder requireReturnOrderForUpdate(UUID id) {
        ReturnOrder ro = returnOrderRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Return order not found"));
        if (ro.getReplacementSalesOrderId() != null) {
            salesOrderRepository.findByIdForUpdate(ro.getReplacementSalesOrderId());
        }
        return ro;
    }

    private void refreshExchangeCredit(ReturnOrder ro) {
        if (ro.getReplacementSalesOrderId() != null) {
            salesOrderService.refreshExchangeCredit(ro.getReplacementSalesOrderId());
        }
    }

    private static boolean isManualSettlement(ReturnOrderSettlement s) {
        return !s.isVoided() && !ReturnOrderSettlement.REPLACEMENT_ORDER_CREDIT.equals(s.getSettlementType());
    }

    private String normalizeResolution(String raw) {
        return PaymentTermsUtils.normalizeEnumValue(
                raw, ReturnOrder.ResolutionType.class, ReturnOrder.ResolutionType.REFUND, "resolutionType"
        );
    }

    private String normalizePaymentMethod(String raw, String settlementType) {
        String defaultMethod = switch (settlementType) {
            case "STORE_CREDIT" -> "STORE_CREDIT";
            case "INVOICE_BALANCE_OFFSET" -> "INVOICE_OFFSET";
            default -> "CASH";
        };
        return PaymentTermsUtils.normalizePaymentMethod(
                raw, defaultMethod, Set.of("CASH", "CARD", "BANK_TRANSFER", "CHECK", "STORE_CREDIT", "INVOICE_OFFSET", "OTHER")
        );
    }

    private void syncSalesOrderPaymentStatus(SalesOrder so) {
        List<SalesOrderLineItem> soLines = salesOrderLineRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        BigDecimal total = computeSalesOrderBreakdown(so, soLines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal settled = salesOrderPaymentRepository.findBySalesOrderIdOrderByPaidAtAsc(so.getId()).stream()
                .filter(p -> !p.isVoided())
                .map(SalesOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
        so.setPaymentStatus(PaymentTermsUtils.computePaymentStatus(so.getStatus(), !soLines.isEmpty(), total, settled));
        salesOrderRepository.saveAndFlush(so);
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

        BigDecimal creditSubtotal = Money.ZERO;
        Map<UUID, BigDecimal> lineTotals = new HashMap<>();
        for (ReturnOrderLineItem l : lines) {
            BigDecimal lineTotal;
            if ("REJECTED".equals(l.getOutcome())) {
                lineTotal = Money.ZERO;
            } else if (l.getCreditAmount() != null) {
                lineTotal = l.getCreditAmount();
            } else if (!l.isPriceOverridden() && l.getSalesOrderLineItemId() != null) {
                SalesOrderLineItem sol = soLinesById.get(l.getSalesOrderLineItemId());
                SalesOrder so = sol != null ? sosById.get(sol.getSalesOrderId()) : null;
                var bd = sol != null ? soBreakdowns.get(sol.getSalesOrderId()) : null;
                var lb = bd != null ? bd.linesByKey().get(sol.getId()) : null;
                if (sol != null && so != null && lb != null
                        && l.getQuantity().compareTo(sol.getQuantity()) == 0
                        && so.getCurrency().equalsIgnoreCase(ro.getCurrency())) {
                    lineTotal = lb.effectiveLineTotal().setScale(Money.SCALE, Money.ROUNDING);
                } else {
                    lineTotal = l.getQuantity().multiply(l.getUnitCreditPrice()).setScale(Money.SCALE, Money.ROUNDING);
                }
            } else {
                lineTotal = l.getQuantity().multiply(l.getUnitCreditPrice()).setScale(Money.SCALE, Money.ROUNDING);
            }
            lineTotals.put(l.getId(), lineTotal);
            creditSubtotal = creditSubtotal.add(lineTotal);
        }

        BigDecimal restockingFee = (ro.getRestockingFee() != null ? ro.getRestockingFee() : BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal returnCreditTotal = creditSubtotal.subtract(restockingFee).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);

        BigDecimal replacementOrderTotal = Money.ZERO;
        if (replSo != null && !"CANCELLED".equals(replSo.getStatus())) {
            List<SalesOrderLineItem> replLines = salesOrderLineRepository.findBySalesOrderIdOrderByCreatedAtAsc(replSo.getId());
            BigDecimal replInSoCurrency = computeSalesOrderBreakdown(replSo, replLines).netMerchandiseTotal();
            replacementOrderTotal = replSo.getCurrency().equalsIgnoreCase(ro.getCurrency())
                    ? replInSoCurrency.setScale(Money.SCALE, Money.ROUNDING)
                    : currencyConversionPort.convert(replInSoCurrency, replSo.getCurrency(), ro.getCurrency()).setScale(Money.SCALE, Money.ROUNDING);
        }

        BigDecimal replacementCreditApplied = Money.round(settlements.stream()
                .filter(s -> !s.isVoided() && ReturnOrderSettlement.REPLACEMENT_ORDER_CREDIT.equals(s.getSettlementType()))
                .map(ReturnOrderSettlement::getAmount)
                .reduce(Money.ZERO, BigDecimal::add));
        BigDecimal replacementOrderPaid = replSo == null ? Money.ZERO
                : Money.round(salesOrderPaymentRepository.findBySalesOrderIdOrderByPaidAtAsc(replSo.getId()).stream()
                .filter(p -> !p.isVoided())
                .map(SalesOrderPayment::getAmount)
                .reduce(Money.ZERO, BigDecimal::add)
                .subtract(replacementCreditApplied));

        BigDecimal netDelta = replacementOrderTotal.subtract(returnCreditTotal).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal collectedTopUp = settlements.stream()
                .filter(s -> !s.isVoided() && "CUSTOMER_PAYMENT".equals(s.getSettlementType()))
                .map(ReturnOrderSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal refundedOrCredited = settlements.stream()
                .filter(s -> !s.isVoided() && ("CUSTOMER_REFUND".equals(s.getSettlementType())
                        || "STORE_CREDIT".equals(s.getSettlementType())
                        || "INVOICE_BALANCE_OFFSET".equals(s.getSettlementType())))
                .map(ReturnOrderSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal remainingBalance = HtmlDocumentBuilder.scaleMoney(
                netDelta.subtract(replacementOrderPaid).subtract(collectedTopUp).add(refundedOrCredited));

        String settlementStatus;
        if (remainingBalance.compareTo(BigDecimal.ZERO) == 0) {
            settlementStatus = "SETTLED";
        } else if (collectedTopUp.compareTo(BigDecimal.ZERO) > 0 || replacementOrderPaid.signum() > 0 || refundedOrCredited.compareTo(BigDecimal.ZERO) > 0) {
            settlementStatus = "PARTIALLY_SETTLED";
        } else {
            settlementStatus = "UNSETTLED";
        }

        BigDecimal origSoTotal = null;
        BigDecimal origSoPaid = null;
        BigDecimal origSoBalanceDue = null;
        BigDecimal maxInvoiceOffset = Money.ZERO;
        BigDecimal maxRefundOrCredit = remainingBalance.compareTo(BigDecimal.ZERO) < 0
                ? remainingBalance.abs().setScale(Money.SCALE, Money.ROUNDING)
                : Money.ZERO;
        BigDecimal customerOpenArBase = null;

        if (origSo != null && origSo.getCurrency().equalsIgnoreCase(ro.getCurrency())) {
            List<SalesOrderLineItem> origLines = salesOrderLineRepository.findBySalesOrderIdOrderByCreatedAtAsc(origSo.getId());
            origSoTotal = computeSalesOrderBreakdown(origSo, origLines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
            List<SalesOrderPayment> origPayments = salesOrderPaymentRepository.findBySalesOrderIdOrderByPaidAtAsc(origSo.getId());
            origSoPaid = origPayments.stream()
                    .filter(p -> !p.isVoided() && !"RMA_OFFSET".equals(p.getPaymentMethod()))
                    .map(SalesOrderPayment::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(Money.SCALE, Money.ROUNDING);
            BigDecimal origRmaOffset = origPayments.stream()
                    .filter(p -> !p.isVoided() && "RMA_OFFSET".equals(p.getPaymentMethod()))
                    .map(SalesOrderPayment::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(Money.SCALE, Money.ROUNDING);
            origSoBalanceDue = origSoTotal.subtract(origSoPaid).subtract(origRmaOffset).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);

            if (remainingBalance.compareTo(BigDecimal.ZERO) < 0) {
                BigDecimal creditDue = remainingBalance.abs();
                maxInvoiceOffset = creditDue.min(origSoBalanceDue).setScale(Money.SCALE, Money.ROUNDING);
                BigDecimal priorPayouts = settlementRepository.findActiveByLinkedSalesOrderId(origSo.getId()).stream()
                        .filter(s -> "CUSTOMER_REFUND".equals(s.getSettlementType()) || "STORE_CREDIT".equals(s.getSettlementType()))
                        .map(ReturnOrderSettlement::getAmount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal afterOffset = creditDue.subtract(origSoBalanceDue).max(BigDecimal.ZERO);
                BigDecimal paidCap = origSoPaid.subtract(priorPayouts).max(BigDecimal.ZERO);
                maxRefundOrCredit = creditDue.min(afterOffset).min(paidCap).setScale(Money.SCALE, Money.ROUNDING);
            }
        }
        if (includeLines && ro.getCustomerId() != null) {
            customerOpenArBase = salesOrderService.getCustomerFinancialSummary(ro.getCustomerId()).openReceivableInBase();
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
                    s.getNotes(),
                    s.isVoided(),
                    s.getVoidedAt(),
                    s.getVoidReason()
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
                replacementOrderPaid,
                replacementCreditApplied,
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
                origSoTotal,
                origSoPaid,
                origSoBalanceDue,
                maxInvoiceOffset,
                maxRefundOrCredit,
                customerOpenArBase,
                ro.getDescription(),
                ro.getTargetDate(),
                ro.getCompletionDate(),
                ro.getNotes(),
                lineViews,
                settlementViews,
                ro.getCreatedAt(),
                ro.getUpdatedAt(),
                origSo != null ? origSo.getGuestName() : null
        );
    }
}
