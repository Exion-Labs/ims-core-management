package com.ims.purchasing.application;

import com.ims.accounting.spi.MoneyAccountPort;
import com.ims.accounting.spi.PurchasePostingPort;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.PurchasingAuditEntry;
import com.ims.common.audit.snapshot.PurchasingSnapshots.PoExtraLineSnapshot;
import com.ims.common.audit.snapshot.PurchasingSnapshots.PoLineSnapshot;
import com.ims.common.audit.snapshot.PurchasingSnapshots.PoPaymentSnapshot;
import com.ims.common.audit.snapshot.PurchasingSnapshots.PurchaseOrderSnapshot;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.common.time.BusinessDateService;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.partner.spi.SupplierProvisioningPort;
import com.ims.purchasing.domain.model.PurchaseOrder;
import com.ims.purchasing.domain.model.PurchaseOrderExtraLine;
import com.ims.purchasing.domain.model.PurchaseOrderLineItem;
import com.ims.purchasing.domain.model.PurchaseOrderPayment;
import com.ims.purchasing.domain.model.PurchaseReturnOrder;
import com.ims.purchasing.domain.model.PurchaseReturnSettlement;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderExtraLineRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderPaymentRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnSettlementRepository;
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
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.DecimalMax;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiresFeature(Feature.PURCHASING)
public class PurchaseOrderService {

    private static final Set<String> DIRECT_PAYMENT_METHODS = Set.of(
            "BANK_TRANSFER", "CASH", "CHECK", "CARD", "OTHER"
    );
    private static final Set<String> ALL_PAYMENT_METHODS = Set.of(
            "BANK_TRANSFER", "CASH", "CHECK", "CARD", "SUPPLIER_CREDIT_NOTE", "OTHER"
    );

    public record PurchaseOrderLineView(
            UUID id,
            UUID purchaseOrderId,
            UUID supplierPartId,
            String supplierSku,
            UUID partId,
            String partIpn,
            String partName,
            String partUnit,
            BigDecimal quantity,
            BigDecimal received,
            BigDecimal remaining,
            BigDecimal packQuantity,
            BigDecimal internalQuantityTotal,
            BigDecimal unitPrice,
            BigDecimal discountPercent,
            BigDecimal grossLineTotal,
            BigDecimal lineDiscountAmount,
            BigDecimal netUnitPrice,
            BigDecimal effectiveUnitPrice,
            BigDecimal effectiveInternalUnitCost,
            String currency,
            BigDecimal lineTotal,
            BigDecimal lineTotalInBase,
            String tenantBaseCurrency,
            UUID destinationLocationId,
            String destinationLocationPath,
            LocalDate targetDate,
            String reference,
            String notes
    ) {}

    public record PurchaseOrderExtraLineView(
            UUID id,
            UUID purchaseOrderId,
            String reference,
            String description,
            BigDecimal quantity,
            BigDecimal unitPrice,
            String currency,
            BigDecimal lineTotal
    ) {}

    public record PurchaseOrderPaymentView(
            UUID id,
            UUID purchaseOrderId,
            BigDecimal amount,
            String currency,
            String paymentMethod,
            UUID sourceRtvSettlementId,
            String sourceRtvReference,
            String reference,
            Instant paidAt,
            String notes,
            boolean voided,
            Instant voidedAt,
            String voidReason
    ) {}

    public record PurchaseOrderView(
            UUID id,
            String reference,
            String description,
            UUID supplierId,
            String supplierName,
            String supplierReference,
            String status,
            String currency,
            String tenantBaseCurrency,
            BigDecimal grossSubtotal,
            BigDecimal lineDiscountTotal,
            BigDecimal subtotal,
            String discountType,
            BigDecimal discountValue,
            BigDecimal orderDiscountAmount,
            BigDecimal extraLinesTotal,
            BigDecimal totalDiscountAmount,
            BigDecimal totalAmount,
            BigDecimal totalAmountInBase,
            String paymentStatus,
            String paymentTerms,
            LocalDate dueDate,
            boolean overdue,
            long daysOverdue,
            BigDecimal paidAmount,
            BigDecimal appliedRtvOffsetAmount,
            BigDecimal supplierCreditAppliedAmount,
            BigDecimal balanceDue,
            BigDecimal balanceDueInBase,
            UUID destinationLocationId,
            String destinationLocationPath,
            LocalDate issueDate,
            LocalDate targetDate,
            LocalDate completeDate,
            String notes,
            List<PurchaseOrderLineView> lines,
            List<PurchaseOrderExtraLineView> extraLines,
            List<PurchaseOrderPaymentView> payments,
            Instant createdAt,
            Instant updatedAt,
            LocalDate lastDeliveryDate,
            String guestName,
            String guestPhone
    ) {
        /** The name for documents and lists: the walk-in seller, or the registered supplier. */
        public String boughtFrom() {
            return guestName != null ? guestName : supplierName;
        }
    }

    public record AvailableSupplierCreditItem(
            UUID settlementId,
            UUID rtvId,
            String rtvReference,
            String currency,
            BigDecimal remainingAmount,
            BigDecimal remainingAmountInSupplierCurrency,
            Instant settledAt
    ) {}

    public record SupplierFinancialSummaryView(
            UUID supplierId,
            String supplierName,
            String defaultCurrency,
            String tenantBaseCurrency,
            String defaultPaymentTerms,
            BigDecimal openPayableInSupplierCurrency,
            BigDecimal overduePayableInSupplierCurrency,
            BigDecimal openPayableInBase,
            BigDecimal overduePayableInBase,
            BigDecimal availableCreditNoteInSupplierCurrency,
            BigDecimal netPayableInSupplierCurrency,
            long openOrderCount,
            long overdueOrderCount,
            List<AvailableSupplierCreditItem> availableCreditNotes
    ) {}

    /**
     * Contains either a registered supplier or the details of a walk-in seller. {@code saveAsSupplier} creates a
     * supplier from those details, and the order is then an ordinary order.
     */
    public record CreatePurchaseOrderCommand(
            UUID supplierId,
            @Size(max = 500) String description,
            @Size(max = 120) String supplierReference,
            @Size(min = 3, max = 3) String currency,
            UUID destinationLocationId,
            LocalDate targetDate,
            String notes,
            @Size(max = 16) String discountType,
            @PositiveOrZero(message = "discountValue must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal discountValue,
            @Size(max = 24) String paymentTerms,
            LocalDate dueDate,
            @Size(max = 150) String guestName,
            @Size(max = 40) String guestPhone,
            boolean saveAsSupplier
    ) {}

    public record UpdatePurchaseOrderPaymentTermsCommand(
            @Size(max = 24) String paymentTerms,
            LocalDate dueDate
    ) {}

    /** A walk-in purchase names the catalog item in {@code partId}. Every other order names a supplier part. */
    public record AddLineItemCommand(
            UUID supplierPartId,
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @PositiveOrZero(message = "unitPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitPrice,
            @PositiveOrZero(message = "discountPercent must be >= 0")
            @DecimalMax(value = "100", message = "discountPercent must be <= 100")
            @Digits(integer = 3, fraction = 4)
            BigDecimal discountPercent,
            UUID destinationLocationId,
            LocalDate targetDate,
            @Size(max = 120) String reference,
            @Size(max = 500) String notes,
            UUID partId
    ) {}

    public record UpdateLineItemCommand(
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @PositiveOrZero(message = "unitPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitPrice,
            @PositiveOrZero(message = "discountPercent must be >= 0")
            @DecimalMax(value = "100", message = "discountPercent must be <= 100")
            @Digits(integer = 3, fraction = 4)
            BigDecimal discountPercent,
            @Size(max = 500) String notes
    ) {}

    public record UpdateOrderDiscountCommand(
            @Size(max = 16) String discountType,
            @PositiveOrZero(message = "discountValue must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal discountValue
    ) {}

    public record AddExtraLineCommand(
            @Size(max = 120) String reference,
            @NotBlank(message = "description is required") @Size(max = 500) String description,
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantity,
            @PositiveOrZero(message = "unitPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitPrice
    ) {}

    public record ReceiveLineRequest(
            @NotNull(message = "lineItemId is required") UUID lineItemId,
            @NotNull(message = "quantityPacks is required")
            @Positive(message = "quantityPacks must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal quantityPacks,
            UUID locationId,
            @Size(max = 100) String batchCode,
            List<@NotBlank @Size(max = 100) String> serialNumbers,
            @Size(max = 500) String notes
    ) {}

    public record ReceiveLineResult(
            UUID purchaseOrderId,
            String orderStatus,
            List<StockReadPort.StockItemView> createdStockItems
    ) {}

    public record RecordPurchaseOrderPaymentCommand(
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount,
            @Size(max = 32) String paymentMethod,
            UUID sourceRtvSettlementId,
            @Size(max = 128) String reference,
            Instant paidAt,
            @Size(max = 500) String notes,
            UUID moneyAccountId
    ) {}

    /**
     * @param moneyAccountId the account the money came back to, when the supplier paid it back; blank when the payment
     *                       was entered by mistake
     */
    public record VoidPurchaseOrderPaymentCommand(
            @Size(max = 250) String reason,
            UUID moneyAccountId
    ) {}

    private final PurchaseOrderRepository poRepository;
    private final PurchaseOrderLineItemRepository lineRepository;
    private final PurchaseOrderExtraLineRepository extraLineRepository;
    private final PurchaseOrderPaymentRepository paymentRepository;
    private final PurchaseReturnSettlementRepository rtvSettlementRepository;
    private final PurchaseReturnOrderRepository rtvRepository;
    private final PartnerReadPort partnerReadPort;
    private final SupplierProvisioningPort supplierProvisioningPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final CatalogReadPort catalogReadPort;
    private final StockReadPort stockReadPort;
    private final StockOperationsPort stockOperationsPort;
    private final ReferenceSequenceService sequenceService;
    private final EntitlementFacade entitlementFacade;
    private final AuditRecorder auditRecorder;
    private final BusinessDateService businessDates;
    private final OutboxWriter outboxWriter;
    private final MoneyAccountPort moneyAccounts;
    private final PurchasePostingPort ledger;

    public PurchaseOrderService(
            PurchaseOrderRepository poRepository,
            PurchaseOrderLineItemRepository lineRepository,
            PurchaseOrderExtraLineRepository extraLineRepository,
            PurchaseOrderPaymentRepository paymentRepository,
            PurchaseReturnSettlementRepository rtvSettlementRepository,
            PurchaseReturnOrderRepository rtvRepository,
            PartnerReadPort partnerReadPort,
            SupplierProvisioningPort supplierProvisioningPort,
            CurrencyConversionPort currencyConversionPort,
            CatalogReadPort catalogReadPort,
            StockReadPort stockReadPort,
            StockOperationsPort stockOperationsPort,
            ReferenceSequenceService sequenceService,
            EntitlementFacade entitlementFacade,
            AuditRecorder auditRecorder,
            BusinessDateService businessDates,
            OutboxWriter outboxWriter,
            MoneyAccountPort moneyAccounts,
            PurchasePostingPort ledger
    ) {
        this.poRepository = poRepository;
        this.lineRepository = lineRepository;
        this.extraLineRepository = extraLineRepository;
        this.paymentRepository = paymentRepository;
        this.rtvSettlementRepository = rtvSettlementRepository;
        this.rtvRepository = rtvRepository;
        this.partnerReadPort = partnerReadPort;
        this.supplierProvisioningPort = supplierProvisioningPort;
        this.currencyConversionPort = currencyConversionPort;
        this.catalogReadPort = catalogReadPort;
        this.stockReadPort = stockReadPort;
        this.stockOperationsPort = stockOperationsPort;
        this.sequenceService = sequenceService;
        this.entitlementFacade = entitlementFacade;
        this.auditRecorder = auditRecorder;
        this.businessDates = businessDates;
        this.outboxWriter = outboxWriter;
        this.moneyAccounts = moneyAccounts;
        this.ledger = ledger;
    }

    @Transactional(readOnly = true)
    public Page<PurchaseOrderView> searchPurchaseOrders(
            String q,
            String status,
            UUID supplierId,
            String paymentStatus,
            Boolean overdue,
            Pageable pageable
    ) {
        LocalDate today = businessDates.today();
        Specification<PurchaseOrder> spec = (root, query, cb) -> {
            List<Predicate> preds = new ArrayList<>();
            if (q != null && !q.isBlank()) {
                String pat = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                preds.add(cb.or(
                        cb.like(cb.lower(root.get("reference")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("description"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("supplierReference"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("guestName"), "")), pat),
                        cb.like(cb.coalesce(root.get("guestPhone"), ""), pat)
                ));
            }
            if (status != null && !status.isBlank()) {
                preds.add(cb.equal(root.get("status"), status.trim().toUpperCase(Locale.ROOT)));
            }
            if (supplierId != null) {
                preds.add(cb.equal(root.get("supplierId"), supplierId));
            }
            if (paymentStatus != null && !paymentStatus.isBlank()) {
                preds.add(cb.equal(root.get("paymentStatus"), paymentStatus.trim().toUpperCase(Locale.ROOT)));
            }
            if (overdue != null) {
                Subquery<Long> hasLinesSub = query.subquery(Long.class);
                Root<PurchaseOrderLineItem> lineRoot = hasLinesSub.from(PurchaseOrderLineItem.class);
                hasLinesSub.select(cb.literal(1L))
                        .where(cb.equal(lineRoot.get("purchaseOrderId"), root.get("id")));
                Subquery<Long> hasExtrasSub = query.subquery(Long.class);
                Root<PurchaseOrderExtraLine> extraRoot = hasExtrasSub.from(PurchaseOrderExtraLine.class);
                hasExtrasSub.select(cb.literal(1L))
                        .where(cb.equal(extraRoot.get("purchaseOrderId"), root.get("id")));
                Predicate isOverduePred = cb.and(
                        cb.notEqual(root.get("status"), PurchaseOrder.Status.CANCELLED.name()),
                        cb.notEqual(root.get("paymentStatus"), "PAID"),
                        cb.isNotNull(root.get("dueDate")),
                        cb.lessThan(root.get("dueDate"), today),
                        cb.or(cb.exists(hasLinesSub), cb.exists(hasExtrasSub))
                );
                preds.add(overdue ? isOverduePred : cb.not(isOverduePred));
            }
            return cb.and(preds.toArray(new Predicate[0]));
        };
        Page<PurchaseOrder> page = poRepository.findAll(spec, pageable);
        List<PurchaseOrder> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(po -> toPurchaseOrderView(po, Map.of(), null, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()));
        }

        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        Set<UUID> poIds = new HashSet<>();
        Set<UUID> supplierIds = new HashSet<>();
        Set<UUID> locIds = new HashSet<>();
        for (PurchaseOrder po : content) {
            poIds.add(po.getId());
            if (po.getSupplierId() != null) supplierIds.add(po.getSupplierId());
            if (po.getDestinationLocationId() != null) locIds.add(po.getDestinationLocationId());
        }

        List<PurchaseOrderLineItem> allLines = lineRepository.findByPurchaseOrderIdInOrderByCreatedAtAsc(poIds);
        List<PurchaseOrderExtraLine> allExtras = extraLineRepository.findByPurchaseOrderIdInOrderByCreatedAtAsc(poIds);

        Set<UUID> partIds = new HashSet<>();
        Set<UUID> spIds = new HashSet<>();
        Map<UUID, List<PurchaseOrderLineItem>> linesByPo = new HashMap<>();
        for (PurchaseOrderLineItem l : allLines) {
            linesByPo.computeIfAbsent(l.getPurchaseOrderId(), k -> new ArrayList<>()).add(l);
            partIds.add(l.getPartId());
            spIds.add(l.getSupplierPartId());
            if (l.getDestinationLocationId() != null) locIds.add(l.getDestinationLocationId());
        }

        Map<UUID, List<PurchaseOrderExtraLine>> extrasByPo = new HashMap<>();
        for (PurchaseOrderExtraLine ex : allExtras) {
            extrasByPo.computeIfAbsent(ex.getPurchaseOrderId(), k -> new ArrayList<>()).add(ex);
        }

        List<PurchaseOrderPayment> allPayments = paymentRepository.findByPurchaseOrderIdInOrderByPaidAtAsc(poIds);
        Map<UUID, List<PurchaseOrderPayment>> paymentsByPo = new HashMap<>();
        for (PurchaseOrderPayment p : allPayments) {
            paymentsByPo.computeIfAbsent(p.getPurchaseOrderId(), k -> new ArrayList<>()).add(p);
        }
        Map<UUID, String> rtvRefsBySettleId = loadRtvRefsBySettlementId(allPayments);

        Map<UUID, PartnerReadPort.CompanySummary> suppliersById = partnerReadPort.getCompanySummaries(supplierIds);
        Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);
        Map<UUID, PartnerReadPort.SupplierPartSummary> spById = partnerReadPort.getSupplierPartSummaries(spIds);
        Map<UUID, StockReadPort.LocationView> locsById = stockReadPort.getLocations(locIds);

        return page.map(po -> toPurchaseOrderView(
                po,
                suppliersById,
                baseCurrency,
                linesByPo,
                extrasByPo,
                paymentsByPo,
                partsById,
                spById,
                locsById,
                rtvRefsBySettleId
        ));
    }

    @Transactional(readOnly = true)
    public PurchaseOrderView getPurchaseOrder(UUID id) {
        return toPurchaseOrderView(requirePo(id));
    }

    @Transactional
    public PurchaseOrderView createPurchaseOrder(CreatePurchaseOrderCommand cmd) {
        WalkInGuest guest = WalkInGuest.fromRequest(
                cmd.supplierId(), cmd.guestName(), cmd.guestPhone(), cmd.saveAsSupplier(), "supplier");
        if (guest == null) {
            PartnerReadPort.CompanySummary supplier = partnerReadPort.requireCompanySummary(cmd.supplierId());
            if (supplier.walkIn()) {
                throw new ValidationException("Enter the name of the walk-in seller instead of selecting the shared record.");
            }
            return createOrder(supplier, null, cmd);
        }
        entitlementFacade.requireFeature(Feature.WALK_IN);
        UUID supplierId = cmd.saveAsSupplier()
                ? supplierProvisioningPort.createSupplier(guest.name(), guest.phone())
                : supplierProvisioningPort.ensureWalkInSupplier();
        return createOrder(partnerReadPort.requireCompanySummary(supplierId), cmd.saveAsSupplier() ? null : guest, cmd);
    }

    private PurchaseOrderView createOrder(PartnerReadPort.CompanySummary supplier, WalkInGuest guest, CreatePurchaseOrderCommand cmd) {
        if (!supplier.supplier()) {
            throw new BusinessRuleException("Company is not marked as a supplier");
        }

        if (cmd.destinationLocationId() != null) {
            StockReadPort.LocationView loc = stockReadPort.requireLocation(cmd.destinationLocationId());
            if (loc.structural()) {
                throw new BusinessRuleException("Destination location cannot be structural");
            }
        }

        String currency = currencyConversionPort.requireTenantBaseCurrency(cmd.currency());

        OrderDiscountCalculator.NormalizedHeaderDiscount headerDiscount =
                OrderDiscountCalculator.normalizeHeaderDiscount(cmd.discountType(), cmd.discountValue());
        PaymentTermsUtils.ResolvedTerms resolvedTerms = PaymentTermsUtils.resolveTermsAndDueDate(
                guest != null ? PaymentTermsUtils.PaymentTerms.DUE_ON_RECEIPT.name() : cmd.paymentTerms(),
                guest != null ? null : cmd.dueDate(),
                supplier.defaultPaymentTerms(),
                businessDates.today(),
                null
        );

        PurchaseOrder po = new PurchaseOrder();
        po.setReference(sequenceService.nextReference("PO"));
        po.setSupplierId(supplier.id());
        if (guest != null) {
            po.setGuest(guest);
        }
        po.setDescription(cmd.description());
        po.setSupplierReference(cmd.supplierReference());
        po.setStatus(PurchaseOrder.Status.PENDING.name());
        po.setCurrency(currency);
        po.setDiscountType(headerDiscount.type().name());
        po.setDiscountValue(headerDiscount.value());
        po.setPaymentStatus("UNPAID");
        po.applyTerms(resolvedTerms);
        po.setDestinationLocationId(cmd.destinationLocationId());
        po.setTargetDate(cmd.targetDate());
        po.setNotes(cmd.notes());

        PurchaseOrder saved = poRepository.saveAndFlush(po);
        PurchaseOrderView createdView = toPurchaseOrderView(saved);
        auditRecorder.record(PurchasingAuditEntry.createPo(toPoSnapshot(createdView)));
        return createdView;
    }

    @Transactional
    public PurchaseOrderView updatePaymentTerms(UUID poId, UpdatePurchaseOrderPaymentTermsCommand cmd) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Cannot update payment terms on a cancelled purchase order");
        }
        if (po.isWalkIn()) {
            throw new BusinessRuleException("WALK_IN_TERMS", "A walk-in order is always due on receipt.");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        LocalDate anchor = po.getIssueDate() != null
                ? po.getIssueDate()
                : (po.getCreatedAt() != null ? po.getCreatedAt().atZone(java.time.ZoneOffset.UTC).toLocalDate() : businessDates.today());
        PaymentTermsUtils.ResolvedTerms resolved = PaymentTermsUtils.resolveTermsAndDueDate(
                cmd.paymentTerms(),
                cmd.dueDate(),
                null,
                anchor,
                po.getLastDeliveryDate()
        );
        po.applyTerms(resolved);
        PurchaseOrder saved = poRepository.saveAndFlush(po);
        PurchaseOrderView view = toPurchaseOrderView(saved);
        auditRecorder.record(PurchasingAuditEntry.editPo(before, toPoSnapshot(view)));
        return view;
    }

    @Transactional
    public PurchaseOrderView addLineItem(UUID poId, AddLineItemCommand cmd) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (PurchaseOrder.Status.COMPLETE.name().equals(po.getStatus())
                || PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Cannot add line items to a completed or cancelled PO");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("Order quantity (packs) must be positive");
        }

        PartnerReadPort.SupplierPartSummary sp = partnerReadPort.getSupplierPart(resolveSupplierPart(po, cmd));
        if (!sp.supplierId().equals(po.getSupplierId())) {
            throw new BusinessRuleException("SupplierPart belongs to a different supplier");
        }
        if (catalogReadPort.findPartSummary(sp.partId()).filter(CatalogReadPort.PartSummary::isService).isPresent()) {
            throw new BusinessRuleException("SERVICE_NOT_PURCHASEABLE: Services cannot be added to a purchase order");
        }

        if (cmd.destinationLocationId() != null) {
            StockReadPort.LocationView loc = stockReadPort.requireLocation(cmd.destinationLocationId());
            if (loc.structural()) {
                throw new BusinessRuleException("Line destination location cannot be structural");
            }
        }

        BigDecimal unitPrice = cmd.unitPrice();
        if (unitPrice == null) {
            Optional<PartnerReadPort.SupplierPriceBreakSummary> best = partnerReadPort.resolveBestPriceBreak(sp.id(), cmd.quantity());
            unitPrice = best.map(pb -> currencyConversionPort.convert(pb.unitPrice(), pb.currency(), po.getCurrency()))
                    .orElseThrow(PurchaseOrderService::missingUnitPrice);
        }

        BigDecimal discountPct = OrderDiscountCalculator.normalizeDiscountPercent(cmd.discountPercent());

        saveDiscountSharesIfReceived(po);
        PurchaseOrderLineItem line = new PurchaseOrderLineItem();
        line.setPurchaseOrderId(po.getId());
        line.setSupplierPartId(sp.id());
        line.setPartId(sp.partId());
        line.setQuantity(cmd.quantity());
        line.setReceived(BigDecimal.ZERO);
        line.setPackQuantity(sp.packQuantity());
        line.setUnitPrice(unitPrice);
        line.setDiscountPercent(discountPct);
        line.setCurrency(po.getCurrency());
        line.setDestinationLocationId(cmd.destinationLocationId() != null ? cmd.destinationLocationId() : po.getDestinationLocationId());
        line.setTargetDate(cmd.targetDate() != null ? cmd.targetDate() : po.getTargetDate());
        line.setReference(cmd.reference());
        line.setNotes(cmd.notes());
        lineRepository.saveAndFlush(line);

        if (countsOnOrder(po)) {
            stockOperationsPort.adjustOnOrderDelta(sp.partId(), cmd.quantity().multiply(sp.packQuantity()));
        }

        refreshAndSavePaymentStatus(po);
        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.editPo(before, toPoSnapshot(view)));
        return view;
    }

    /** The user picks a catalog item on a walk-in purchase, because the seller has no list of supplier parts. */
    private UUID resolveSupplierPart(PurchaseOrder po, AddLineItemCommand cmd) {
        if (!po.isWalkIn()) {
            if (cmd.supplierPartId() == null) {
                throw new ValidationException("supplierPartId is required");
            }
            return cmd.supplierPartId();
        }
        if (cmd.partId() == null || cmd.supplierPartId() != null) {
            throw new ValidationException("Select the item by partId on a walk-in purchase");
        }
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(cmd.partId());
        if (part.isService()) {
            throw new BusinessRuleException("SERVICE_NOT_PURCHASEABLE: Services cannot be added to a purchase order");
        }
        if (!part.active() || !part.purchaseable()) {
            throw new BusinessRuleException("ITEM_NOT_PURCHASEABLE", "'" + part.name() + "' is inactive or cannot be purchased.");
        }
        return supplierProvisioningPort.ensureWalkInSupplierPart(part.id());
    }

    @Transactional
    public PurchaseOrderView updateLineItem(UUID poId, UUID lineId, UpdateLineItemCommand cmd) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (PurchaseOrder.Status.COMPLETE.name().equals(po.getStatus())
                || PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Cannot update line items on a completed or cancelled PO");
        }
        PurchaseOrderLineItem line = lineRepository.findByIdAndPurchaseOrderIdForUpdate(lineId, poId)
                .orElseThrow(() -> new ResourceNotFoundException("PO line item not found"));
        if (line.getReceived().compareTo(BigDecimal.ZERO) > 0) {
            throw new ConflictException("Cannot edit a PO line item that has already received stock");
        }
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("Order quantity (packs) must be positive");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        saveDiscountSharesIfReceived(po);

        BigDecimal oldQty = line.getQuantity();
        BigDecimal unitPrice = cmd.unitPrice();
        if (unitPrice == null) {
            Optional<PartnerReadPort.SupplierPriceBreakSummary> best =
                    partnerReadPort.resolveBestPriceBreak(line.getSupplierPartId(), cmd.quantity());
            unitPrice = best.map(pb -> currencyConversionPort.convert(pb.unitPrice(), pb.currency(), po.getCurrency()))
                    .orElseThrow(PurchaseOrderService::missingUnitPrice);
        }
        BigDecimal discountPct = OrderDiscountCalculator.normalizeDiscountPercent(cmd.discountPercent());

        line.setQuantity(cmd.quantity());
        line.setUnitPrice(unitPrice);
        line.setDiscountPercent(discountPct);
        if (cmd.notes() != null) {
            line.setNotes(cmd.notes());
        }
        lineRepository.saveAndFlush(line);

        List<PurchaseOrderLineItem> allLines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        List<PurchaseOrderExtraLine> allExtras = extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        var breakdown = computeBreakdown(po, allLines);
        OrderDiscountCalculator.validateFixedDiscountWithinSubtotal(
                breakdown.discountType(),
                breakdown.discountValue(),
                breakdown.subtotal(),
                !allLines.isEmpty()
        );
        BigDecimal newTotal = computeTotalAmount(breakdown, allExtras);
        assertTotalCoversSettled(poId, newTotal);

        if (countsOnOrder(po)) {
            BigDecimal qtyDelta = cmd.quantity().subtract(oldQty);
            if (qtyDelta.compareTo(BigDecimal.ZERO) != 0) {
                stockOperationsPort.adjustOnOrderDelta(line.getPartId(), qtyDelta.multiply(line.getPackQuantity()));
            }
        }

        refreshAndSavePaymentStatus(po, !allLines.isEmpty() || !allExtras.isEmpty(), newTotal);
        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.editPo(before, toPoSnapshot(view)));
        return view;
    }

    @Transactional
    public PurchaseOrderView updateOrderDiscount(UUID poId, UpdateOrderDiscountCommand cmd) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (PurchaseOrder.Status.COMPLETE.name().equals(po.getStatus())
                || PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Cannot update discount on a completed or cancelled PO");
        }
        List<PurchaseOrderLineItem> allLines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        boolean anyReceived = allLines.stream().anyMatch(l -> l.getReceived().compareTo(BigDecimal.ZERO) > 0);
        if (anyReceived) {
            throw new ConflictException("Cannot change order discount after stock has been received");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        allLines.forEach(l -> l.setOrderDiscountShare(null));

        OrderDiscountCalculator.NormalizedHeaderDiscount header =
                OrderDiscountCalculator.normalizeHeaderDiscount(cmd.discountType(), cmd.discountValue());
        var breakdown = OrderDiscountCalculator.compute(
                toLineInputs(allLines),
                header.type().name(),
                header.value()
        );
        OrderDiscountCalculator.validateFixedDiscountWithinSubtotal(
                header.type(),
                header.value(),
                breakdown.subtotal(),
                !allLines.isEmpty()
        );
        List<PurchaseOrderExtraLine> allExtras = extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        BigDecimal newTotal = computeTotalAmount(breakdown, allExtras);
        assertTotalCoversSettled(poId, newTotal);

        po.setDiscountType(header.type().name());
        po.setDiscountValue(header.value());
        po.setPaymentStatus(PaymentTermsUtils.computePaymentStatus(
                po.getStatus(), !allLines.isEmpty() || !allExtras.isEmpty(), newTotal, computeNetSettled(poId)));
        PurchaseOrder saved = poRepository.saveAndFlush(po);

        PurchaseOrderView view = toPurchaseOrderView(saved);
        auditRecorder.record(PurchasingAuditEntry.editPo(before, toPoSnapshot(view)));
        return view;
    }

    @Transactional
    public PurchaseOrderView removeLineItem(UUID poId, UUID lineId) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (PurchaseOrder.Status.COMPLETE.name().equals(po.getStatus())
                || PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Cannot remove line items from a completed or cancelled PO");
        }
        PurchaseOrderLineItem line = lineRepository.findByIdAndPurchaseOrderIdForUpdate(lineId, poId)
                .orElseThrow(() -> new ResourceNotFoundException("PO line item not found"));
        if (line.getReceived().compareTo(BigDecimal.ZERO) > 0) {
            throw new ConflictException("Cannot delete a PO line item that has already received stock");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        saveDiscountSharesIfReceived(po);
        List<PurchaseOrderLineItem> remainingLines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId).stream()
                .filter(l -> !l.getId().equals(line.getId()))
                .toList();
        List<PurchaseOrderExtraLine> allExtras = extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        BigDecimal newTotal = computeTotalAmount(computeBreakdown(po, remainingLines), allExtras);
        assertTotalCoversSettled(poId, newTotal);

        if (countsOnOrder(po)) {
            stockOperationsPort.adjustOnOrderDelta(line.getPartId(), line.getQuantity().multiply(line.getPackQuantity()).negate());
        }
        lineRepository.delete(line);
        lineRepository.flush();
        refreshAndSavePaymentStatus(po, !remainingLines.isEmpty() || !allExtras.isEmpty(), newTotal);
        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.editPo(before, toPoSnapshot(view)));
        return view;
    }

    @Transactional
    public PurchaseOrderView addExtraLine(UUID poId, AddExtraLineCommand cmd) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (cmd.description() == null || cmd.description().isBlank()) {
            throw new ValidationException("Extra line description is required");
        }
        if (PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Cannot add extra costs to a cancelled PO");
        }
        if (cmd.unitPrice() == null) {
            throw missingUnitPrice();
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        PurchaseOrderExtraLine extra = new PurchaseOrderExtraLine();
        extra.setPurchaseOrderId(po.getId());
        extra.setReference(cmd.reference());
        extra.setDescription(cmd.description().trim());
        extra.setQuantity(cmd.quantity() != null ? cmd.quantity() : BigDecimal.ONE);
        extra.setUnitPrice(cmd.unitPrice());
        extra.setCurrency(po.getCurrency());
        boolean goodsReceived = anyReceived(lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId));
        BigDecimal charged = goodsReceived ? extra.charge() : Money.ZERO;
        extraLineRepository.saveAndFlush(extra);
        ledger.extraCostAdded(ledgerOrder(po), extra.getId(), businessDates.today(), charged);
        refreshAndSavePaymentStatus(po);
        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.editPo(before, toPoSnapshot(view)));
        return view;
    }

    @Transactional
    public PurchaseOrderView placeOrder(UUID poId) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (!PurchaseOrder.Status.PENDING.name().equals(po.getStatus())
                && !PurchaseOrder.Status.ON_HOLD.name().equals(po.getStatus())) {
            throw new ConflictException("Only PENDING or ON_HOLD purchase orders can be placed");
        }
        List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        if (lines.isEmpty()) {
            throw new BusinessRuleException("Cannot place a purchase order with zero line items");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));

        po.setStatus(PurchaseOrder.Status.PLACED.name());
        if (po.getIssueDate() == null) {
            po.setIssueDate(businessDates.today());
            if (PaymentTermsUtils.PaymentTerms.DUE_ON_RECEIPT.name().equals(po.getPaymentTerms())) {
                po.setDueDate(po.getIssueDate());
            }
        }
        PurchaseOrder saved = poRepository.saveAndFlush(po);

        for (PurchaseOrderLineItem line : lines) {
            stockOperationsPort.adjustOnOrderDelta(line.getPartId(), line.remainingPacks().multiply(line.getPackQuantity()));
        }

        PurchaseOrderView view = toPurchaseOrderView(saved);
        auditRecorder.record(PurchasingAuditEntry.poAction(AuditAction.PLACE, before, toPoSnapshot(view), null, null, Map.of()));
        outboxWriter.enqueue("purchase_order.placed", "PurchaseOrder", saved.getId(),
                Map.of("reference", saved.getReference(), "supplierId", saved.getSupplierId().toString()));
        return view;
    }

    @Transactional
    public PurchaseOrderView holdOrder(UUID poId) {
        PurchaseOrder po = requirePoForUpdate(poId);
        String oldStatus = po.getStatus();
        if (PurchaseOrder.Status.COMPLETE.name().equals(oldStatus)
                || PurchaseOrder.Status.CANCELLED.name().equals(oldStatus)) {
            throw new ConflictException("Cannot place a completed or cancelled order on hold");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        if (countsOnOrder(po)) {
            releaseOnOrder(lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId));
        }
        po.setStatus(PurchaseOrder.Status.ON_HOLD.name());
        PurchaseOrder saved = poRepository.saveAndFlush(po);
        PurchaseOrderView view = toPurchaseOrderView(saved);
        auditRecorder.record(PurchasingAuditEntry.poAction(AuditAction.HOLD, before, toPoSnapshot(view), null, null, Map.of()));
        return view;
    }

    @Transactional
    public PurchaseOrderView cancelOrder(UUID poId) {
        PurchaseOrder po = requirePoForUpdate(poId);
        String oldStatus = po.getStatus();
        if (PurchaseOrder.Status.COMPLETE.name().equals(oldStatus)
                || PurchaseOrder.Status.CANCELLED.name().equals(oldStatus)) {
            throw new ConflictException("Order is already " + oldStatus);
        }
        List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        if (anyReceived(lines)) {
            throw new BusinessRuleException("Cannot cancel an order after goods have been received; "
                    + "use Close remaining for the outstanding quantity");
        }
        BigDecimal netSettled = computeNetSettled(poId);
        if (netSettled.compareTo(BigDecimal.ZERO) > 0) {
            throw new BusinessRuleException("Cannot cancel purchase order with active payments or return offsets (" + netSettled + "); void them first");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));

        if (countsOnOrder(po)) {
            releaseOnOrder(lines);
        }

        po.setStatus(PurchaseOrder.Status.CANCELLED.name());
        po.setPaymentStatus("UNPAID");
        PurchaseOrder saved = poRepository.saveAndFlush(po);
        PurchaseOrderView view = toPurchaseOrderView(saved);
        auditRecorder.record(PurchasingAuditEntry.poAction(AuditAction.CANCEL, before, toPoSnapshot(view), null, null, Map.of()));
        return view;
    }

    /**
     * Ends a partly received order at the quantity already received. The supplier balance for those goods and
     * the extra costs remains due, which cancelling the order would remove.
     */
    @Transactional
    public PurchaseOrderView closeRemaining(UUID poId) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (PurchaseOrder.Status.COMPLETE.name().equals(po.getStatus())
                || PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Order is already " + po.getStatus());
        }
        List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        if (!anyReceived(lines)) {
            throw new BusinessRuleException("Nothing has been received on this order; cancel it instead");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        saveDiscountSharesIfReceived(po);
        if (countsOnOrder(po)) {
            releaseOnOrder(lines);
        }
        return closeAtReceivedQuantity(po, lines, before, AuditAction.CLOSE_REMAINING, null);
    }

    /**
     * Restores the supplier balance of an order that was cancelled after goods were received, which earlier
     * versions allowed. Cancelling had already released the on-order quantity.
     */
    @Transactional
    public PurchaseOrderView restoreCancelledOrder(UUID poId, String reason) {
        PurchaseOrder po = requirePoForUpdate(poId);
        List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        if (!PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus()) || !anyReceived(lines)) {
            throw new ConflictException("Only a cancelled order with received goods can be restored");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        saveDiscountSharesIfReceived(po);
        return closeAtReceivedQuantity(po, lines, before, AuditAction.RESTORE_BALANCE, reason);
    }

    private PurchaseOrderView closeAtReceivedQuantity(
            PurchaseOrder po, List<PurchaseOrderLineItem> lines, PurchaseOrderSnapshot before, AuditAction action, String reason
    ) {
        UUID poId = po.getId();
        List<PurchaseOrderLineItem> kept = lines.stream().filter(l -> l.getReceived().signum() > 0).toList();
        List<PurchaseOrderLineItem> removed = lines.stream().filter(l -> l.getReceived().signum() == 0).toList();
        kept.forEach(l -> l.setQuantity(l.getReceived()));

        List<PurchaseOrderExtraLine> extras = extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        BigDecimal newTotal = computeTotalAmount(computeBreakdown(po, kept), extras);
        BigDecimal excess = computeNetSettled(poId).subtract(newTotal);
        if (excess.signum() > 0) {
            throw new BusinessRuleException("Payments exceed the value of the goods received by "
                    + HtmlDocumentBuilder.formatMoney(excess) + " " + po.getCurrency()
                    + "; void or reduce the payments before closing the remaining quantity");
        }

        lineRepository.deleteAll(removed);
        lineRepository.saveAllAndFlush(kept);
        extras.forEach(PurchaseOrderExtraLine::charge);
        extraLineRepository.saveAllAndFlush(extras);
        ledger.orderRounded(ledgerOrder(po), businessDates.today(), assignRoundingDifference(po, kept, kept.getLast()));
        po.setStatus(PurchaseOrder.Status.COMPLETE.name());
        po.setCompleteDate(businessDates.today());
        refreshAndSavePaymentStatus(po, true, newTotal);

        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.poAction(
                action, before, toPoSnapshot(view), reason, null,
                Map.of("linesRemoved", removed.size())));
        return view;
    }

    /** Records the value of goods received by an earlier version. Called when the books start. */
    @Transactional
    public void recordMissingReceivedValue() {
        for (UUID poId : lineRepository.findOrdersWithoutReceivedValue()) {
            PurchaseOrder po = requirePoForUpdate(poId);
            List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
            var breakdown = computeBreakdown(po, lines);
            lines.forEach(l -> l.recordMissingReceivedValue(breakdown.linesByKey().get(l.getId()).effectiveLineTotal()));
            lineRepository.saveAllAndFlush(lines);
        }
    }

    /** Enters the price of a line that was saved at zero because the price was missing, even after receipt. */
    @Transactional
    public PurchaseOrderView enterMissingLinePrice(UUID poId, UUID lineId, BigDecimal unitPrice, String reason) {
        PurchaseOrder po = requireActivePoForUpdate(poId);
        PurchaseOrderLineItem line = lineRepository.findByIdAndPurchaseOrderIdForUpdate(lineId, poId)
                .orElseThrow(() -> new ResourceNotFoundException("PO line item not found"));
        assertPriceMissing(line.getUnitPrice());
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        saveDiscountSharesIfReceived(po);
        line.setUnitPrice(unitPrice);
        line.setReceivedValue(null);
        lineRepository.saveAndFlush(line);
        return savePriceEntry(po, before, reason);
    }

    @Transactional
    public PurchaseOrderView enterMissingExtraPrice(UUID poId, UUID extraLineId, BigDecimal unitPrice, String reason) {
        PurchaseOrder po = requireActivePoForUpdate(poId);
        PurchaseOrderExtraLine extra = extraLineRepository.findById(extraLineId)
                .filter(e -> e.getPurchaseOrderId().equals(poId))
                .orElseThrow(() -> new ResourceNotFoundException("PO extra line not found"));
        assertPriceMissing(extra.getUnitPrice());
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        extra.setUnitPrice(unitPrice);
        if (extra.getChargedAmount() != null) {
            extra.setChargedAmount(Money.amount(extra.getQuantity(), unitPrice));
        }
        extraLineRepository.saveAndFlush(extra);
        return savePriceEntry(po, before, reason);
    }

    private PurchaseOrder requireActivePoForUpdate(UUID poId) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Cannot enter a price on a cancelled order");
        }
        return po;
    }

    private static void assertPriceMissing(BigDecimal price) {
        if (price.signum() != 0) {
            throw new ConflictException("A price has already been entered");
        }
    }

    private PurchaseOrderView savePriceEntry(PurchaseOrder po, PurchaseOrderSnapshot before, String reason) {
        refreshAndSavePaymentStatus(po);
        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.poAction(
                AuditAction.ENTER_MISSING_PRICE, before, toPoSnapshot(view), reason, null, Map.of()));
        return view;
    }

    /** Orders whose saved payment status differs from the one calculated from their total and payments. */
    @Transactional(readOnly = true)
    public List<UUID> findPaymentStatusDifferences() {
        List<PurchaseOrder> orders = poRepository.findByStatusNot(PurchaseOrder.Status.CANCELLED.name());
        Set<UUID> ids = orders.stream().map(PurchaseOrder::getId).collect(Collectors.toSet());
        Map<UUID, List<PurchaseOrderLineItem>> lines = lineRepository.findByPurchaseOrderIdInOrderByCreatedAtAsc(ids).stream()
                .collect(Collectors.groupingBy(PurchaseOrderLineItem::getPurchaseOrderId));
        Map<UUID, List<PurchaseOrderExtraLine>> extras = extraLineRepository.findByPurchaseOrderIdInOrderByCreatedAtAsc(ids).stream()
                .collect(Collectors.groupingBy(PurchaseOrderExtraLine::getPurchaseOrderId));
        Map<UUID, List<PurchaseOrderPayment>> payments = paymentRepository.findByPurchaseOrderIdInOrderByPaidAtAsc(ids).stream()
                .collect(Collectors.groupingBy(PurchaseOrderPayment::getPurchaseOrderId));
        return orders.stream().filter(po -> {
            List<PurchaseOrderLineItem> poLines = lines.getOrDefault(po.getId(), List.of());
            List<PurchaseOrderExtraLine> poExtras = extras.getOrDefault(po.getId(), List.of());
            String calculated = PaymentTermsUtils.computePaymentStatus(
                    po.getStatus(), !poLines.isEmpty() || !poExtras.isEmpty(),
                    computeTotalAmount(computeBreakdown(po, poLines), poExtras),
                    sumNetSettled(payments.getOrDefault(po.getId(), List.of())));
            return !calculated.equals(po.getPaymentStatus());
        }).map(PurchaseOrder::getId).toList();
    }

    @Transactional
    public PurchaseOrderView recalculatePaymentStatus(UUID poId, String reason) {
        PurchaseOrder po = requirePoForUpdate(poId);
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        refreshAndSavePaymentStatus(po);
        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.poAction(
                AuditAction.RECALCULATE_PAYMENT_STATUS, before, toPoSnapshot(view), reason, null, Map.of()));
        return view;
    }

    /**
     * On-order stock always equals the unreceived quantity of orders in these statuses. An order on hold
     * is not counted, so that placing, editing, and cancelling it all start from the same position.
     */
    private static boolean countsOnOrder(PurchaseOrder po) {
        return PurchaseOrder.Status.PLACED.name().equals(po.getStatus())
                || PurchaseOrder.Status.IN_PROGRESS.name().equals(po.getStatus());
    }

    private void releaseOnOrder(List<PurchaseOrderLineItem> lines) {
        for (PurchaseOrderLineItem line : lines) {
            BigDecimal unreceivedUnits = line.remainingPacks().multiply(line.getPackQuantity());
            if (unreceivedUnits.signum() > 0) {
                stockOperationsPort.adjustOnOrderDelta(line.getPartId(), unreceivedUnits.negate());
            }
        }
    }

    private static boolean anyReceived(List<PurchaseOrderLineItem> lines) {
        return lines.stream().anyMatch(l -> l.getReceived().signum() > 0);
    }

    /** Saves each line's share of a fixed order discount before the first line change that follows a receipt. */
    private void saveDiscountSharesIfReceived(PurchaseOrder po) {
        List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
        if (!OrderDiscountCalculator.DiscountType.FIXED.name().equals(po.getDiscountType())
                || !anyReceived(lines)
                || lines.stream().anyMatch(l -> l.getOrderDiscountPerUnit() != null)) {
            return;
        }
        var breakdown = computeBreakdown(po, lines);
        for (PurchaseOrderLineItem line : lines) {
            line.setOrderDiscountShare(OrderDiscountCalculator.discountShare(
                    breakdown.linesByKey().get(line.getId()), line.getQuantity()));
        }
        lineRepository.saveAllAndFlush(lines);
    }

    private static ValidationException missingUnitPrice() {
        return new ValidationException("unitPrice is required because no supplier price is available (enter 0 if the item is free)");
    }

    /** {@code receivedOn} is the date on which the goods arrived; it defaults to today. */
    @Transactional
    public ReceiveLineResult receiveLineItems(UUID poId, List<ReceiveLineRequest> requests, LocalDate receivedOn) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (!PurchaseOrder.Status.PLACED.name().equals(po.getStatus())
                && !PurchaseOrder.Status.IN_PROGRESS.name().equals(po.getStatus())) {
            throw new ConflictException("Purchase order must be PLACED or IN_PROGRESS to receive items (current: " + po.getStatus() + ")");
        }
        if (requests == null || requests.isEmpty()) {
            throw new ValidationException("At least one receive line request is required");
        }
        requireWalkInPaid(po);
        LocalDate receivedDate = businessDates.resolveDate(receivedOn, "receivedDate");
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));

        List<PurchaseOrderLineItem> poLinesBeforeReceive = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        var receiveBreakdown = computeBreakdown(po, poLinesBeforeReceive);

        record Receipt(ReceiveLineRequest request, PurchaseOrderLineItem line, UUID locationId, BigDecimal value) {}
        List<Receipt> receipts = new ArrayList<>();
        for (ReceiveLineRequest req : requests) {
            if (req.lineItemId() == null || req.quantityPacks() == null || req.quantityPacks().compareTo(BigDecimal.ZERO) <= 0) {
                throw new ValidationException("lineItemId and positive quantityPacks are required");
            }
            PurchaseOrderLineItem line = lineRepository.findByIdAndPurchaseOrderIdForUpdate(req.lineItemId(), poId)
                    .orElseThrow(() -> new ResourceNotFoundException("PO line item not found: " + req.lineItemId()));

            BigDecimal remaining = line.remainingPacks();
            if (req.quantityPacks().compareTo(remaining) > 0) {
                throw new BusinessRuleException("Cannot receive " + req.quantityPacks() + " packs; only " + remaining + " packs remaining");
            }

            UUID destLocId = req.locationId() != null ? req.locationId() : line.getDestinationLocationId();
            if (destLocId == null) {
                throw new ValidationException("Destination locationId is required for receiving");
            }
            BigDecimal value = line.receive(req.quantityPacks(), receiveBreakdown.linesByKey().get(line.getId()).effectiveLineTotal());
            lineRepository.saveAndFlush(line);
            receipts.add(new Receipt(req, line, destLocId, value));
        }

        List<PurchaseOrderLineItem> allLines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        boolean allComplete = allLines.stream().allMatch(l -> l.remainingPacks().compareTo(BigDecimal.ZERO) <= 0);
        if (allComplete) {
            Receipt last = receipts.removeLast();
            BigDecimal difference = assignRoundingDifference(po, allLines, last.line());
            receipts.add(new Receipt(last.request(), last.line(), last.locationId(), last.value().add(difference)));
        }

        List<StockReadPort.StockItemView> createdStock = new ArrayList<>();
        BigDecimal stockValue = Money.ZERO;
        for (Receipt receipt : receipts) {
            ReceiveLineRequest req = receipt.request();
            PurchaseOrderLineItem line = receipt.line();
            BigDecimal internalQty = req.quantityPacks().multiply(line.getPackQuantity());
            BigDecimal internalUnitCost = stockUnitCost(receiveBreakdown, line);
            String notes = req.notes() != null ? req.notes() : "Received on " + po.getReference();
            stockValue = stockValue.add(receipt.value());

            if (req.serialNumbers() != null && !req.serialNumbers().isEmpty()) {
                if (BigDecimal.valueOf(req.serialNumbers().size()).compareTo(internalQty) != 0) {
                    throw new BusinessRuleException("Serial number count (" + req.serialNumbers().size() + ") must match received internal units (" + internalQty + ")");
                }
                BigDecimal assigned = Money.ZERO;
                for (int i = 0; i < req.serialNumbers().size(); i++) {
                    BigDecimal upToHere = receipt.value().multiply(BigDecimal.valueOf(i + 1L)).divide(internalQty, Money.SCALE, Money.ROUNDING);
                    createdStock.add(stockOperationsPort.createStock(new StockOperationsPort.CreateStockSpec(
                            line.getPartId(), receipt.locationId(), BigDecimal.ONE, req.serialNumbers().get(i), req.batchCode(), "OK",
                            null, internalUnitCost, line.getCurrency(), null, false, null, notes, upToHere.subtract(assigned)
                    )));
                    assigned = upToHere;
                }
            } else {
                createdStock.add(stockOperationsPort.createStock(new StockOperationsPort.CreateStockSpec(
                        line.getPartId(), receipt.locationId(), internalQty, null, req.batchCode(), "OK",
                        null, internalUnitCost, line.getCurrency(), null, false, null, notes, receipt.value()
                )));
            }
            stockOperationsPort.adjustOnOrderDelta(line.getPartId(), internalQty.negate());
        }

        if (allComplete) {
            po.setStatus(PurchaseOrder.Status.COMPLETE.name());
            po.setCompleteDate(receivedDate);
        } else {
            po.setStatus(PurchaseOrder.Status.IN_PROGRESS.name());
        }
        po.recordDelivery(receivedDate);
        PurchaseOrder savedPo = poRepository.saveAndFlush(po);

        List<PurchaseOrderExtraLine> extras = extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        BigDecimal extraCosts = extras.stream().map(PurchaseOrderExtraLine::charge).reduce(Money.ZERO, BigDecimal::add);
        extraLineRepository.saveAllAndFlush(extras);
        ledger.goodsReceived(ledgerOrder(po), receivedDate, stockValue, extraCosts);

        auditRecorder.record(PurchasingAuditEntry.poAction(
                AuditAction.RECEIVE, before, toPoSnapshot(toPurchaseOrderView(savedPo)), null, null,
                Map.of("itemsCreated", createdStock.size(), "linesReceived", requests.size())
        ));
        outboxWriter.enqueue("purchase_order.received", "PurchaseOrder", savedPo.getId(),
                Map.of("reference", savedPo.getReference(), "status", savedPo.getStatus(), "itemsCreated", createdStock.size()));

        return new ReceiveLineResult(savedPo.getId(), savedPo.getStatus(), createdStock);
    }

    /**
     * A percentage discount is rounded across the lines again whenever a line changes, which can move a cent between
     * lines already received. When the order is complete, the last line takes that cent, so that the recorded value
     * equals the order total.
     */
    private BigDecimal assignRoundingDifference(PurchaseOrder po, List<PurchaseOrderLineItem> lines, PurchaseOrderLineItem last) {
        if (lines.stream().anyMatch(l -> l.getReceivedValue() == null)) {
            return Money.ZERO;
        }
        BigDecimal recorded = lines.stream().map(PurchaseOrderLineItem::getReceivedValue).reduce(Money.ZERO, BigDecimal::add);
        BigDecimal difference = Money.round(computeBreakdown(po, lines).netMerchandiseTotal().subtract(recorded));
        if (difference.signum() != 0) {
            last.setReceivedValue(last.getReceivedValue().add(difference));
            lineRepository.saveAndFlush(last);
        }
        return difference;
    }

    static PurchasePostingPort.Order ledgerOrder(PurchaseOrder po) {
        return new PurchasePostingPort.Order(po.getId(), po.getReference(), po.getSupplierId());
    }

    static PurchasePostingPort.Payment ledgerPayment(PurchaseOrderPayment payment) {
        boolean withCredit = "RTV_OFFSET".equals(payment.getPaymentMethod()) || "SUPPLIER_CREDIT_NOTE".equals(payment.getPaymentMethod());
        return new PurchasePostingPort.Payment(payment.getId(), withCredit, Money.round(payment.getAmount()), payment.getMoneyAccountId());
    }

    private void savePayment(PurchaseOrder po, PurchaseOrderPayment payment) {
        paymentRepository.saveAndFlush(payment);
        ledger.paymentRecorded(ledgerOrder(po), ledgerPayment(payment), businessDates.toDate(payment.getPaidAt()));
    }

    // =========================================================================
    // Supplier Payments, Credit Note Redemptions & AP Summary
    // =========================================================================

    @Transactional
    public PurchaseOrderView recordPayment(UUID poId, RecordPurchaseOrderPaymentCommand cmd) {
        PurchaseOrder po = requirePoForUpdate(poId);
        if (PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())) {
            throw new ConflictException("Cannot record payment on a cancelled purchase order");
        }
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));
        String method = cmd.paymentMethod() != null && !cmd.paymentMethod().isBlank()
                ? cmd.paymentMethod().trim().toUpperCase(Locale.ROOT)
                : "BANK_TRANSFER";
        if (!ALL_PAYMENT_METHODS.contains(method)) {
            throw new ValidationException("Invalid paymentMethod: " + method);
        }
        if (po.isWalkIn() && !DIRECT_PAYMENT_METHODS.contains(method)) {
            throw new BusinessRuleException("WALK_IN_PAYMENT_METHOD",
                    "Supplier credit cannot be used for a walk-in seller because the record is shared.");
        }

        List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        List<PurchaseOrderExtraLine> extras = extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(poId);
        BigDecimal totalAmount = computeTotalAmount(computeBreakdown(po, lines), extras);
        BigDecimal netSettled = computeNetSettled(poId);
        BigDecimal balanceDue = HtmlDocumentBuilder.scaleMoney(totalAmount.subtract(netSettled).max(BigDecimal.ZERO));
        BigDecimal amount = cmd.amount().setScale(Money.SCALE, Money.ROUNDING);

        if (balanceDue.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessRuleException("Purchase order is already paid in full");
        }
        if (amount.compareTo(balanceDue) > 0) {
            throw new BusinessRuleException("Payment amount (" + amount + ") exceeds balance due (" + balanceDue + ")");
        }

        Instant paidAt = businessDates.resolveInstant(cmd.paidAt(), "paidAt");
        moneyAccounts.check(cmd.moneyAccountId(), DIRECT_PAYMENT_METHODS.contains(method));

        if (DIRECT_PAYMENT_METHODS.contains(method)) {
            PurchaseOrderPayment payment = new PurchaseOrderPayment();
            payment.setPurchaseOrderId(po.getId());
            payment.setAmount(amount);
            payment.setCurrency(po.getCurrency());
            payment.setPaymentMethod(method);
            payment.setReference(cmd.reference());
            payment.setPaidAt(paidAt);
            payment.setNotes(cmd.notes());
            payment.setMoneyAccountId(cmd.moneyAccountId());
            savePayment(po, payment);
        } else {
            redeemSupplierCreditNote(po, amount, cmd.sourceRtvSettlementId(), cmd.reference(), paidAt, cmd.notes());
        }

        refreshAndSavePaymentStatus(po, !lines.isEmpty() || !extras.isEmpty(), totalAmount);
        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.poAction(
                AuditAction.RECORD_PAYMENT, before, toPoSnapshot(view), null, null,
                Map.of("method", method, "amount", amount.toPlainString(), "paymentStatus", po.getPaymentStatus())
        ));
        outboxWriter.enqueue("purchase_order.payment_recorded", "PurchaseOrder", po.getId(),
                Map.of("reference", po.getReference(), "method", method, "amount", amount.toPlainString()));
        return view;
    }

    @Transactional
    public PurchaseOrderView voidPayment(UUID poId, UUID paymentId, VoidPurchaseOrderPaymentCommand cmd) {
        PurchaseOrder po = requirePoForUpdate(poId);
        PurchaseOrderPayment payment = paymentRepository.findByIdAndPurchaseOrderIdForUpdate(paymentId, poId)
                .orElseThrow(() -> new ResourceNotFoundException("Purchase order payment not found: " + paymentId));
        if (payment.isVoided()) {
            throw new ConflictException("Payment is already voided");
        }
        UUID returnedThrough = cmd != null ? cmd.moneyAccountId() : null;
        moneyAccounts.checkVoid(payment.getMoneyAccountId(), returnedThrough, DIRECT_PAYMENT_METHODS.contains(payment.getPaymentMethod()));
        PurchaseOrderSnapshot before = toPoSnapshot(toPurchaseOrderView(po));

        String reason = cmd != null && cmd.reason() != null && !cmd.reason().isBlank() ? cmd.reason().trim() : null;
        Instant now = Instant.now();

        if (!"RTV_OFFSET".equals(payment.getPaymentMethod()) && !"SUPPLIER_CREDIT_NOTE".equals(payment.getPaymentMethod())) {
            List<PurchaseOrderPayment> allPayments = paymentRepository.findByPurchaseOrderIdOrderByPaidAtAsc(poId);
            BigDecimal currentDirectPaid = sumDirectPaidAmount(allPayments);
            BigDecimal remainingPaidAfterVoid = currentDirectPaid.subtract(payment.getAmount()).max(BigDecimal.ZERO);
            BigDecimal priorRtvCashRefunds = rtvSettlementRepository.findActiveByLinkedPurchaseOrderId(poId).stream()
                    .filter(s -> "SUPPLIER_REFUND".equals(s.getSettlementType()))
                    .map(s -> convertAmount(s.getAmount(), s.getCurrency(), po.getCurrency()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (remainingPaidAfterVoid.compareTo(priorRtvCashRefunds) < 0) {
                throw new BusinessRuleException(
                        "Cannot void payment because linked RTV cash refunds (" + priorRtvCashRefunds
                                + ") already drew against this paid balance"
                );
            }
        }

        if ("RTV_OFFSET".equals(payment.getPaymentMethod()) && payment.getSourceRtvSettlementId() != null) {
            PurchaseReturnSettlement preSettlement = rtvSettlementRepository.findById(payment.getSourceRtvSettlementId())
                    .orElse(null);
            if (preSettlement != null && !preSettlement.isVoided()) {
                // Lock PurchaseReturnOrder before PurchaseReturnSettlement to match PurchaseReturnOrderService.voidSettlement
                PurchaseReturnOrder rtv = rtvRepository.findByIdForUpdate(preSettlement.getPurchaseReturnOrderId())
                        .orElse(null);
                PurchaseReturnSettlement settlement = rtvSettlementRepository.findByIdForUpdate(preSettlement.getId())
                        .orElse(null);
                if (settlement != null && !settlement.isVoided()) {
                    settlement.setVoided(true);
                    settlement.setVoidedAt(now);
                    settlement.setVoidReason(reason);
                    rtvSettlementRepository.saveAndFlush(settlement);
                    if (rtv != null && PurchaseReturnOrder.Status.COMPLETE.name().equals(rtv.getStatus())) {
                        rtv.setStatus(PurchaseReturnOrder.Status.IN_PROGRESS.name());
                        rtv.setCompletionDate(null);
                        rtvRepository.saveAndFlush(rtv);
                    }
                }
            }
        } else if ("SUPPLIER_CREDIT_NOTE".equals(payment.getPaymentMethod()) && payment.getSourceRtvSettlementId() != null) {
            PurchaseReturnSettlement settlement = rtvSettlementRepository.findByIdForUpdate(payment.getSourceRtvSettlementId())
                    .orElseThrow(() -> new ResourceNotFoundException("Source RTV supplier credit note not found"));
            BigDecimal rem = settlement.getRemainingCreditAmount() != null ? settlement.getRemainingCreditAmount() : BigDecimal.ZERO;
            settlement.setRemainingCreditAmount(rem.add(payment.getAmount()).setScale(Money.SCALE, Money.ROUNDING));
            rtvSettlementRepository.saveAndFlush(settlement);
        }

        payment.setVoided(true);
        payment.setVoidedAt(now);
        payment.setVoidReason(reason);
        paymentRepository.saveAndFlush(payment);
        ledger.paymentVoided(ledgerOrder(po), ledgerPayment(payment), returnedThrough, businessDates.toDate(now));

        refreshAndSavePaymentStatus(po);
        PurchaseOrderView view = toPurchaseOrderView(po);
        auditRecorder.record(PurchasingAuditEntry.poAction(
                AuditAction.VOID_PAYMENT, before, toPoSnapshot(view), reason, null,
                Map.of("paymentId", payment.getId().toString(), "amount", payment.getAmount().toPlainString())
        ));
        return view;
    }

    private PurchaseOrderSnapshot toPoSnapshot(PurchaseOrderView v) {
        List<PoLineSnapshot> lineSnaps = v.lines() != null ? v.lines().stream().map(l -> new PoLineSnapshot(
                l.id(), l.partId(), l.partIpn(), l.quantity(), l.received(),
                l.unitPrice(), l.discountPercent(), l.lineTotal(), l.destinationLocationId(), l.reference()
        )).toList() : List.of();
        List<PoExtraLineSnapshot> extraSnaps = v.extraLines() != null ? v.extraLines().stream().map(e -> new PoExtraLineSnapshot(
                e.id(), e.description(), e.quantity(), e.unitPrice(), e.lineTotal()
        )).toList() : List.of();
        List<PoPaymentSnapshot> paySnaps = v.payments() != null ? v.payments().stream().map(p -> new PoPaymentSnapshot(
                p.id(), p.amount(), p.currency(), p.paymentMethod(), p.reference(), p.paidAt(), p.voided(), p.voidReason()
        )).toList() : List.of();
        return new PurchaseOrderSnapshot(
                v.id(), v.reference(), v.supplierId(), v.supplierName(), v.status(), v.currency(),
                v.paymentTerms(), v.issueDate(), v.targetDate(), v.dueDate(), v.discountType(),
                v.discountValue(), v.subtotal(), v.totalAmount(), v.paidAmount(), v.balanceDue(),
                v.paymentStatus(), v.supplierReference(), v.notes(), lineSnaps, extraSnaps, paySnaps,
                v.guestName(), v.guestPhone()
        );
    }

    @Transactional(readOnly = true)
    public SupplierFinancialSummaryView getSupplierFinancialSummary(UUID supplierId) {
        PartnerReadPort.CompanySummary supplier = partnerReadPort.requireCompanySummary(supplierId);
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        String supplierCurrency = supplier.defaultCurrency() != null ? supplier.defaultCurrency() : baseCurrency;
        LocalDate today = businessDates.today();

        List<PurchaseOrder> orders = poRepository.findBySupplierIdAndStatusNot(supplierId, PurchaseOrder.Status.CANCELLED.name());
        Set<UUID> poIds = new HashSet<>();
        for (PurchaseOrder po : orders) poIds.add(po.getId());

        Map<UUID, List<PurchaseOrderLineItem>> linesByPo = new HashMap<>();
        Map<UUID, List<PurchaseOrderExtraLine>> extrasByPo = new HashMap<>();
        Map<UUID, List<PurchaseOrderPayment>> paymentsByPo = new HashMap<>();
        if (!poIds.isEmpty()) {
            for (PurchaseOrderLineItem l : lineRepository.findByPurchaseOrderIdInOrderByCreatedAtAsc(poIds)) {
                linesByPo.computeIfAbsent(l.getPurchaseOrderId(), k -> new ArrayList<>()).add(l);
            }
            for (PurchaseOrderExtraLine ex : extraLineRepository.findByPurchaseOrderIdInOrderByCreatedAtAsc(poIds)) {
                extrasByPo.computeIfAbsent(ex.getPurchaseOrderId(), k -> new ArrayList<>()).add(ex);
            }
            for (PurchaseOrderPayment p : paymentRepository.findByPurchaseOrderIdInOrderByPaidAtAsc(poIds)) {
                paymentsByPo.computeIfAbsent(p.getPurchaseOrderId(), k -> new ArrayList<>()).add(p);
            }
        }

        BigDecimal openInSupp = Money.ZERO;
        BigDecimal overdueInSupp = Money.ZERO;
        BigDecimal openInBase = Money.ZERO;
        BigDecimal overdueInBase = Money.ZERO;
        long openCount = 0;
        long overdueCount = 0;

        for (PurchaseOrder po : orders) {
            List<PurchaseOrderLineItem> lines = linesByPo.getOrDefault(po.getId(), List.of());
            List<PurchaseOrderExtraLine> extras = extrasByPo.getOrDefault(po.getId(), List.of());
            List<PurchaseOrderPayment> payments = paymentsByPo.getOrDefault(po.getId(), List.of());
            BigDecimal total = computeTotalAmount(computeBreakdown(po, lines), extras);
            BigDecimal settled = sumNetSettled(payments);
            BigDecimal balanceDue = total.subtract(settled).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
            if (balanceDue.compareTo(BigDecimal.ZERO) <= 0) continue;

            openCount++;
            BigDecimal balSupp = convertAmount(balanceDue, po.getCurrency(), supplierCurrency);
            BigDecimal balBase = convertAmount(balanceDue, po.getCurrency(), baseCurrency);
            openInSupp = openInSupp.add(balSupp);
            openInBase = openInBase.add(balBase);

            long daysOver = PaymentTermsUtils.daysOverdue(po.getStatus(), balanceDue, po.getDueDate(), today);
            if (daysOver > 0) {
                overdueCount++;
                overdueInSupp = overdueInSupp.add(balSupp);
                overdueInBase = overdueInBase.add(balBase);
            }
        }

        List<PurchaseReturnSettlement> creditNotes = rtvSettlementRepository.findAvailableCreditNotesForSupplier(supplierId);
        Map<UUID, String> rtvRefsById = new HashMap<>();
        if (!creditNotes.isEmpty()) {
            Set<UUID> rtvIds = new HashSet<>();
            for (PurchaseReturnSettlement s : creditNotes) rtvIds.add(s.getPurchaseReturnOrderId());
            for (PurchaseReturnOrder rtv : rtvRepository.findAllById(rtvIds)) {
                rtvRefsById.put(rtv.getId(), rtv.getReference());
            }
        }

        List<AvailableSupplierCreditItem> creditItems = new ArrayList<>();
        BigDecimal totalCreditNoteInSupp = Money.ZERO;
        for (PurchaseReturnSettlement s : creditNotes) {
            BigDecimal rem = s.getRemainingCreditAmount() != null ? s.getRemainingCreditAmount() : BigDecimal.ZERO;
            BigDecimal remInSupp = convertAmount(rem, s.getCurrency(), supplierCurrency);
            totalCreditNoteInSupp = totalCreditNoteInSupp.add(remInSupp);
            creditItems.add(new AvailableSupplierCreditItem(
                    s.getId(),
                    s.getPurchaseReturnOrderId(),
                    rtvRefsById.getOrDefault(s.getPurchaseReturnOrderId(), "RTV"),
                    s.getCurrency(),
                    rem.setScale(Money.SCALE, Money.ROUNDING),
                    remInSupp,
                    s.getSettledAt()
            ));
        }
        creditItems.sort(Comparator.comparing(AvailableSupplierCreditItem::settledAt).thenComparing(AvailableSupplierCreditItem::settlementId));

        BigDecimal netPayable = openInSupp.subtract(totalCreditNoteInSupp).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);

        return new SupplierFinancialSummaryView(
                supplier.id(),
                supplier.name(),
                supplierCurrency,
                baseCurrency,
                supplier.defaultPaymentTerms(),
                openInSupp,
                overdueInSupp,
                openInBase,
                overdueInBase,
                totalCreditNoteInSupp,
                netPayable,
                openCount,
                overdueCount,
                creditItems
        );
    }

    @Transactional(readOnly = true)
    public String renderBasicDocumentHtml(UUID poId) {
        PurchaseOrderView po = getPurchaseOrder(poId);
        StringBuilder rowsHtml = new StringBuilder();
        for (PurchaseOrderLineView line : po.lines()) {
            String discLabel = line.discountPercent() != null && line.discountPercent().compareTo(BigDecimal.ZERO) > 0
                    ? line.discountPercent().stripTrailingZeros().toPlainString() + "%"
                    : "—";
            rowsHtml.append("<tr>")
                    .append(HtmlDocumentBuilder.tdMono(escapeHtml(line.supplierSku())))
                    .append(HtmlDocumentBuilder.tdLeft(escapeHtml(line.partIpn()) + " — " + escapeHtml(line.partName())))
                    .append(HtmlDocumentBuilder.tdRight(line.quantity() + " (×" + line.packQuantity() + " " + escapeHtml(line.partUnit()) + ")"))
                    .append(HtmlDocumentBuilder.tdRight(HtmlDocumentBuilder.formatMoney(line.unitPrice()) + " " + escapeHtml(line.currency())))
                    .append(HtmlDocumentBuilder.tdRight(discLabel))
                    .append(HtmlDocumentBuilder.tdRightBold(HtmlDocumentBuilder.formatMoney(line.lineTotal()) + " " + escapeHtml(line.currency())))
                    .append("</tr>");
        }
        StringBuilder summaryRows = new StringBuilder();
        summaryRows.append("<div>Subtotal: <strong>").append(HtmlDocumentBuilder.formatMoney(po.subtotal())).append(" ").append(escapeHtml(po.currency())).append("</strong></div>");
        if (po.lineDiscountTotal() != null && po.lineDiscountTotal().compareTo(BigDecimal.ZERO) > 0) {
            summaryRows.append("<div style='color:#15803d'>Line Discounts: -").append(HtmlDocumentBuilder.formatMoney(po.lineDiscountTotal())).append(" ").append(escapeHtml(po.currency())).append("</div>");
        }
        if (po.orderDiscountAmount() != null && po.orderDiscountAmount().compareTo(BigDecimal.ZERO) > 0) {
            String label = "PERCENT".equals(po.discountType())
                    ? "Order Discount (" + po.discountValue().stripTrailingZeros().toPlainString() + "%)"
                    : "Order Discount";
            summaryRows.append("<div style='color:#15803d'>").append(label).append(": -").append(HtmlDocumentBuilder.formatMoney(po.orderDiscountAmount())).append(" ").append(escapeHtml(po.currency())).append("</div>");
        }
        if (po.extraLinesTotal() != null && po.extraLinesTotal().compareTo(BigDecimal.ZERO) > 0) {
            summaryRows.append("<div>Extra Charges: +").append(HtmlDocumentBuilder.formatMoney(po.extraLinesTotal())).append(" ").append(escapeHtml(po.currency())).append("</div>");
        }
        summaryRows.append("<div>Paid / Credited: ").append(HtmlDocumentBuilder.formatMoney(po.paidAmount().add(po.appliedRtvOffsetAmount()))).append(" ").append(escapeHtml(po.currency())).append("</div>");
        summaryRows.append("<div><strong>Balance Due: ").append(HtmlDocumentBuilder.formatMoney(po.balanceDue())).append(" ").append(escapeHtml(po.currency())).append("</strong> (").append(escapeHtml(po.paymentStatus())).append(")</div>");
        summaryRows.append("<div style=\"margin-top:8px;font-size:16px;border-top:2px solid #18181B;padding-top:8px\">Total: <strong>")
                .append(HtmlDocumentBuilder.formatMoney(po.totalAmount())).append(" ").append(escapeHtml(po.currency()))
                .append("</strong> (≈ ").append(HtmlDocumentBuilder.formatMoney(po.totalAmountInBase())).append(" ").append(escapeHtml(po.tenantBaseCurrency()))
                .append(")</div>");

        String leftHeaderHtml = """
                <h1 style="margin:0;font-size:24px">PURCHASE ORDER %s</h1>
                <p style="margin:4px 0;color:#52525B">Supplier: <strong>%s</strong></p>
                """.formatted(
                escapeHtml(po.reference()),
                escapeHtml(po.boughtFrom())
        );
        String rightHeaderHtml = """
                <div>Status: <strong>%s</strong></div>
                <div>Currency: <strong>%s</strong></div>
                <div>Issue Date: %s | Terms: %s | Due: %s</div>
                """.formatted(
                escapeHtml(po.status()),
                escapeHtml(po.currency()),
                po.issueDate() != null ? po.issueDate().toString() : "Draft",
                escapeHtml(po.paymentTerms()),
                escapeHtml(PaymentTermsUtils.describeDueDate(po.paymentTerms(), po.dueDate()))
        );
        List<HtmlDocumentBuilder.TableColumn> columns = List.of(
                new HtmlDocumentBuilder.TableColumn("Vendor SKU", false),
                new HtmlDocumentBuilder.TableColumn("Part", false),
                new HtmlDocumentBuilder.TableColumn("Qty (Packs)", true),
                new HtmlDocumentBuilder.TableColumn("Unit Price", true),
                new HtmlDocumentBuilder.TableColumn("Disc %", true),
                new HtmlDocumentBuilder.TableColumn("Line Total", true)
        );
        return HtmlDocumentBuilder.renderDocument(
                po.reference(),
                leftHeaderHtml,
                rightHeaderHtml,
                columns,
                rowsHtml.toString(),
                summaryRows.toString()
        );
    }

    private void redeemSupplierCreditNote(
            PurchaseOrder po, BigDecimal amount, UUID sourceRtvSettlementId,
            String reference, Instant paidAt, String notes
    ) {
        if (sourceRtvSettlementId != null) {
            PurchaseReturnSettlement credit = rtvSettlementRepository.findByIdForUpdate(sourceRtvSettlementId)
                    .orElseThrow(() -> new ResourceNotFoundException("RTV supplier credit note not found: " + sourceRtvSettlementId));
            PurchaseReturnOrder rtv = rtvRepository.findById(credit.getPurchaseReturnOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Supplier return order not found"));
            if (!rtv.getSupplierId().equals(po.getSupplierId()) || PurchaseReturnOrder.Status.CANCELLED.name().equals(rtv.getStatus())) {
                throw new BusinessRuleException("Supplier credit note does not belong to an active RTV for this supplier");
            }
            if (credit.isVoided() || !"SUPPLIER_CREDIT_NOTE".equals(credit.getSettlementType())) {
                throw new BusinessRuleException("Selected settlement is not an active SUPPLIER_CREDIT_NOTE");
            }
            if (!credit.getCurrency().equalsIgnoreCase(po.getCurrency())) {
                throw new BusinessRuleException("Credit note currency (" + credit.getCurrency() + ") does not match PO currency (" + po.getCurrency() + ")");
            }
            BigDecimal avail = credit.getRemainingCreditAmount() != null ? credit.getRemainingCreditAmount() : BigDecimal.ZERO;
            if (amount.compareTo(avail) > 0) {
                throw new BusinessRuleException("Requested amount (" + amount + ") exceeds remaining credit note balance (" + avail + ")");
            }
            credit.setRemainingCreditAmount(avail.subtract(amount).setScale(Money.SCALE, Money.ROUNDING));
            rtvSettlementRepository.saveAndFlush(credit);
            saveCreditPayment(po, amount, credit.getId(), reference != null ? reference : rtv.getReference(), paidAt, notes);
            return;
        }

        List<PurchaseReturnSettlement> available = rtvSettlementRepository
                .findAvailableCreditNotesForSupplierForUpdate(po.getSupplierId(), po.getCurrency());
        BigDecimal totalAvail = available.stream()
                .map(c -> c.getRemainingCreditAmount() != null ? c.getRemainingCreditAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (amount.compareTo(totalAvail) > 0) {
            throw new BusinessRuleException("Requested supplier credit note (" + amount + ") exceeds available credit (" + totalAvail + ")");
        }
        BigDecimal rem = amount;
        for (PurchaseReturnSettlement credit : available) {
            if (rem.compareTo(BigDecimal.ZERO) <= 0) break;
            BigDecimal avail = credit.getRemainingCreditAmount();
            BigDecimal take = rem.min(avail).setScale(Money.SCALE, Money.ROUNDING);
            credit.setRemainingCreditAmount(avail.subtract(take).setScale(Money.SCALE, Money.ROUNDING));
            rtvSettlementRepository.saveAndFlush(credit);
            saveCreditPayment(po, take, credit.getId(), reference, paidAt, notes);
            rem = rem.subtract(take).setScale(Money.SCALE, Money.ROUNDING);
        }
    }

    private void saveCreditPayment(
            PurchaseOrder po, BigDecimal amount, UUID rtvSettlementId,
            String reference, Instant paidAt, String notes
    ) {
        PurchaseOrderPayment pop = new PurchaseOrderPayment();
        pop.setPurchaseOrderId(po.getId());
        pop.setAmount(amount);
        pop.setCurrency(po.getCurrency());
        pop.setPaymentMethod("SUPPLIER_CREDIT_NOTE");
        pop.setSourceRtvSettlementId(rtvSettlementId);
        pop.setReference(reference);
        pop.setPaidAt(paidAt);
        pop.setNotes(notes);
        savePayment(po, pop);
    }

    private void assertTotalCoversSettled(UUID poId, BigDecimal newTotal) {
        BigDecimal settled = computeNetSettled(poId);
        if (newTotal.compareTo(settled) < 0) {
            throw new BusinessRuleException(
                    "Cannot reduce PO total (" + newTotal + ") below already paid/credited amount (" + settled + ")"
            );
        }
    }

    /** A walk-in seller is paid at the counter, so nothing is taken into stock before the payment is recorded. */
    private void requireWalkInPaid(PurchaseOrder po) {
        if (!po.isWalkIn()) {
            return;
        }
        BigDecimal total = computeTotalAmount(
                computeBreakdown(po, lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId())),
                extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId()));
        BigDecimal balance = Money.round(total.subtract(computeNetSettled(po.getId())));
        if (balance.signum() > 0) {
            throw new BusinessRuleException("WALK_IN_MUST_PAY_IN_FULL",
                    "Pay the walk-in seller in full before receiving the items. The remaining balance is "
                            + po.getCurrency() + " " + balance.toPlainString() + ".");
        }
    }

    private BigDecimal computeNetSettled(UUID poId) {
        return sumNetSettled(paymentRepository.findByPurchaseOrderIdOrderByPaidAtAsc(poId));
    }

    private void refreshAndSavePaymentStatus(PurchaseOrder po) {
        List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
        List<PurchaseOrderExtraLine> extras = extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
        BigDecimal total = computeTotalAmount(computeBreakdown(po, lines), extras);
        refreshAndSavePaymentStatus(po, !lines.isEmpty() || !extras.isEmpty(), total);
    }

    private void refreshAndSavePaymentStatus(PurchaseOrder po, boolean hasLinesOrExtras, BigDecimal totalAmount) {
        BigDecimal settled = computeNetSettled(po.getId());
        po.setPaymentStatus(PaymentTermsUtils.computePaymentStatus(po.getStatus(), hasLinesOrExtras, totalAmount, settled));
        poRepository.saveAndFlush(po);
    }

    private static BigDecimal computeTotalAmount(
            OrderDiscountCalculator.OrderBreakdown<UUID> breakdown,
            List<PurchaseOrderExtraLine> extras
    ) {
        BigDecimal extraTotal = Money.ZERO;
        for (PurchaseOrderExtraLine ex : extras) {
            extraTotal = extraTotal.add(ex.getQuantity().multiply(ex.getUnitPrice()).setScale(Money.SCALE, Money.ROUNDING));
        }
        return breakdown.netMerchandiseTotal().add(extraTotal).setScale(Money.SCALE, Money.ROUNDING);
    }

    private static BigDecimal sumPaidAmount(List<PurchaseOrderPayment> payments) {
        return payments.stream()
                .filter(p -> !p.isVoided() && !"RTV_OFFSET".equals(p.getPaymentMethod()))
                .map(PurchaseOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
    }

    private static BigDecimal sumDirectPaidAmount(List<PurchaseOrderPayment> payments) {
        return payments.stream()
                .filter(p -> !p.isVoided()
                        && !"RTV_OFFSET".equals(p.getPaymentMethod())
                        && !"SUPPLIER_CREDIT_NOTE".equals(p.getPaymentMethod()))
                .map(PurchaseOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
    }

    private static BigDecimal sumRtvOffset(List<PurchaseOrderPayment> payments) {
        return payments.stream()
                .filter(p -> !p.isVoided() && "RTV_OFFSET".equals(p.getPaymentMethod()))
                .map(PurchaseOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
    }

    private static BigDecimal sumSupplierCreditApplied(List<PurchaseOrderPayment> payments) {
        return payments.stream()
                .filter(p -> !p.isVoided() && "SUPPLIER_CREDIT_NOTE".equals(p.getPaymentMethod()))
                .map(PurchaseOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
    }

    private static BigDecimal sumNetSettled(List<PurchaseOrderPayment> payments) {
        return sumPaidAmount(payments).add(sumRtvOffset(payments)).setScale(Money.SCALE, Money.ROUNDING);
    }

    private BigDecimal convertAmount(BigDecimal amount, String fromCurrency, String toCurrency) {
        if (amount == null) return Money.ZERO;
        if (fromCurrency == null || toCurrency == null || fromCurrency.equalsIgnoreCase(toCurrency)) {
            return amount.setScale(Money.SCALE, Money.ROUNDING);
        }
        return currencyConversionPort.convert(amount, fromCurrency, toCurrency).setScale(Money.SCALE, Money.ROUNDING);
    }

    private PurchaseOrder requirePo(UUID id) {
        return poRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Purchase order not found: " + id));
    }

    private PurchaseOrder requirePoForUpdate(UUID id) {
        return poRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Purchase order not found: " + id));
    }

    private PurchaseOrderView toPurchaseOrderView(PurchaseOrder po) {
        PartnerReadPort.CompanySummary supplier = partnerReadPort.requireCompanySummary(po.getSupplierId());
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();

        List<PurchaseOrderLineItem> lines = lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
        List<PurchaseOrderExtraLine> extras = extraLineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId());
        List<PurchaseOrderPayment> payments = paymentRepository.findByPurchaseOrderIdOrderByPaidAtAsc(po.getId());

        Set<UUID> partIds = new HashSet<>();
        Set<UUID> spIds = new HashSet<>();
        Set<UUID> locIds = new HashSet<>();
        if (po.getDestinationLocationId() != null) locIds.add(po.getDestinationLocationId());
        for (PurchaseOrderLineItem l : lines) {
            partIds.add(l.getPartId());
            spIds.add(l.getSupplierPartId());
            if (l.getDestinationLocationId() != null) locIds.add(l.getDestinationLocationId());
        }

        Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);
        Map<UUID, PartnerReadPort.SupplierPartSummary> spById = partnerReadPort.getSupplierPartSummaries(spIds);
        Map<UUID, StockReadPort.LocationView> locsById = stockReadPort.getLocations(locIds);

        return toPurchaseOrderView(
                po,
                Map.of(supplier.id(), supplier),
                baseCurrency,
                Map.of(po.getId(), lines),
                Map.of(po.getId(), extras),
                Map.of(po.getId(), payments),
                partsById,
                spById,
                locsById,
                loadRtvRefsBySettlementId(payments)
        );
    }

    private PurchaseOrderView toPurchaseOrderView(
            PurchaseOrder po,
            Map<UUID, PartnerReadPort.CompanySummary> suppliersById,
            String baseCurrency,
            Map<UUID, List<PurchaseOrderLineItem>> linesByPo,
            Map<UUID, List<PurchaseOrderExtraLine>> extrasByPo,
            Map<UUID, List<PurchaseOrderPayment>> paymentsByPo,
            Map<UUID, CatalogReadPort.PartSummary> partsById,
            Map<UUID, PartnerReadPort.SupplierPartSummary> spById,
            Map<UUID, StockReadPort.LocationView> locsById,
            Map<UUID, String> rtvRefsBySettleId
    ) {
        PartnerReadPort.CompanySummary supplier = suppliersById.get(po.getSupplierId());
        List<PurchaseOrderLineItem> lines = linesByPo.getOrDefault(po.getId(), List.of());

        String destLocPath = po.getDestinationLocationId() != null && locsById.containsKey(po.getDestinationLocationId())
                ? locsById.get(po.getDestinationLocationId()).pathString()
                : null;

        var breakdown = computeBreakdown(po, lines);
        List<PurchaseOrderLineView> lineViews = new ArrayList<>();

        for (PurchaseOrderLineItem l : lines) {
            CatalogReadPort.PartSummary part = partsById.get(l.getPartId());
            PartnerReadPort.SupplierPartSummary sp = spById.get(l.getSupplierPartId());
            String lineLocPath = l.getDestinationLocationId() != null && locsById.containsKey(l.getDestinationLocationId())
                    ? locsById.get(l.getDestinationLocationId()).pathString()
                    : null;
            var lb = breakdown.linesByKey().get(l.getId());
            BigDecimal lineTotal = lb.lineTotal();
            BigDecimal lineTotalInBase = currencyConversionPort.convert(lineTotal, l.getCurrency(), baseCurrency);
            BigDecimal effInternalCost = l.getPackQuantity().compareTo(BigDecimal.ZERO) > 0
                    ? lb.effectiveUnitPrice().divide(l.getPackQuantity(), 6, RoundingMode.HALF_UP)
                    : lb.effectiveUnitPrice().setScale(6, RoundingMode.HALF_UP);

            lineViews.add(new PurchaseOrderLineView(
                    l.getId(),
                    l.getPurchaseOrderId(),
                    l.getSupplierPartId(),
                    sp != null ? sp.sku() : "",
                    l.getPartId(),
                    part != null ? part.ipn() : "",
                    part != null ? part.name() : "",
                    part != null ? part.unit() : "pcs",
                    l.getQuantity(),
                    l.getReceived(),
                    l.remainingPacks(),
                    l.getPackQuantity(),
                    l.getQuantity().multiply(l.getPackQuantity()),
                    l.getUnitPrice(),
                    lb.discountPercent(),
                    lb.grossLineTotal(),
                    lb.lineDiscountAmount(),
                    lb.netUnitPrice(),
                    lb.effectiveUnitPrice(),
                    effInternalCost,
                    l.getCurrency(),
                    lineTotal,
                    lineTotalInBase,
                    baseCurrency,
                    l.getDestinationLocationId(),
                    lineLocPath,
                    l.getTargetDate(),
                    l.getReference(),
                    l.getNotes()
            ));
        }

        List<PurchaseOrderExtraLineView> extraViews = new ArrayList<>();
        BigDecimal extraLinesTotal = Money.ZERO;
        for (PurchaseOrderExtraLine ex : extrasByPo.getOrDefault(po.getId(), List.of())) {
            BigDecimal exTotal = ex.getQuantity().multiply(ex.getUnitPrice()).setScale(Money.SCALE, Money.ROUNDING);
            extraLinesTotal = extraLinesTotal.add(exTotal);
            extraViews.add(new PurchaseOrderExtraLineView(
                    ex.getId(),
                    ex.getPurchaseOrderId(),
                    ex.getReference(),
                    ex.getDescription(),
                    ex.getQuantity(),
                    ex.getUnitPrice(),
                    ex.getCurrency(),
                    exTotal
            ));
        }

        BigDecimal total = breakdown.netMerchandiseTotal().add(extraLinesTotal).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal totalInBase = baseCurrency != null ? currencyConversionPort.convert(total, po.getCurrency(), baseCurrency) : total;

        List<PurchaseOrderPayment> payments = paymentsByPo.getOrDefault(po.getId(), List.of());
        BigDecimal paidAmount = sumPaidAmount(payments);
        BigDecimal appliedRtvOffset = sumRtvOffset(payments);
        BigDecimal creditApplied = sumSupplierCreditApplied(payments);
        BigDecimal netSettled = paidAmount.add(appliedRtvOffset).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal balanceDue = PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : HtmlDocumentBuilder.scaleMoney(total.subtract(netSettled).max(BigDecimal.ZERO));
        BigDecimal balanceDueInBase = PurchaseOrder.Status.CANCELLED.name().equals(po.getStatus())
                ? Money.ZERO
                : (baseCurrency != null ? currencyConversionPort.convert(balanceDue, po.getCurrency(), baseCurrency) : balanceDue);
        String paymentStatus = PaymentTermsUtils.computePaymentStatus(po.getStatus(), !lines.isEmpty() || !extraViews.isEmpty(), total, netSettled);
        long daysOver = PaymentTermsUtils.daysOverdue(po.getStatus(), balanceDue, po.getDueDate(), businessDates.today());

        List<PurchaseOrderPaymentView> paymentViews = toPaymentViews(payments, rtvRefsBySettleId);

        return new PurchaseOrderView(
                po.getId(),
                po.getReference(),
                po.getDescription(),
                po.getSupplierId(),
                supplier != null ? supplier.name() : "",
                po.getSupplierReference(),
                po.getStatus(),
                po.getCurrency(),
                baseCurrency,
                breakdown.grossSubtotal(),
                breakdown.lineDiscountTotal(),
                breakdown.subtotal(),
                breakdown.discountType().name(),
                breakdown.discountValue(),
                breakdown.orderDiscountAmount(),
                extraLinesTotal,
                breakdown.totalDiscountAmount(),
                total,
                totalInBase,
                paymentStatus,
                po.getPaymentTerms(),
                po.getDueDate(),
                daysOver > 0,
                daysOver,
                paidAmount,
                appliedRtvOffset,
                creditApplied,
                balanceDue,
                balanceDueInBase,
                po.getDestinationLocationId(),
                destLocPath,
                po.getIssueDate(),
                po.getTargetDate(),
                po.getCompleteDate(),
                po.getNotes(),
                lineViews,
                extraViews,
                paymentViews,
                po.getCreatedAt(),
                po.getUpdatedAt(),
                po.getLastDeliveryDate(),
                po.getGuestName(),
                po.getGuestPhone()
        );
    }

    private Map<UUID, String> loadRtvRefsBySettlementId(Collection<PurchaseOrderPayment> payments) {
        if (payments == null || payments.isEmpty()) return Map.of();
        Set<UUID> rtvSettleIds = new HashSet<>();
        for (PurchaseOrderPayment p : payments) {
            if (p.getSourceRtvSettlementId() != null) rtvSettleIds.add(p.getSourceRtvSettlementId());
        }
        Map<UUID, String> rtvRefsBySettleId = new HashMap<>();
        if (!rtvSettleIds.isEmpty()) {
            List<PurchaseReturnSettlement> settles = rtvSettlementRepository.findAllById(rtvSettleIds);
            Set<UUID> rtvIds = new HashSet<>();
            for (PurchaseReturnSettlement s : settles) rtvIds.add(s.getPurchaseReturnOrderId());
            Map<UUID, String> rtvRefs = new HashMap<>();
            for (PurchaseReturnOrder rtv : rtvRepository.findAllById(rtvIds)) {
                rtvRefs.put(rtv.getId(), rtv.getReference());
            }
            for (PurchaseReturnSettlement s : settles) {
                rtvRefsBySettleId.put(s.getId(), rtvRefs.get(s.getPurchaseReturnOrderId()));
            }
        }
        return rtvRefsBySettleId;
    }

    private List<PurchaseOrderPaymentView> toPaymentViews(
            List<PurchaseOrderPayment> payments,
            Map<UUID, String> rtvRefsBySettleId
    ) {
        if (payments.isEmpty()) return List.of();
        Map<UUID, String> refs = rtvRefsBySettleId != null ? rtvRefsBySettleId : Map.of();
        return payments.stream()
                .map(p -> new PurchaseOrderPaymentView(
                        p.getId(),
                        p.getPurchaseOrderId(),
                        p.getAmount(),
                        p.getCurrency(),
                        p.getPaymentMethod(),
                        p.getSourceRtvSettlementId(),
                        p.getSourceRtvSettlementId() != null ? refs.get(p.getSourceRtvSettlementId()) : null,
                        p.getReference(),
                        p.getPaidAt(),
                        p.getNotes(),
                        p.isVoided(),
                        p.getVoidedAt(),
                        p.getVoidReason()
                ))
                .toList();
    }

    /** Cost of one stock unit of the line, after line and order discounts. */
    public static BigDecimal stockUnitCost(PurchaseOrder po, List<PurchaseOrderLineItem> orderLines, PurchaseOrderLineItem line) {
        return stockUnitCost(computeBreakdown(po, orderLines), line);
    }

    private static BigDecimal stockUnitCost(OrderDiscountCalculator.OrderBreakdown<UUID> breakdown, PurchaseOrderLineItem line) {
        BigDecimal packPrice = breakdown.linesByKey().get(line.getId()).effectiveUnitPrice();
        return line.getPackQuantity().signum() > 0
                ? packPrice.divide(line.getPackQuantity(), 6, RoundingMode.HALF_UP)
                : packPrice.setScale(6, RoundingMode.HALF_UP);
    }

    private static OrderDiscountCalculator.OrderBreakdown<UUID> computeBreakdown(
            PurchaseOrder po,
            List<PurchaseOrderLineItem> lines
    ) {
        return OrderDiscountCalculator.compute(
                toLineInputs(lines),
                po.getDiscountType(),
                po.getDiscountValue()
        );
    }

    private static List<OrderDiscountCalculator.LineInput<UUID>> toLineInputs(List<PurchaseOrderLineItem> lines) {
        return lines.stream()
                .map(l -> new OrderDiscountCalculator.LineInput<>(
                        l.getId(),
                        l.getQuantity(),
                        l.getUnitPrice(),
                        l.getDiscountPercent(),
                        l.getOrderDiscountPerUnit(),
                        l.getOrderDiscountUnits()
                ))
                .toList();
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
