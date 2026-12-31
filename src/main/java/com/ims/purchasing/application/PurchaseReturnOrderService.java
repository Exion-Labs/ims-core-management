package com.ims.purchasing.application;

import com.ims.accounting.spi.MoneyAccountPort;
import com.ims.accounting.spi.PurchasePostingPort;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.PurchasingAuditEntry;
import com.ims.common.audit.snapshot.PurchasingSnapshots.PurchaseReturnSnapshot;
import com.ims.common.audit.snapshot.PurchasingSnapshots.RtvLineSnapshot;
import com.ims.common.audit.snapshot.PurchasingSnapshots.RtvSettlementSnapshot;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.common.time.BusinessDateService;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.purchasing.domain.model.PurchaseOrder;
import com.ims.purchasing.domain.model.PurchaseOrderExtraLine;
import com.ims.purchasing.domain.model.PurchaseOrderLineItem;
import com.ims.purchasing.domain.model.PurchaseOrderPayment;
import com.ims.purchasing.domain.model.PurchaseReturnLineItem;
import com.ims.purchasing.domain.model.PurchaseReturnOrder;
import com.ims.purchasing.domain.model.PurchaseReturnSettlement;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderExtraLineRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderPaymentRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnSettlementRepository;
import com.ims.purchasing.spi.PurchaseReturnReadPort;
import com.ims.shared.HtmlDocumentBuilder;
import com.ims.shared.Money;
import com.ims.shared.OrderDiscountCalculator;
import com.ims.shared.Money;
import com.ims.shared.OrderDiscountCalculator;
import com.ims.shared.PaymentTermsUtils;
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
            String notes,
            boolean voided,
            Instant voidedAt,
            String voidReason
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
            BigDecimal originalPoTotalAmount,
            BigDecimal originalPoPaidAmount,
            BigDecimal originalPoBalanceDue,
            BigDecimal maxPoOffsetAmount,
            BigDecimal maxSupplierCreditNoteAmount,
            BigDecimal maxSupplierCashRefundAmount,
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
            Instant updatedAt,
            String guestName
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
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount,
            @Size(max = 32) String paymentMethod,
            @Size(max = 128) String reference,
            @Size(max = 500) String notes,
            UUID moneyAccountId
    ) {}

    private final PurchaseReturnOrderRepository rtvRepository;
    private final PurchaseReturnLineItemRepository lineRepository;
    private final PurchaseReturnSettlementRepository settlementRepository;
    private final PurchaseOrderRepository poRepository;
    private final PurchaseOrderLineItemRepository poLineRepository;
    private final PurchaseOrderExtraLineRepository poExtraLineRepository;
    private final PurchaseOrderPaymentRepository poPaymentRepository;
    private final PartnerReadPort partnerReadPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final CatalogReadPort catalogReadPort;
    private final StockReadPort stockReadPort;
    private final StockOperationsPort stockOperationsPort;
    private final ReferenceSequenceService sequenceService;
    private final AuditRecorder auditRecorder;
    private final BusinessDateService businessDates;
    private final OutboxWriter outboxWriter;
    private final MoneyAccountPort moneyAccounts;
    private final PurchasePostingPort ledger;

    public PurchaseReturnOrderService(
            PurchaseReturnOrderRepository rtvRepository,
            PurchaseReturnLineItemRepository lineRepository,
            PurchaseReturnSettlementRepository settlementRepository,
            PurchaseOrderRepository poRepository,
            PurchaseOrderLineItemRepository poLineRepository,
            PurchaseOrderExtraLineRepository poExtraLineRepository,
            PurchaseOrderPaymentRepository poPaymentRepository,
            PartnerReadPort partnerReadPort,
            CurrencyConversionPort currencyConversionPort,
            CatalogReadPort catalogReadPort,
            StockReadPort stockReadPort,
            StockOperationsPort stockOperationsPort,
            ReferenceSequenceService sequenceService,
            AuditRecorder auditRecorder,
            BusinessDateService businessDates,
            OutboxWriter outboxWriter,
            MoneyAccountPort moneyAccounts,
            PurchasePostingPort ledger
    ) {
        this.rtvRepository = rtvRepository;
        this.lineRepository = lineRepository;
        this.settlementRepository = settlementRepository;
        this.poRepository = poRepository;
        this.poLineRepository = poLineRepository;
        this.poExtraLineRepository = poExtraLineRepository;
        this.poPaymentRepository = poPaymentRepository;
        this.partnerReadPort = partnerReadPort;
        this.currencyConversionPort = currencyConversionPort;
        this.catalogReadPort = catalogReadPort;
        this.stockReadPort = stockReadPort;
        this.stockOperationsPort = stockOperationsPort;
        this.sequenceService = sequenceService;
        this.auditRecorder = auditRecorder;
        this.businessDates = businessDates;
        this.outboxWriter = outboxWriter;
        this.moneyAccounts = moneyAccounts;
        this.ledger = ledger;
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
            return page.map(rtv -> toView(rtv, false, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null));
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
        Map<UUID, List<PurchaseOrderLineItem>> poLinesByPoId = new HashMap<>();
        Map<UUID, List<PurchaseOrderExtraLine>> poExtrasByPoId = new HashMap<>();
        Map<UUID, List<PurchaseOrderPayment>> poPaymentsByPoId = new HashMap<>();
        Map<UUID, List<PurchaseReturnSettlement>> activeSettlementsByPoId = new HashMap<>();
        if (!poIds.isEmpty()) {
            for (PurchaseOrder po : poRepository.findAllById(poIds)) {
                posById.put(po.getId(), po);
            }
            for (PurchaseOrderLineItem l : poLineRepository.findByPurchaseOrderIdInOrderByCreatedAtAsc(poIds)) {
                poLinesByPoId.computeIfAbsent(l.getPurchaseOrderId(), k -> new ArrayList<>()).add(l);
            }
            for (PurchaseOrderExtraLine ex : poExtraLineRepository.findByPurchaseOrderIdInOrderByCreatedAtAsc(poIds)) {
                poExtrasByPoId.computeIfAbsent(ex.getPurchaseOrderId(), k -> new ArrayList<>()).add(ex);
            }
            for (PurchaseOrderPayment p : poPaymentRepository.findByPurchaseOrderIdInOrderByPaidAtAsc(poIds)) {
                poPaymentsByPoId.computeIfAbsent(p.getPurchaseOrderId(), k -> new ArrayList<>()).add(p);
            }
            for (Object[] row : settlementRepository.findActiveByLinkedPurchaseOrderIdIn(poIds)) {
                UUID linkedPoId = (UUID) row[0];
                PurchaseReturnSettlement s = (PurchaseReturnSettlement) row[1];
                activeSettlementsByPoId.computeIfAbsent(linkedPoId, k -> new ArrayList<>()).add(s);
            }
        }

        return page.map(rtv -> toView(
                rtv, false, suppliersById, posById, linesByRtv, settlementsByRtv,
                poLinesByPoId, poExtrasByPoId, poPaymentsByPoId, activeSettlementsByPoId, baseCurrency
        ));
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

        if (supplier.walkIn() && cmd.purchaseOrderId() == null) {
            throw new BusinessRuleException("WALK_IN_RETURN_ORDER_REQUIRED",
                    "Select the original purchase order. The walk-in record is shared by unrelated sellers.");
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
        String currency = currencyConversionPort.requireTenantBaseCurrency(cmd.currency());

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

        PurchaseReturnOrderView createdView = toView(saved, true);
        auditRecorder.record(PurchasingAuditEntry.createRtv(toRtvSnapshot(createdView)));
        outboxWriter.enqueue("purchase_return_order.created", "PurchaseReturnOrder", saved.getId(),
                Map.of("reference", saved.getReference()));
        return createdView;
    }

    @Transactional
    public PurchaseReturnOrderView addLineItem(UUID rtvId, AddReturnLineRequest cmd) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        requirePending(rtv);
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));
        addLineItemInternal(rtv, cmd);
        PurchaseReturnOrderView view = toView(rtv, true);
        auditRecorder.record(PurchasingAuditEntry.editRtv(before, toRtvSnapshot(view)));
        return view;
    }

    @Transactional
    public PurchaseReturnOrderView updateLineItem(UUID rtvId, UUID lineId, UpdateReturnLineRequest cmd) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        requirePending(rtv);
        PurchaseReturnLineItem line = lineRepository.findByIdAndPurchaseReturnOrderIdForUpdate(lineId, rtv.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return line not found: " + lineId));
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));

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
        PurchaseReturnOrderView view = toView(rtv, true);
        auditRecorder.record(PurchasingAuditEntry.editRtv(before, toRtvSnapshot(view)));
        return view;
    }

    /** Enters the price of a line that was saved at zero because the price was missing, even after shipment. */
    @Transactional
    public PurchaseReturnOrderView enterMissingLinePrice(UUID rtvId, UUID lineId, BigDecimal unitDebitPrice, String reason) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        PurchaseReturnLineItem line = lineRepository.findByIdAndPurchaseReturnOrderIdForUpdate(lineId, rtv.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return line not found: " + lineId));
        if ("CANCELLED".equals(rtv.getStatus()) || line.getUnitDebitPrice().signum() != 0) {
            throw new ConflictException("A price has already been entered, or the return is cancelled");
        }
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));
        line.setUnitDebitPrice(unitDebitPrice);
        lineRepository.saveAndFlush(line);
        PurchaseReturnOrderView view = toView(rtv, true);
        auditRecorder.record(PurchasingAuditEntry.rtvAction(
                AuditAction.ENTER_MISSING_PRICE, before, toRtvSnapshot(view), reason, Map.of("lineId", lineId.toString())));
        return view;
    }

    @Transactional
    public PurchaseReturnOrderView deleteLineItem(UUID rtvId, UUID lineId) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        requirePending(rtv);
        PurchaseReturnLineItem line = lineRepository.findByIdAndPurchaseReturnOrderIdForUpdate(lineId, rtv.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return line not found: " + lineId));
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));
        lineRepository.delete(line);
        lineRepository.flush();
        PurchaseReturnOrderView view = toView(rtv, true);
        auditRecorder.record(PurchasingAuditEntry.editRtv(before, toRtvSnapshot(view)));
        return view;
    }

    @Transactional
    public PurchaseReturnOrderView shipToSupplier(UUID rtvId, ShipPurchaseReturnCommand cmd) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        requirePending(rtv);

        List<PurchaseReturnLineItem> lines = lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        if (lines.isEmpty()) {
            throw new BusinessRuleException("Cannot ship an empty supplier return order");
        }
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));

        // Deterministic ascending UUID locking to prevent PostgreSQL deadlocks
        lines.stream()
                .map(PurchaseReturnLineItem::getStockItemId)
                .distinct()
                .sorted()
                .forEach(stockOperationsPort::lockStockItemForUpdate);

        BigDecimal debit = Money.ZERO;
        BigDecimal cost = Money.ZERO;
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
            debit = debit.add(Money.amount(line.getQuantity(), line.getUnitDebitPrice()));
            cost = cost.add(Money.round(returned.bookValue()));
        }

        if (cmd != null) {
            if (cmd.trackingNumber() != null) rtv.setTrackingNumber(cmd.trackingNumber());
            if (cmd.carrier() != null) rtv.setCarrier(cmd.carrier());
            if (cmd.debitNoteReference() != null) rtv.setDebitNoteReference(cmd.debitNoteReference());
            if (cmd.notes() != null) rtv.setNotes(cmd.notes());
        }
        rtv.setShippedDate(businessDates.resolveDate(cmd != null ? cmd.shippedDate() : null, "shippedDate"));

        rtv.setStatus(PurchaseReturnOrder.Status.SHIPPED.name());
        PurchaseReturnOrder saved = rtvRepository.saveAndFlush(rtv);
        ledger.returnSent(ledgerReturn(rtv), rtv.getShippedDate(), debit, cost);
        saved = refreshCompletionStatus(saved, lines, settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(saved.getId()));

        PurchaseReturnOrderView view = toView(saved, true);
        auditRecorder.record(PurchasingAuditEntry.rtvAction(AuditAction.DISPATCH, before, toRtvSnapshot(view), null, Map.of()));
        outboxWriter.enqueue("purchase_return_order.shipped", "PurchaseReturnOrder", saved.getId(),
                Map.of("reference", saved.getReference(), "status", saved.getStatus()));
        return view;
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
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));

        BigDecimal stockValue = Money.ZERO;
        for (ReceiveReplacementLineRequest req : requests) {
            PurchaseReturnLineItem line = lineRepository.findByIdAndPurchaseReturnOrderIdForUpdate(req.lineItemId(), rtv.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Supplier return line not found: " + req.lineItemId()));
            BigDecimal remaining = line.remainingReplacementQty();
            if (req.quantity().compareTo(remaining) > 0) {
                throw new BusinessRuleException("Cannot receive " + req.quantity() + " replacement units; only " + remaining + " expected");
            }
            // The running value is rounded, so that several receipts add up to the value of the line.
            BigDecimal value = Money.amount(line.getReplacementReceivedQty().add(req.quantity()), line.getUnitDebitPrice())
                    .subtract(Money.amount(line.getReplacementReceivedQty(), line.getUnitDebitPrice()));
            stockValue = stockValue.add(value);

            if (req.serialNumbers() != null && !req.serialNumbers().isEmpty()) {
                if (BigDecimal.valueOf(req.serialNumbers().size()).compareTo(req.quantity()) != 0) {
                    throw new BusinessRuleException("Serial number count must match received replacement quantity");
                }
                BigDecimal assigned = Money.ZERO;
                for (int i = 0; i < req.serialNumbers().size(); i++) {
                    BigDecimal upToHere = value.multiply(BigDecimal.valueOf(i + 1L)).divide(req.quantity(), Money.SCALE, Money.ROUNDING);
                    stockOperationsPort.createStock(new StockOperationsPort.CreateStockSpec(
                            line.getPartId(), req.locationId(), BigDecimal.ONE, req.serialNumbers().get(i), req.batchCode(), "OK",
                            null, line.getUnitDebitPrice(), rtv.getCurrency(), null, false, null,
                            req.notes() != null ? req.notes() : "Replacement for " + rtv.getReference(), upToHere.subtract(assigned)
                    ));
                    assigned = upToHere;
                }
            } else {
                stockOperationsPort.createStock(new StockOperationsPort.CreateStockSpec(
                        line.getPartId(), req.locationId(), req.quantity(), null, req.batchCode(), "OK",
                        null, line.getUnitDebitPrice(), rtv.getCurrency(), null, false, null,
                        req.notes() != null ? req.notes() : "Replacement for " + rtv.getReference(), value
                ));
            }

            line.setReplacementReceivedQty(line.getReplacementReceivedQty().add(req.quantity()));
            lineRepository.saveAndFlush(line);
        }

        List<PurchaseReturnLineItem> allLines = lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        List<PurchaseReturnSettlement> settlements = settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(rtv.getId());
        rtv.setStatus(PurchaseReturnOrder.Status.IN_PROGRESS.name());
        ledger.replacementReceived(ledgerReturn(rtv), businessDates.today(), stockValue);
        PurchaseReturnOrder saved = refreshCompletionStatus(rtvRepository.saveAndFlush(rtv), allLines, settlements);

        PurchaseReturnOrderView view = toView(saved, true);
        auditRecorder.record(PurchasingAuditEntry.rtvAction(AuditAction.RECEIVE_REPLACEMENT, before, toRtvSnapshot(view), null, Map.of()));
        return view;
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
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));
        if (cmd.expectedReplacementQty().compareTo(line.getReplacementReceivedQty()) < 0) {
            throw new BusinessRuleException("expectedReplacementQty cannot be less than already received (" + line.getReplacementReceivedQty() + ")");
        }
        if (cmd.expectedReplacementQty().compareTo(line.getQuantity()) > 0) {
            throw new ValidationException("expectedReplacementQty cannot exceed return quantity (" + line.getQuantity() + ")");
        }
        List<PurchaseReturnLineItem> allLines = lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        List<PurchaseReturnSettlement> settlements = settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(rtv.getId());
        BigDecimal totalReturnValue = Money.ZERO;
        BigDecimal newExpectedReplacementValue = Money.ZERO;
        for (PurchaseReturnLineItem l : allLines) {
            BigDecimal replQty = l.getId().equals(line.getId()) ? cmd.expectedReplacementQty() : l.getExpectedReplacementQty();
            totalReturnValue = totalReturnValue.add(l.getQuantity().multiply(l.getUnitDebitPrice()).setScale(Money.SCALE, Money.ROUNDING));
            newExpectedReplacementValue = newExpectedReplacementValue.add(replQty.multiply(l.getUnitDebitPrice()).setScale(Money.SCALE, Money.ROUNDING));
        }
        BigDecimal newExpectedDebit = totalReturnValue.subtract(newExpectedReplacementValue).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal settledTotal = settlements.stream()
                .filter(s -> !s.isVoided())
                .map(PurchaseReturnSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
        if (newExpectedDebit.compareTo(settledTotal) < 0) {
            throw new BusinessRuleException(
                    "Cannot increase expectedReplacementQty because resulting return debit (" + newExpectedDebit
                            + ") would fall below active settlements (" + settledTotal + ")"
            );
        }

        line.setExpectedReplacementQty(cmd.expectedReplacementQty());
        lineRepository.saveAndFlush(line);

        PurchaseReturnOrder saved = PurchaseReturnOrder.Status.PENDING.name().equals(rtv.getStatus())
                ? rtv
                : refreshCompletionStatus(rtv, allLines, settlements);
        PurchaseReturnOrderView view = toView(saved, true);
        auditRecorder.record(PurchasingAuditEntry.editRtv(before, toRtvSnapshot(view)));
        return view;
    }

    @Transactional
    public PurchaseReturnOrderView recordSettlement(UUID rtvId, RecordPurchaseReturnSettlementCommand cmd) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        if (!PurchaseReturnOrder.Status.SHIPPED.name().equals(rtv.getStatus())
                && !PurchaseReturnOrder.Status.IN_PROGRESS.name().equals(rtv.getStatus())) {
            throw new ConflictException("RTV must be SHIPPED or IN_PROGRESS to record supplier settlement (current: " + rtv.getStatus() + ")");
        }
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));

        String settlementType = cmd.settlementType().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("SUPPLIER_REFUND", "SUPPLIER_CREDIT_NOTE", "PO_BALANCE_OFFSET").contains(settlementType)) {
            throw new ValidationException("settlementType must be SUPPLIER_REFUND, SUPPLIER_CREDIT_NOTE, or PO_BALANCE_OFFSET");
        }
        if ("SUPPLIER_CREDIT_NOTE".equals(settlementType) && partnerReadPort.requireCompanySummary(rtv.getSupplierId()).walkIn()) {
            throw new BusinessRuleException("WALK_IN_SUPPLIER_CREDIT",
                    "Supplier credit cannot be kept for a walk-in seller because the record is shared. Record a refund instead.");
        }
        String method = normalizePaymentMethod(cmd.paymentMethod(), settlementType);
        moneyAccounts.check(cmd.moneyAccountId(), "SUPPLIER_REFUND".equals(settlementType));

        List<PurchaseReturnLineItem> lines = lineRepository.findByPurchaseReturnOrderIdOrderByCreatedAtAsc(rtv.getId());
        List<PurchaseReturnSettlement> existing = settlementRepository.findByPurchaseReturnOrderIdOrderBySettledAtAsc(rtv.getId());
        BigDecimal remainingDebit = computeRemainingDebit(lines, existing);

        if (remainingDebit.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessRuleException("Supplier debit balance is already fully settled");
        }
        BigDecimal amount = cmd.amount().setScale(Money.SCALE, Money.ROUNDING);
        if (amount.compareTo(remainingDebit) > 0) {
            throw new BusinessRuleException("Settlement amount (" + amount + ") exceeds remaining supplier debit balance (" + remainingDebit + ")");
        }

        if ("PO_BALANCE_OFFSET".equals(settlementType)) {
            if (rtv.getPurchaseOrderId() == null) {
                throw new BusinessRuleException("PO_BALANCE_OFFSET requires a linked purchaseOrderId on the RTV");
            }
            PurchaseOrder linkedPo = poRepository.findByIdForUpdate(rtv.getPurchaseOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Linked purchase order not found"));
            if (PurchaseOrder.Status.CANCELLED.name().equals(linkedPo.getStatus())) {
                throw new ConflictException("Cannot offset against a cancelled purchase order");
            }
            if (!linkedPo.getCurrency().equalsIgnoreCase(rtv.getCurrency())) {
                throw new BusinessRuleException("Linked PO currency (" + linkedPo.getCurrency() + ") does not match RTV currency (" + rtv.getCurrency() + ")");
            }
            PurchaseReturnOrderView currentView = toView(rtv, false);
            BigDecimal maxOffset = currentView.maxPoOffsetAmount() != null ? currentView.maxPoOffsetAmount() : BigDecimal.ZERO;
            if (amount.compareTo(maxOffset) > 0) {
                throw new BusinessRuleException("Offset amount (" + amount + ") exceeds max PO balance offset (" + maxOffset + ")");
            }

            PurchaseReturnSettlement settlement = new PurchaseReturnSettlement();
            settlement.setPurchaseReturnOrderId(rtv.getId());
            settlement.populate(
                    settlementType,
                    amount,
                    rtv.getCurrency(),
                    method,
                    cmd.reference() != null ? cmd.reference() : linkedPo.getReference(),
                    null,
                    cmd.notes()
            );
            settlement = settlementRepository.saveAndFlush(settlement);

            PurchaseOrderPayment pop = new PurchaseOrderPayment();
            pop.setPurchaseOrderId(linkedPo.getId());
            pop.setAmount(amount);
            pop.setCurrency(linkedPo.getCurrency());
            pop.setPaymentMethod("RTV_OFFSET");
            pop.setSourceRtvSettlementId(settlement.getId());
            pop.setReference(rtv.getReference());
            pop.setPaidAt(settlement.getSettledAt());
            pop.setNotes(cmd.notes());
            poPaymentRepository.saveAndFlush(pop);
            ledger.paymentRecorded(PurchaseOrderService.ledgerOrder(linkedPo), PurchaseOrderService.ledgerPayment(pop),
                    businessDates.toDate(pop.getPaidAt()));

            syncPurchaseOrderPaymentStatus(linkedPo);

            List<PurchaseReturnSettlement> updatedSettlements = new ArrayList<>(existing);
            updatedSettlements.add(settlement);
            rtv.setStatus(PurchaseReturnOrder.Status.IN_PROGRESS.name());
            PurchaseReturnOrder saved = refreshCompletionStatus(rtvRepository.saveAndFlush(rtv), lines, updatedSettlements);

            PurchaseReturnOrderView view = toView(saved, true);
            auditRecorder.record(PurchasingAuditEntry.rtvAction(
                    AuditAction.RECORD_SETTLEMENT, before, toRtvSnapshot(view), null,
                    Map.of("type", settlementType, "amount", amount.toPlainString(), "linkedPurchaseOrderId", linkedPo.getId().toString())
            ));
            outboxWriter.enqueue("purchase_return_order.settled", "PurchaseReturnOrder", saved.getId(),
                    Map.of("reference", saved.getReference(), "settlementType", settlementType, "amount", amount.toPlainString()));
            return view;
        }

        if ("SUPPLIER_REFUND".equals(settlementType) && rtv.getPurchaseOrderId() != null) {
            PurchaseOrder linkedPo = poRepository.findByIdForUpdate(rtv.getPurchaseOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Linked purchase order not found"));
            if (!linkedPo.getCurrency().equalsIgnoreCase(rtv.getCurrency())) {
                throw new BusinessRuleException("Linked PO currency (" + linkedPo.getCurrency() + ") does not match RTV currency (" + rtv.getCurrency() + ")");
            }
        } else if ("SUPPLIER_CREDIT_NOTE".equals(settlementType) && rtv.getPurchaseOrderId() != null) {
            PurchaseOrder linkedPo = poRepository.findById(rtv.getPurchaseOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Linked purchase order not found"));
            if (!linkedPo.getCurrency().equalsIgnoreCase(rtv.getCurrency())) {
                throw new BusinessRuleException("Linked PO currency (" + linkedPo.getCurrency() + ") does not match RTV currency (" + rtv.getCurrency() + ")");
            }
        }

        PurchaseReturnOrderView currentView = toView(rtv, false);
        if ("SUPPLIER_REFUND".equals(settlementType) && currentView.maxSupplierCashRefundAmount() != null
                && amount.compareTo(currentView.maxSupplierCashRefundAmount()) > 0) {
            throw new BusinessRuleException(
                    "Supplier cash refund (" + amount + ") exceeds eligible paid amount (" + currentView.maxSupplierCashRefundAmount()
                            + "); offset unpaid PO balance (" + currentView.originalPoBalanceDue() + ") or issue SUPPLIER_CREDIT_NOTE"
            );
        }
        if ("SUPPLIER_CREDIT_NOTE".equals(settlementType) && currentView.maxSupplierCreditNoteAmount() != null
                && amount.compareTo(currentView.maxSupplierCreditNoteAmount()) > 0) {
            throw new BusinessRuleException(
                    "Supplier credit note (" + amount + ") exceeds remaining debit after PO balance (" + currentView.maxSupplierCreditNoteAmount()
                            + "); offset unpaid PO balance (" + currentView.originalPoBalanceDue() + ") first"
            );
        }

        PurchaseReturnSettlement settlement = new PurchaseReturnSettlement();
        settlement.setPurchaseReturnOrderId(rtv.getId());
        settlement.populate(
                settlementType,
                amount,
                rtv.getCurrency(),
                method,
                cmd.reference(),
                "SUPPLIER_CREDIT_NOTE".equals(settlementType) ? amount : null,
                cmd.notes()
        );
        settlement.setMoneyAccountId(cmd.moneyAccountId());
        settlementRepository.saveAndFlush(settlement);
        if ("SUPPLIER_REFUND".equals(settlementType)) {
            ledger.refundReceived(ledgerReturn(rtv), settlement.getId(), amount, cmd.moneyAccountId(), businessDates.toDate(settlement.getSettledAt()));
        }

        List<PurchaseReturnSettlement> updatedSettlements = new ArrayList<>(existing);
        updatedSettlements.add(settlement);
        rtv.setStatus(PurchaseReturnOrder.Status.IN_PROGRESS.name());
        PurchaseReturnOrder saved = refreshCompletionStatus(rtvRepository.saveAndFlush(rtv), lines, updatedSettlements);

        PurchaseReturnOrderView view = toView(saved, true);
        auditRecorder.record(PurchasingAuditEntry.rtvAction(
                AuditAction.RECORD_SETTLEMENT, before, toRtvSnapshot(view), null,
                Map.of("type", settlementType, "amount", amount.toPlainString())
        ));
        outboxWriter.enqueue("purchase_return_order.settled", "PurchaseReturnOrder", saved.getId(),
                Map.of("reference", saved.getReference(), "settlementType", settlementType, "amount", amount.toPlainString()));
        return view;
    }

    @Transactional
    public PurchaseReturnOrderView voidSettlement(
            UUID rtvId,
            UUID settlementId,
            PurchaseOrderService.VoidPurchaseOrderPaymentCommand cmd
    ) {
        PurchaseReturnOrder preRtv = rtvRepository.findById(rtvId)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return order not found: " + rtvId));
        if (PurchaseReturnOrder.Status.CANCELLED.name().equals(preRtv.getStatus())) {
            throw new ConflictException("Cannot void settlement on a cancelled supplier return order");
        }
        PurchaseReturnSettlement preSettlement = settlementRepository.findById(settlementId)
                .filter(s -> s.getPurchaseReturnOrderId().equals(preRtv.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return settlement not found: " + settlementId));
        if (preSettlement.isVoided()) {
            throw new ConflictException("Settlement is already voided");
        }

        UUID returnedThrough = cmd != null ? cmd.moneyAccountId() : null;
        moneyAccounts.checkVoid(preSettlement.getMoneyAccountId(), returnedThrough, "SUPPLIER_REFUND".equals(preSettlement.getSettlementType()));

        // Lock in order: PurchaseOrder -> PurchaseOrderPayment -> PurchaseReturnOrder -> PurchaseReturnSettlement
        // to match PurchaseOrderService.voidPayment and avoid lock cycles.
        PurchaseOrder linkedPo = null;
        PurchaseOrderPayment linkedPop = null;
        if ("PO_BALANCE_OFFSET".equals(preSettlement.getSettlementType())) {
            PurchaseOrderPayment prePop = poPaymentRepository.findBySourceRtvSettlementIdAndVoidedFalse(preSettlement.getId())
                    .orElse(null);
            if (prePop != null) {
                linkedPo = poRepository.findByIdForUpdate(prePop.getPurchaseOrderId()).orElse(null);
                linkedPop = poPaymentRepository.findByIdAndPurchaseOrderIdForUpdate(prePop.getId(), prePop.getPurchaseOrderId())
                        .orElse(null);
            }
        }

        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        if (PurchaseReturnOrder.Status.CANCELLED.name().equals(rtv.getStatus())) {
            throw new ConflictException("Cannot void settlement on a cancelled supplier return order");
        }
        UUID targetRtvId = rtv.getId();
        PurchaseReturnSettlement settlement = settlementRepository.findByIdForUpdate(settlementId)
                .filter(s -> s.getPurchaseReturnOrderId().equals(targetRtvId))
                .orElseThrow(() -> new ResourceNotFoundException("Supplier return settlement not found: " + settlementId));
        if (settlement.isVoided()) {
            throw new ConflictException("Settlement is already voided");
        }
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));
        if ("SUPPLIER_CREDIT_NOTE".equals(settlement.getSettlementType())) {
            BigDecimal rem = settlement.getRemainingCreditAmount() != null ? settlement.getRemainingCreditAmount() : BigDecimal.ZERO;
            if (rem.compareTo(settlement.getAmount()) < 0) {
                throw new BusinessRuleException("Cannot void SUPPLIER_CREDIT_NOTE that has already been partially or fully redeemed on a purchase order");
            }
        }

        String reason = cmd != null && cmd.reason() != null && !cmd.reason().isBlank() ? cmd.reason().trim() : null;
        Instant now = Instant.now();

        if ("PO_BALANCE_OFFSET".equals(settlement.getSettlementType())) {
            PurchaseOrderPayment popToVoid = linkedPop != null && !linkedPop.isVoided()
                    ? linkedPop
                    : poPaymentRepository.findBySourceRtvSettlementIdAndVoidedFalse(settlement.getId()).orElse(null);
            if (popToVoid != null && !popToVoid.isVoided()) {
                PurchaseOrder poToSync = linkedPo != null && linkedPo.getId().equals(popToVoid.getPurchaseOrderId())
                        ? linkedPo
                        : poRepository.findByIdForUpdate(popToVoid.getPurchaseOrderId()).orElse(null);
                popToVoid.setVoided(true);
                popToVoid.setVoidedAt(now);
                popToVoid.setVoidReason(reason);
                poPaymentRepository.saveAndFlush(popToVoid);
                if (poToSync != null) {
                    ledger.paymentVoided(PurchaseOrderService.ledgerOrder(poToSync), PurchaseOrderService.ledgerPayment(popToVoid), null,
                            businessDates.toDate(now));
                    syncPurchaseOrderPaymentStatus(poToSync);
                }
            }
        }

        settlement.setVoided(true);
        settlement.setVoidedAt(now);
        settlement.setVoidReason(reason);
        settlementRepository.saveAndFlush(settlement);
        if ("SUPPLIER_REFUND".equals(settlement.getSettlementType())) {
            ledger.refundVoided(ledgerReturn(rtv), settlement.getId(), Money.round(settlement.getAmount()), settlement.getMoneyAccountId(),
                    returnedThrough, businessDates.toDate(now));
        }

        if (PurchaseReturnOrder.Status.COMPLETE.name().equals(rtv.getStatus())) {
            rtv.setStatus(PurchaseReturnOrder.Status.IN_PROGRESS.name());
            rtv.setCompletionDate(null);
            rtv = rtvRepository.saveAndFlush(rtv);
        }

        PurchaseReturnOrderView view = toView(rtv, true);
        auditRecorder.record(PurchasingAuditEntry.rtvAction(
                AuditAction.VOID_SETTLEMENT, before, toRtvSnapshot(view), reason,
                Map.of("settlementId", settlement.getId().toString(), "amount", settlement.getAmount().toPlainString())
        ));
        return view;
    }

    @Transactional
    public PurchaseReturnOrderView cancelOrder(UUID rtvId) {
        PurchaseReturnOrder rtv = requireRtvForUpdate(rtvId);
        if (!PurchaseReturnOrder.Status.PENDING.name().equals(rtv.getStatus())) {
            throw new ConflictException("Only PENDING supplier return orders can be cancelled");
        }
        PurchaseReturnSnapshot before = toRtvSnapshot(toView(rtv, true));
        rtv.setStatus(PurchaseReturnOrder.Status.CANCELLED.name());
        PurchaseReturnOrder saved = rtvRepository.saveAndFlush(rtv);
        PurchaseReturnOrderView view = toView(saved, true);
        auditRecorder.record(PurchasingAuditEntry.rtvAction(AuditAction.CANCEL, before, toRtvSnapshot(view), null, Map.of()));
        return view;
    }

    private PurchaseReturnSnapshot toRtvSnapshot(PurchaseReturnOrderView v) {
        List<RtvLineSnapshot> lineSnaps = v.lines() != null ? v.lines().stream().map(l -> new RtvLineSnapshot(
                l.id(), l.partId(), l.partIpn(), l.stockItemId(), l.quantity(),
                l.replacementReceivedQty(), l.expectedReplacementQty(), l.unitDebitPrice(),
                l.reason(), v.resolutionType()
        )).toList() : List.of();
        List<RtvSettlementSnapshot> settleSnaps = v.settlements() != null ? v.settlements().stream().map(s -> new RtvSettlementSnapshot(
                s.id(), s.settlementType(), s.amount(), s.remainingCreditAmount(),
                s.currency(), s.reference(), s.voided(), s.voidReason()
        )).toList() : List.of();
        return new PurchaseReturnSnapshot(
                v.id(), v.reference(), v.supplierId(), v.supplierName(), v.purchaseOrderId(),
                v.purchaseOrderReference(), v.status(), v.currency(), v.totalReturnValue(),
                v.targetDate(), v.notes(), lineSnaps, settleSnaps
        );
    }

    @Transactional(readOnly = true)
    public String renderBasicDocumentHtml(UUID rtvId) {
        PurchaseReturnOrderView rtv = getPurchaseReturnOrder(rtvId);
        String escCurrency = HtmlDocumentBuilder.escape(rtv.currency());
        StringBuilder rows = new StringBuilder();
        for (PurchaseReturnLineView l : rtv.lines()) {
            String lotOrSerial = "—";
            if (l.serialNumber() != null) {
                lotOrSerial = l.serialNumber();
            } else if (l.batchCode() != null) {
                lotOrSerial = l.batchCode();
            }
            rows.append("<tr>")
                    .append(HtmlDocumentBuilder.tdLeft(HtmlDocumentBuilder.escape(l.partIpn()) + " — " + HtmlDocumentBuilder.escape(l.partName())))
                    .append(HtmlDocumentBuilder.tdMono(HtmlDocumentBuilder.escape(lotOrSerial)))
                    .append(HtmlDocumentBuilder.tdRight(l.quantity() + " " + HtmlDocumentBuilder.escape(l.partUnit())))
                    .append(HtmlDocumentBuilder.tdRight(HtmlDocumentBuilder.formatMoney(l.unitDebitPrice()) + " " + escCurrency))
                    .append(HtmlDocumentBuilder.tdRight(String.valueOf(l.expectedReplacementQty())))
                    .append(HtmlDocumentBuilder.tdRightBold(HtmlDocumentBuilder.formatMoney(l.lineDebitTotal()) + " " + escCurrency))
                    .append("</tr>");
        }
        String totalsHtml = """
                <div>Total Return Value: <strong>%s %s</strong></div>
                <div>Replacement Offset: -%s %s</div>
                <div>Expected Financial Debit: <strong>%s %s</strong></div>
                <div>Settled Amount: %s %s</div>
                <div style="font-size:16px;margin-top:6px">Remaining Debit Balance: <strong>%s %s</strong></div>
                """.formatted(
                HtmlDocumentBuilder.formatMoney(rtv.totalReturnValue()), escCurrency,
                HtmlDocumentBuilder.formatMoney(rtv.expectedReplacementValue()), escCurrency,
                HtmlDocumentBuilder.formatMoney(rtv.expectedFinancialDebitTotal()), escCurrency,
                HtmlDocumentBuilder.formatMoney(rtv.settledFinancialTotal()), escCurrency,
                HtmlDocumentBuilder.formatMoney(rtv.remainingDebitBalance()), escCurrency
        );
        return HtmlDocumentBuilder.renderDocument(new HtmlDocumentBuilder.DocumentSpec(
                new HtmlDocumentBuilder.DocumentHeader(
                        rtv.reference(),
                        "SUPPLIER RETURN / DEBIT NOTE " + rtv.reference(),
                        "Supplier",
                        rtv.guestName() != null ? rtv.guestName() : rtv.supplierName(),
                        rtv.status(),
                        rtv.resolutionType(),
                        rtv.currency()
                ),
                List.of(
                        new HtmlDocumentBuilder.TableColumn("Part", false),
                        new HtmlDocumentBuilder.TableColumn("Serial / Lot", false),
                        new HtmlDocumentBuilder.TableColumn("Qty", true),
                        new HtmlDocumentBuilder.TableColumn("Unit Debit", true),
                        new HtmlDocumentBuilder.TableColumn("Repl. Expected", true),
                        new HtmlDocumentBuilder.TableColumn("Line Total", true)
                ),
                rows.toString(),
                totalsHtml
        ));
    }

    private void addLineItemInternal(PurchaseReturnOrder rtv, AddReturnLineRequest cmd) {
        StockReadPort.StockItemSnapshot item = stockReadPort.requireStockItemSnapshot(cmd.stockItemId());
        BigDecimal qty = cmd.quantity() != null ? cmd.quantity() : item.quantity();
        if (qty.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("quantity must be > 0");
        }
        validateStockAvailableForRtv(item, qty, BigDecimal.ZERO);
        if (partnerReadPort.requireCompanySummary(rtv.getSupplierId()).walkIn()
                && poLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(rtv.getPurchaseOrderId()).stream()
                        .noneMatch(l -> l.getPartId().equals(item.partId()))) {
            throw new BusinessRuleException("WALK_IN_RETURN_LINE",
                    "The item is not on the original purchase order. The walk-in record is shared by unrelated sellers.");
        }

        BigDecimal unitDebit = cmd.unitDebitPrice();
        UUID poLineId = cmd.purchaseOrderLineItemId();
        if (unitDebit == null) {
            unitDebit = resolveDefaultUnitDebitPrice(rtv, item, poLineId);
            if (unitDebit == null) {
                throw new ValidationException("unitDebitPrice is required because no purchase price is available "
                        + "(enter 0 if no debit is due)");
            }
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
                                .map(l -> new OrderDiscountCalculator.LineInput<>(l.getId(), l.getQuantity(), l.getUnitPrice(), l.getDiscountPercent(),
                                        l.getOrderDiscountPerUnit(), l.getOrderDiscountUnits()))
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
        // A saved cost of zero means the goods were free. No cost at all means the user must enter the price.
        return item.purchasePrice();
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
                rtv.setCompletionDate(businessDates.today());
            }
            return rtvRepository.saveAndFlush(rtv);
        }
        return rtv;
    }

    private BigDecimal computeRemainingDebit(List<PurchaseReturnLineItem> lines, List<PurchaseReturnSettlement> settlements) {
        BigDecimal totalReturn = Money.ZERO;
        BigDecimal expectedReplVal = Money.ZERO;
        for (PurchaseReturnLineItem l : lines) {
            totalReturn = totalReturn.add(l.getQuantity().multiply(l.getUnitDebitPrice()).setScale(Money.SCALE, Money.ROUNDING));
            expectedReplVal = expectedReplVal.add(l.getExpectedReplacementQty().multiply(l.getUnitDebitPrice()).setScale(Money.SCALE, Money.ROUNDING));
        }
        BigDecimal expectedDebit = totalReturn.subtract(expectedReplVal).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal settled = settlements.stream()
                .filter(s -> !s.isVoided())
                .map(PurchaseReturnSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
        return HtmlDocumentBuilder.scaleMoney(expectedDebit.subtract(settled).max(BigDecimal.ZERO));
    }

    private void syncPurchaseOrderPaymentStatus(PurchaseOrder po) {
        List<PurchaseOrderLineItem> poLines = poLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
        List<PurchaseOrderExtraLine> poExtras = poExtraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
        var bd = OrderDiscountCalculator.compute(
                poLines.stream()
                        .map(l -> new OrderDiscountCalculator.LineInput<>(l.getId(), l.getQuantity(), l.getUnitPrice(), l.getDiscountPercent(),
                                        l.getOrderDiscountPerUnit(), l.getOrderDiscountUnits()))
                        .toList(),
                po.getDiscountType(),
                po.getDiscountValue()
        );
        BigDecimal extraTotal = poExtras.stream()
                .map(ex -> ex.getQuantity().multiply(ex.getUnitPrice()).setScale(Money.SCALE, Money.ROUNDING))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal total = bd.netMerchandiseTotal().add(extraTotal).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal settled = poPaymentRepository.findByPurchaseOrderIdOrderByPaidAtAsc(po.getId()).stream()
                .filter(p -> !p.isVoided())
                .map(PurchaseOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
        po.setPaymentStatus(PaymentTermsUtils.computePaymentStatus(po.getStatus(), !poLines.isEmpty() || !poExtras.isEmpty(), total, settled));
        poRepository.saveAndFlush(po);
    }

    private static PurchasePostingPort.Return ledgerReturn(PurchaseReturnOrder rtv) {
        return new PurchasePostingPort.Return(rtv.getId(), rtv.getReference(), rtv.getSupplierId());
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
        return PaymentTermsUtils.normalizeEnumValue(
                raw, PurchaseReturnOrder.ResolutionType.class, PurchaseReturnOrder.ResolutionType.REPLACEMENT, "resolutionType"
        );
    }

    private String normalizePaymentMethod(String raw, String settlementType) {
        String defaultMethod = switch (settlementType) {
            case "SUPPLIER_CREDIT_NOTE" -> "CREDIT_NOTE";
            case "PO_BALANCE_OFFSET" -> "PO_OFFSET";
            default -> "BANK_TRANSFER";
        };
        return PaymentTermsUtils.normalizePaymentMethod(
                raw, defaultMethod, Set.of("CASH", "BANK_TRANSFER", "CHECK", "CREDIT_NOTE", "PO_OFFSET", "OTHER")
        );
    }

    private BigDecimal convertAmount(BigDecimal amount, String fromCurrency, String toCurrency) {
        if (amount == null) return Money.ZERO;
        if (fromCurrency == null || toCurrency == null || fromCurrency.equalsIgnoreCase(toCurrency)) {
            return amount.setScale(Money.SCALE, Money.ROUNDING);
        }
        return currencyConversionPort.convert(amount, fromCurrency, toCurrency).setScale(Money.SCALE, Money.ROUNDING);
    }

    private PurchaseReturnOrderView toView(PurchaseReturnOrder rtv, boolean includeDetails) {
        Map<UUID, PartnerReadPort.CompanySummary> suppliers = partnerReadPort.getCompanySummaries(List.of(rtv.getSupplierId()));
        Map<UUID, PurchaseOrder> pos = rtv.getPurchaseOrderId() != null
                ? poRepository.findById(rtv.getPurchaseOrderId()).map(p -> Map.of(p.getId(), p)).orElse(Map.of())
                : Map.of();
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        return toView(rtv, includeDetails, suppliers, pos, null, null, null, null, null, null, baseCurrency);
    }

    private PurchaseReturnOrderView toView(
            PurchaseReturnOrder rtv,
            boolean includeDetails,
            Map<UUID, PartnerReadPort.CompanySummary> suppliersById,
            Map<UUID, PurchaseOrder> posById,
            Map<UUID, List<PurchaseReturnLineItem>> preloadedLines,
            Map<UUID, List<PurchaseReturnSettlement>> preloadedSettlements,
            Map<UUID, List<PurchaseOrderLineItem>> preloadedPoLines,
            Map<UUID, List<PurchaseOrderExtraLine>> preloadedPoExtras,
            Map<UUID, List<PurchaseOrderPayment>> preloadedPoPayments,
            Map<UUID, List<PurchaseReturnSettlement>> preloadedActiveSettlementsByPo,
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

        BigDecimal totalReturnValue = Money.ZERO;
        BigDecimal expectedReplacementValue = Money.ZERO;
        for (PurchaseReturnLineItem l : lines) {
            totalReturnValue = totalReturnValue.add(l.getQuantity().multiply(l.getUnitDebitPrice()).setScale(Money.SCALE, Money.ROUNDING));
            expectedReplacementValue = expectedReplacementValue.add(l.getExpectedReplacementQty().multiply(l.getUnitDebitPrice()).setScale(Money.SCALE, Money.ROUNDING));
        }
        BigDecimal expectedFinancialDebitTotal = totalReturnValue.subtract(expectedReplacementValue).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal settledFinancialTotal = settlements.stream()
                .filter(s -> !s.isVoided())
                .map(PurchaseReturnSettlement::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal remainingDebitBalance = HtmlDocumentBuilder.scaleMoney(expectedFinancialDebitTotal.subtract(settledFinancialTotal).max(BigDecimal.ZERO));

        String settlementStatus;
        if (expectedFinancialDebitTotal.compareTo(BigDecimal.ZERO) == 0 || remainingDebitBalance.compareTo(BigDecimal.ZERO) == 0) {
            settlementStatus = "SETTLED";
        } else if (settledFinancialTotal.compareTo(BigDecimal.ZERO) > 0) {
            settlementStatus = "PARTIALLY_SETTLED";
        } else {
            settlementStatus = "UNSETTLED";
        }

        BigDecimal origPoTotal = null;
        BigDecimal origPoPaid = null;
        BigDecimal origPoBalanceDue = null;
        BigDecimal maxPoOffset = Money.ZERO;
        BigDecimal maxCreditNote = remainingDebitBalance;
        BigDecimal maxCashRefund = remainingDebitBalance;

        if (po != null && !po.getCurrency().equalsIgnoreCase(rtv.getCurrency())) {
            maxPoOffset = Money.ZERO;
            maxCreditNote = Money.ZERO;
            maxCashRefund = Money.ZERO;
        } else if (po != null) {
            List<PurchaseOrderLineItem> poLines = preloadedPoLines != null
                    ? preloadedPoLines.getOrDefault(po.getId(), List.of())
                    : poLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
            List<PurchaseOrderExtraLine> poExtras = preloadedPoExtras != null
                    ? preloadedPoExtras.getOrDefault(po.getId(), List.of())
                    : poExtraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
            var poBd = OrderDiscountCalculator.compute(
                    poLines.stream()
                            .map(l -> new OrderDiscountCalculator.LineInput<>(l.getId(), l.getQuantity(), l.getUnitPrice(), l.getDiscountPercent(),
                                        l.getOrderDiscountPerUnit(), l.getOrderDiscountUnits()))
                            .toList(),
                    po.getDiscountType(),
                    po.getDiscountValue()
            );
            BigDecimal poExtrasTotal = poExtras.stream()
                    .map(ex -> ex.getQuantity().multiply(ex.getUnitPrice()).setScale(Money.SCALE, Money.ROUNDING))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            origPoTotal = poBd.netMerchandiseTotal().add(poExtrasTotal).setScale(Money.SCALE, Money.ROUNDING);
            List<PurchaseOrderPayment> poPayments = preloadedPoPayments != null
                    ? preloadedPoPayments.getOrDefault(po.getId(), List.of())
                    : poPaymentRepository.findByPurchaseOrderIdOrderByPaidAtAsc(po.getId());
            origPoPaid = poPayments.stream()
                    .filter(p -> !p.isVoided() && !"RTV_OFFSET".equals(p.getPaymentMethod()))
                    .map(PurchaseOrderPayment::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(Money.SCALE, Money.ROUNDING);
            BigDecimal origPoDirectPaid = poPayments.stream()
                    .filter(p -> !p.isVoided()
                            && !"RTV_OFFSET".equals(p.getPaymentMethod())
                            && !"SUPPLIER_CREDIT_NOTE".equals(p.getPaymentMethod()))
                    .map(PurchaseOrderPayment::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(Money.SCALE, Money.ROUNDING);
            BigDecimal origRtvOffset = poPayments.stream()
                    .filter(p -> !p.isVoided() && "RTV_OFFSET".equals(p.getPaymentMethod()))
                    .map(PurchaseOrderPayment::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(Money.SCALE, Money.ROUNDING);
            origPoBalanceDue = origPoTotal.subtract(origPoPaid).subtract(origRtvOffset).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);

            maxPoOffset = PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())
                    ? Money.ZERO
                    : remainingDebitBalance.min(origPoBalanceDue).setScale(Money.SCALE, Money.ROUNDING);
            maxCreditNote = remainingDebitBalance.subtract(origPoBalanceDue).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
            List<PurchaseReturnSettlement> activeLinkedSettlements = preloadedActiveSettlementsByPo != null
                    ? preloadedActiveSettlementsByPo.getOrDefault(po.getId(), List.of())
                    : settlementRepository.findActiveByLinkedPurchaseOrderId(po.getId());
            BigDecimal priorCashRefunds = activeLinkedSettlements.stream()
                    .filter(s -> "SUPPLIER_REFUND".equals(s.getSettlementType()))
                    .map(s -> convertAmount(s.getAmount(), s.getCurrency(), po.getCurrency()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal paidCap = origPoDirectPaid.subtract(priorCashRefunds).max(BigDecimal.ZERO);
            maxCashRefund = maxCreditNote.min(paidCap).setScale(Money.SCALE, Money.ROUNDING);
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
                BigDecimal lineTotal = l.getQuantity().multiply(l.getUnitDebitPrice()).setScale(Money.SCALE, Money.ROUNDING);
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
                    s.getNotes(),
                    s.isVoided(),
                    s.getVoidedAt(),
                    s.getVoidReason()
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
                origPoTotal,
                origPoPaid,
                origPoBalanceDue,
                maxPoOffset,
                maxCreditNote,
                maxCashRefund,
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
                rtv.getUpdatedAt(),
                po != null ? po.getGuestName() : null
        );
    }
}
