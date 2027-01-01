package com.ims.fulfillment.application;

import com.ims.accounting.spi.MoneyAccountPort;
import com.ims.accounting.spi.SalesPostingPort;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditContext;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.FulfillmentAuditEntry;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.CustomerReceiptSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.ReceiptAllocationSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.SalesOrderSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.SoLineSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.SoPaymentSnapshot;
import com.ims.common.audit.snapshot.FulfillmentSnapshots.SoShipmentSnapshot;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.common.time.BusinessDateService;
import com.ims.config.security.TenantUserPrincipal;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.fulfillment.domain.model.CustomerPaymentReceipt;
import com.ims.fulfillment.domain.model.CustomerReceiptRefund;
import com.ims.fulfillment.domain.model.ReturnOrder;
import com.ims.fulfillment.domain.model.ReturnOrderSettlement;
import com.ims.fulfillment.domain.model.SalesOrder;
import com.ims.fulfillment.domain.model.SalesOrderAllocation;
import com.ims.fulfillment.domain.model.SalesOrderLineItem;
import com.ims.fulfillment.domain.model.SalesOrderPayment;
import com.ims.fulfillment.domain.model.SalesOrderShipment;
import com.ims.fulfillment.infrastructure.persistence.CustomerPaymentReceiptRepository;
import com.ims.fulfillment.infrastructure.persistence.CustomerReceiptRefundRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderSettlementRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderAllocationRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderPaymentRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderShipmentRepository;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.ExchangeRateUpdatedEvent;
import com.ims.partner.spi.CustomerProvisioningPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.shared.HtmlDocumentBuilder;
import com.ims.shared.Money;
import com.ims.shared.OrderDiscountCalculator;
import com.ims.shared.PaymentTermsUtils;
import com.ims.shared.WalkInGuest;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.CreditLimitExceededException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.spi.StockOperationsPort;
import com.ims.stock.spi.StockReadPort;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.context.event.EventListener;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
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
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiresFeature(Feature.SALES)
public class SalesOrderService {

    private static final Set<String> DIRECT_PAYMENT_METHODS = Set.of(
            "CASH", "CARD", "BANK_TRANSFER", "CHECK", "OTHER"
    );
    private static final String CREDIT_NOTE = "CREDIT_NOTE";
    private static final Set<String> ISSUED_STATUSES = Set.of("IN_PROGRESS", "SHIPPED");
    private static final Set<String> ALL_PAYMENT_METHODS = Set.of(
            "CASH", "CARD", "BANK_TRANSFER", "CHECK", "STORE_CREDIT", "CUSTOMER_ADVANCE", "AUTO_CREDIT", "OTHER"
    );

    public record SalesOrderAllocationView(
            UUID id,
            UUID lineItemId,
            UUID shipmentId,
            UUID stockItemId,
            String serialNumber,
            String batchCode,
            BigDecimal quantity,
            boolean shipped
    ) {}

    public record SalesOrderLineView(
            UUID id,
            UUID salesOrderId,
            UUID partId,
            String partIpn,
            String partName,
            String partUnit,
            BigDecimal quantity,
            BigDecimal shipped,
            BigDecimal allocated,
            BigDecimal salePrice,
            String salePriceCurrency,
            BigDecimal discountPercent,
            BigDecimal grossLineTotal,
            BigDecimal lineDiscountAmount,
            BigDecimal netSalePrice,
            BigDecimal lineTotal,
            BigDecimal effectiveUnitPrice,
            String reference,
            List<SalesOrderAllocationView> allocations,
            String itemType
    ) {}

    public record SalesOrderShipmentView(
            UUID id,
            UUID salesOrderId,
            String reference,
            String trackingNumber,
            String invoiceNumber,
            String carrier,
            LocalDate shipmentDate,
            LocalDate deliveryDate,
            String notes,
            boolean shipped
    ) {}

    public record SalesOrderPaymentView(
            UUID id,
            UUID salesOrderId,
            BigDecimal amount,
            String currency,
            String paymentMethod,
            UUID customerReceiptId,
            String receiptNumber,
            UUID sourceRmaSettlementId,
            String sourceRmaReference,
            String reference,
            Instant paidAt,
            String notes,
            boolean voided,
            Instant voidedAt,
            String voidReason
    ) {}

    public record SalesOrderView(
            UUID id,
            String reference,
            UUID customerId,
            String customerName,
            String customerReference,
            String description,
            String status,
            String currency,
            String tenantBaseCurrency,
            BigDecimal grossSubtotal,
            BigDecimal lineDiscountTotal,
            BigDecimal subtotal,
            String discountType,
            BigDecimal discountValue,
            BigDecimal orderDiscountAmount,
            BigDecimal totalDiscountAmount,
            BigDecimal totalAmount,
            BigDecimal totalAmountInBase,
            String paymentStatus,
            String paymentTerms,
            LocalDate dueDate,
            boolean overdue,
            long daysOverdue,
            BigDecimal paidAmount,
            BigDecimal appliedRmaOffsetAmount,
            BigDecimal creditsAppliedAmount,
            BigDecimal balanceDue,
            BigDecimal balanceDueInBase,
            LocalDate orderDate,
            LocalDate targetDate,
            LocalDate shipmentDate,
            String notes,
            List<SalesOrderLineView> lines,
            List<SalesOrderShipmentView> shipments,
            List<SalesOrderPaymentView> payments,
            Instant createdAt,
            Instant updatedAt,
            LocalDate lastDeliveryDate,
            CreditApprovalView creditApproval,
            String guestName,
            String guestPhone,
            String salespersonName
    ) {
        /** The name for documents and lists: the walk-in guest, or the registered customer. */
        public String billedTo() {
            return guestName != null ? guestName : customerName;
        }
    }

    /** The order may exceed the customer's credit limit while its unpaid balance is not above {@code amount}. */
    public record CreditApprovalView(BigDecimal amount, String approvedByName, Instant approvedAt, String reason) {}

    public record ReceiptAllocationView(
            UUID salesOrderPaymentId,
            UUID salesOrderId,
            String salesOrderReference,
            BigDecimal amount,
            boolean voided
    ) {}

    public record CustomerPaymentReceiptView(
            UUID id,
            String receiptNumber,
            UUID customerId,
            String customerName,
            BigDecimal amount,
            BigDecimal unappliedAmount,
            String currency,
            String paymentMethod,
            String reference,
            Instant receivedAt,
            String notes,
            boolean voided,
            Instant voidedAt,
            String voidReason,
            List<ReceiptAllocationView> allocations,
            UUID creditNoteOrderId,
            List<ReceiptRefundView> refunds
    ) {}

    public record ReceiptRefundView(UUID id, BigDecimal amount, String paymentMethod, String reference, Instant refundedAt,
                                    UUID moneyAccountId, boolean voided, String voidReason) {}

    public record AvailableCustomerCreditItem(
            String sourceType,
            UUID sourceId,
            String reference,
            String currency,
            BigDecimal remainingAmount,
            BigDecimal remainingAmountInCustomerCurrency,
            Instant issuedAt
    ) {}

    public record CustomerFinancialSummaryView(
            UUID customerId,
            String customerName,
            String defaultCurrency,
            String tenantBaseCurrency,
            String defaultPaymentTerms,
            BigDecimal creditLimit,
            boolean creditHold,
            String creditHoldReason,
            BigDecimal openReceivableInCustomerCurrency,
            BigDecimal overdueReceivableInCustomerCurrency,
            BigDecimal openReceivableInBase,
            BigDecimal overdueReceivableInBase,
            BigDecimal availableStoreCreditInCustomerCurrency,
            BigDecimal unappliedReceiptAdvanceInCustomerCurrency,
            BigDecimal totalAvailableCreditInCustomerCurrency,
            BigDecimal netExposureInCustomerCurrency,
            BigDecimal remainingCreditHeadroom,
            boolean creditLimitExceeded,
            long openOrderCount,
            long overdueOrderCount,
            BigDecimal currentBucket,
            BigDecimal days1To30Bucket,
            BigDecimal days31To60Bucket,
            BigDecimal days61PlusBucket,
            List<AvailableCustomerCreditItem> availableCredits,
            CreditPosition creditPosition
    ) {}

    /**
     * The figures used by the credit limit check, in the customer currency. Drafts do not use credit, so
     * {@code issuedReceivable} can be lower than the open receivable. {@code availableCredit} is null without a limit
     * and negative when the customer is already above it.
     */
    public record CreditPosition(BigDecimal issuedReceivable, BigDecimal creditUsed, BigDecimal availableCredit) {
        static CreditPosition of(BigDecimal issuedReceivable, BigDecimal customerCredit, BigDecimal creditLimit) {
            BigDecimal used = issuedReceivable.subtract(customerCredit);
            return new CreditPosition(issuedReceivable, used.max(Money.ZERO),
                    creditLimit != null ? Money.round(creditLimit.subtract(used)) : null);
        }
    }

    public record CustomerReceivableAgingRow(
            UUID customerId,
            String customerName,
            String customerCode,
            String defaultCurrency,
            BigDecimal openReceivableInBase,
            BigDecimal currentInBase,
            BigDecimal days1To30InBase,
            BigDecimal days31To60InBase,
            BigDecimal days61PlusInBase,
            BigDecimal availableCreditInBase,
            BigDecimal netExposureInBase,
            BigDecimal creditLimitInBase,
            boolean creditHold,
            boolean creditLimitExceeded,
            long openOrderCount,
            long overdueOrderCount,
            boolean walkIn
    ) {}

    public record ReceivablesOverviewResponse(
            String tenantBaseCurrency,
            BigDecimal totalOpenReceivableInBase,
            BigDecimal totalCurrentInBase,
            BigDecimal totalDays1To30InBase,
            BigDecimal totalDays31To60InBase,
            BigDecimal totalDays61PlusInBase,
            BigDecimal totalAvailableCreditInBase,
            long customersWithBalanceCount,
            long overdueCustomerCount,
            List<CustomerReceivableAgingRow> rows
    ) {}

    public record StatementInvoiceLine(
            UUID salesOrderId,
            String reference,
            LocalDate orderDate,
            LocalDate dueDate,
            long daysOverdue,
            String paymentTerms,
            String paymentStatus,
            BigDecimal totalAmount,
            BigDecimal paidOrCreditedAmount,
            BigDecimal balanceDue
    ) {}

    public record CustomerStatementView(
            UUID customerId,
            String customerName,
            String customerCode,
            String currency,
            LocalDate asOfDate,
            BigDecimal totalInvoicedOpen,
            BigDecimal totalPaidOnOpen,
            BigDecimal totalOpenReceivable,
            BigDecimal currentBucket,
            BigDecimal days1To30Bucket,
            BigDecimal days31To60Bucket,
            BigDecimal days61PlusBucket,
            BigDecimal availableStoreCredit,
            BigDecimal unappliedAdvances,
            BigDecimal totalAvailableCredit,
            BigDecimal netBalancePayable,
            List<StatementInvoiceLine> openInvoices,
            List<AvailableCustomerCreditItem> availableCredits
    ) {}

    /**
     * Contains either a registered customer or the details of a walk-in guest. {@code saveAsCustomer} creates a
     * customer from those details, and the order is then an ordinary order.
     */
    public record CreateSalesOrderCommand(
            UUID customerId,
            @Size(max = 128) String customerReference,
            @Size(max = 500) String description,
            @Size(min = 3, max = 3) String currency,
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
            boolean saveAsCustomer
    ) {
        public CreateSalesOrderCommand(
                UUID customerId, String customerReference, String description, String currency, LocalDate targetDate,
                String notes, String discountType, BigDecimal discountValue, String paymentTerms, LocalDate dueDate
        ) {
            this(customerId, customerReference, description, currency, targetDate, notes, discountType, discountValue,
                    paymentTerms, dueDate, null, null, false);
        }
    }

    public record UpdateSalesOrderPaymentTermsCommand(
            @Size(max = 24) String paymentTerms,
            LocalDate dueDate
    ) {}

    /** {@code amount} is the highest unpaid balance to allow. It defaults to the current balance of the order. */
    public record ApproveCreditCommand(
            @NotBlank(message = "A reason is required to approve credit above the limit")
            @Size(max = 500)
            String reason,
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount
    ) {}

    /**
     * A checkout takes the payments after the goods have moved, so it checks the credit limit once at the end.
     * Its transaction reverses every step when the check fails.
     */
    public enum CreditLimitCheck { NOW, BY_CALLER }

    public record AddSalesOrderLineCommand(
            @NotNull(message = "partId is required") UUID partId,
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal quantity,
            @PositiveOrZero(message = "salePrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal salePrice,
            @Size(min = 3, max = 3) String salePriceCurrency,
            @PositiveOrZero(message = "discountPercent must be >= 0")
            @DecimalMax(value = "100", message = "discountPercent must be <= 100")
            @Digits(integer = 3, fraction = 4)
            BigDecimal discountPercent,
            @Size(max = 128) String reference,
            String notes
    ) {}

    public record UpdateSalesOrderLineCommand(
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal quantity,
            @PositiveOrZero(message = "salePrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal salePrice,
            @PositiveOrZero(message = "discountPercent must be >= 0")
            @DecimalMax(value = "100", message = "discountPercent must be <= 100")
            @Digits(integer = 3, fraction = 4)
            BigDecimal discountPercent,
            String notes
    ) {}

    public record UpdateSalesOrderDiscountCommand(
            @Size(max = 16) String discountType,
            @PositiveOrZero(message = "discountValue must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal discountValue
    ) {}

    public record CreateShipmentCommand(
            @Size(max = 64) String reference,
            @Size(max = 128) String trackingNumber,
            @Size(max = 128) String carrier,
            String notes
    ) {}

    public record AllocateSalesStockCommand(
            @NotNull(message = "lineItemId is required") UUID lineItemId,
            UUID shipmentId,
            @NotNull(message = "stockItemId is required") UUID stockItemId,
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal quantity
    ) {}

    public record CompleteShipmentCommand(
            @Size(max = 128) String trackingNumber,
            @Size(max = 128) String invoiceNumber,
            LocalDate shipmentDate
    ) {}

    public record UndoServiceDeliveryCommand(
            @NotBlank(message = "A reason is required to undo service delivery")
            @Size(max = 500)
            String reason
    ) {}

    public record RecordSalesOrderPaymentCommand(
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount,
            @Size(max = 32) String paymentMethod,
            UUID sourceRmaSettlementId,
            UUID sourceReceiptId,
            @Size(max = 128) String reference,
            Instant paidAt,
            @Size(max = 500) String notes,
            UUID moneyAccountId
    ) {}

    /**
     * @param moneyAccountId the account the money went back through, when a check was returned or the money was paid
     *                       back; blank when the payment was entered by mistake
     */
    public record VoidPaymentCommand(
            @Size(max = 250) String reason,
            UUID moneyAccountId
    ) {}

    /**
     * A price reduction on delivered goods or services. Any part above the balance due becomes customer credit, or is
     * paid back at once when refundMethod is given.
     */
    public record IssueCreditNoteCommand(
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount,
            @NotBlank(message = "reason is required") @Size(max = 500) String reason,
            Instant issuedAt,
            @Size(max = 32) String refundMethod,
            UUID moneyAccountId
    ) {}

    public record RefundReceiptCommand(
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount,
            @NotBlank(message = "paymentMethod is required") @Size(max = 32) String paymentMethod,
            @Size(max = 128) String reference,
            Instant refundedAt,
            @Size(max = 500) String notes,
            UUID moneyAccountId
    ) {}

    public record ReceiptInvoiceAllocationInput(
            @NotNull(message = "salesOrderId is required") UUID salesOrderId,
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount
    ) {}

    public record CreateCustomerPaymentReceiptCommand(
            @NotNull(message = "customerId is required") UUID customerId,
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount,
            @Size(min = 3, max = 3) String currency,
            @NotBlank(message = "paymentMethod is required") @Size(max = 32) String paymentMethod,
            @Size(max = 128) String reference,
            Instant receivedAt,
            @Size(max = 500) String notes,
            List<@NotNull(message = "allocation must not be null") @Valid ReceiptInvoiceAllocationInput> allocations,
            UUID moneyAccountId
    ) {}

    private final SalesOrderRepository salesOrderRepository;
    private final SalesOrderLineItemRepository lineItemRepository;
    private final SalesOrderShipmentRepository shipmentRepository;
    private final SalesOrderAllocationRepository allocationRepository;
    private final SalesOrderPaymentRepository paymentRepository;
    private final CustomerPaymentReceiptRepository receiptRepository;
    private final CustomerReceiptRefundRepository refundRepository;
    private final ReturnOrderSettlementRepository rmaSettlementRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final ReturnOrderLineItemRepository returnLineRepository;
    private final PartnerReadPort partnerReadPort;
    private final CustomerProvisioningPort customerProvisioningPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final CatalogReadPort catalogReadPort;
    private final StockReadPort stockReadPort;
    private final StockOperationsPort stockOperationsPort;
    private final ReferenceSequenceService sequenceService;
    private final AuditRecorder auditRecorder;
    private final BusinessDateService businessDates;
    private final OutboxWriter outboxWriter;
    private final MoneyAccountPort moneyAccounts;
    private final SalesPostingPort ledger;
    private final EntitlementFacade entitlementFacade;

    public SalesOrderService(
            SalesOrderRepository salesOrderRepository,
            SalesOrderLineItemRepository lineItemRepository,
            SalesOrderShipmentRepository shipmentRepository,
            SalesOrderAllocationRepository allocationRepository,
            SalesOrderPaymentRepository paymentRepository,
            CustomerPaymentReceiptRepository receiptRepository,
            CustomerReceiptRefundRepository refundRepository,
            ReturnOrderSettlementRepository rmaSettlementRepository,
            ReturnOrderRepository returnOrderRepository,
            ReturnOrderLineItemRepository returnLineRepository,
            PartnerReadPort partnerReadPort,
            CustomerProvisioningPort customerProvisioningPort,
            CurrencyConversionPort currencyConversionPort,
            CatalogReadPort catalogReadPort,
            StockReadPort stockReadPort,
            StockOperationsPort stockOperationsPort,
            ReferenceSequenceService sequenceService,
            AuditRecorder auditRecorder,
            BusinessDateService businessDates,
            OutboxWriter outboxWriter,
            MoneyAccountPort moneyAccounts,
            SalesPostingPort ledger,
            EntitlementFacade entitlementFacade
    ) {
        this.salesOrderRepository = salesOrderRepository;
        this.lineItemRepository = lineItemRepository;
        this.shipmentRepository = shipmentRepository;
        this.allocationRepository = allocationRepository;
        this.paymentRepository = paymentRepository;
        this.receiptRepository = receiptRepository;
        this.refundRepository = refundRepository;
        this.rmaSettlementRepository = rmaSettlementRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.returnLineRepository = returnLineRepository;
        this.partnerReadPort = partnerReadPort;
        this.customerProvisioningPort = customerProvisioningPort;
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
        this.entitlementFacade = entitlementFacade;
    }

    @Transactional(readOnly = true)
    public Page<SalesOrderView> searchSalesOrders(
            String q,
            String status,
            UUID customerId,
            String paymentStatus,
            Boolean overdue,
            Pageable pageable
    ) {
        LocalDate today = businessDates.today();
        Specification<SalesOrder> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (q != null && !q.isBlank()) {
                String pattern = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("reference")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("description"), "")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("customerReference"), "")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("guestName"), "")), pattern),
                        cb.like(cb.coalesce(root.get("guestPhone"), ""), pattern)
                ));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status.trim().toUpperCase(Locale.ROOT)));
            }
            if (customerId != null) {
                predicates.add(cb.equal(root.get("customerId"), customerId));
            }
            if (paymentStatus != null && !paymentStatus.isBlank()) {
                predicates.add(cb.equal(root.get("paymentStatus"), paymentStatus.trim().toUpperCase(Locale.ROOT)));
            }
            if (overdue != null) {
                Subquery<Long> hasLinesSub = query.subquery(Long.class);
                Root<SalesOrderLineItem> lineRoot = hasLinesSub.from(SalesOrderLineItem.class);
                hasLinesSub.select(cb.literal(1L))
                        .where(cb.equal(lineRoot.get("salesOrderId"), root.get("id")));
                Predicate isOverduePred = cb.and(
                        cb.notEqual(root.get("status"), "CANCELLED"),
                        cb.notEqual(root.get("paymentStatus"), "PAID"),
                        cb.isNotNull(root.get("dueDate")),
                        cb.lessThan(root.get("dueDate"), today),
                        cb.exists(hasLinesSub)
                );
                predicates.add(overdue ? isOverduePred : cb.not(isOverduePred));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        Page<SalesOrder> page = salesOrderRepository.findAll(spec, pageable);
        List<SalesOrder> content = page.getContent();
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        if (content.isEmpty()) {
            return page.map(so -> toView(so, false, Map.of(), Map.of(), Map.of(), baseCurrency, today));
        }
        Set<UUID> customerIds = new HashSet<>();
        Set<UUID> soIds = new HashSet<>();
        for (SalesOrder so : content) {
            soIds.add(so.getId());
            if (so.getCustomerId() != null) customerIds.add(so.getCustomerId());
        }
        Map<UUID, List<SalesOrderLineItem>> linesBySo = new HashMap<>();
        for (SalesOrderLineItem l : lineItemRepository.findBySalesOrderIdInOrderByCreatedAtAsc(soIds)) {
            linesBySo.computeIfAbsent(l.getSalesOrderId(), k -> new ArrayList<>()).add(l);
        }
        Map<UUID, List<SalesOrderPayment>> paymentsBySo = new HashMap<>();
        for (SalesOrderPayment p : paymentRepository.findBySalesOrderIdInOrderByPaidAtAsc(soIds)) {
            paymentsBySo.computeIfAbsent(p.getSalesOrderId(), k -> new ArrayList<>()).add(p);
        }
        Map<UUID, PartnerReadPort.CompanySummary> customersById = partnerReadPort.getCompanySummaries(customerIds);
        return page.map(so -> toView(so, false, customersById, linesBySo, paymentsBySo, baseCurrency, today));
    }

    @Transactional(readOnly = true)
    public SalesOrderView getSalesOrder(UUID id) {
        return toView(requireSalesOrder(id), true);
    }

    @Transactional
    public SalesOrderView createSalesOrder(CreateSalesOrderCommand cmd) {
        WalkInGuest guest = WalkInGuest.fromRequest(
                cmd.customerId(), cmd.guestName(), cmd.guestPhone(), cmd.saveAsCustomer(), "customer");
        if (guest == null) {
            PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(cmd.customerId());
            if (customer.walkIn()) {
                throw new ValidationException("Enter the name of the walk-in guest instead of selecting the shared record.");
            }
            return createOrder(customer, null, cmd);
        }
        entitlementFacade.requireFeature(Feature.WALK_IN);
        if (cmd.saveAsCustomer()) {
            UUID customerId = customerProvisioningPort.createCustomer(guest.name(), guest.phone());
            return createOrder(partnerReadPort.requireCompanySummary(customerId), null, cmd);
        }
        return createWalkInOrder(guest, cmd);
    }

    /**
     * Creates an order on the shared walk-in record. The switch is not checked here, so that a visit or a return that
     * is already open can be completed after the switch is turned off.
     */
    @Transactional
    public SalesOrderView createWalkInOrder(WalkInGuest guest, CreateSalesOrderCommand cmd) {
        return createOrder(partnerReadPort.requireCompanySummary(customerProvisioningPort.ensureWalkInCustomer()), guest, cmd);
    }

    /** Empty for background jobs and for support sessions, which are not staff of the shop. */
    private static String currentUserName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof TenantUserPrincipal user && !user.isSupportSession()
                ? user.fullName() : null;
    }

    private SalesOrderView createOrder(PartnerReadPort.CompanySummary customer, WalkInGuest guest, CreateSalesOrderCommand cmd) {
        if (!customer.customer()) {
            throw new BusinessRuleException("Company is not marked as a customer");
        }
        if (customer.creditHold()) {
            throw new BusinessRuleException("Customer is on Credit Hold"
                    + (customer.creditHoldReason() != null && !customer.creditHoldReason().isBlank()
                    ? ": " + customer.creditHoldReason() : ""));
        }
        OrderDiscountCalculator.NormalizedHeaderDiscount headerDiscount =
                OrderDiscountCalculator.normalizeHeaderDiscount(cmd.discountType(), cmd.discountValue());

        LocalDate orderDate = businessDates.today();
        PaymentTermsUtils.ResolvedTerms resolvedTerms = PaymentTermsUtils.resolveTermsAndDueDate(
                guest != null ? PaymentTermsUtils.PaymentTerms.DUE_ON_RECEIPT.name() : cmd.paymentTerms(),
                guest != null ? null : cmd.dueDate(),
                customer.defaultPaymentTerms(),
                orderDate,
                null
        );

        String currency = currencyConversionPort.requireTenantBaseCurrency(cmd.currency());

        SalesOrder so = new SalesOrder();
        so.setReference(sequenceService.nextReference("SO"));
        so.setCustomerId(customer.id());
        if (guest != null) {
            so.setGuest(guest);
        }
        so.setCustomerReference(cmd.customerReference());
        so.setDescription(cmd.description());
        so.setStatus("PENDING");
        so.setCurrency(currency);
        so.setDiscountType(headerDiscount.type().name());
        so.setDiscountValue(headerDiscount.value());
        so.setOrderDate(orderDate);
        so.setTargetDate(cmd.targetDate());
        so.setPaymentStatus("UNPAID");
        so.applyTerms(resolvedTerms);
        so.setNotes(cmd.notes());
        so.setSalespersonName(currentUserName());
        SalesOrder saved = salesOrderRepository.saveAndFlush(so);
        SalesOrderView createdView = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.createSo(toSoSnapshot(createdView)));
        outboxWriter.enqueue("sales_order.created", "SalesOrder", saved.getId(), Map.of("reference", saved.getReference()));
        return createdView;
    }

    @Transactional
    public SalesOrderView updatePaymentTerms(UUID salesOrderId, UpdateSalesOrderPaymentTermsCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if ("CANCELLED".equals(so.getStatus())) {
            throw new ConflictException("Cannot update payment terms on a cancelled sales order");
        }
        if (so.isWalkIn()) {
            throw new BusinessRuleException("WALK_IN_TERMS", "A walk-in order is always due on receipt.");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        LocalDate anchor = so.getOrderDate() != null ? so.getOrderDate() : businessDates.today();
        PaymentTermsUtils.ResolvedTerms resolved = PaymentTermsUtils.resolveTermsAndDueDate(
                cmd.paymentTerms(),
                cmd.dueDate(),
                null,
                anchor,
                so.getLastDeliveryDate()
        );
        so.applyTerms(resolved);
        SalesOrder saved = salesOrderRepository.saveAndFlush(so);
        SalesOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.editSo(before, toSoSnapshot(view)));
        return view;
    }

    @Transactional
    public SalesOrderView addLineItem(UUID salesOrderId, AddSalesOrderLineCommand cmd) {
        return addLine(salesOrderId, cmd, true);
    }

    /** Adds a service performed at an appointment. It is billable even if it was taken off sale after booking. */
    @Transactional
    public SalesOrderView addBookedServiceLine(UUID salesOrderId, AddSalesOrderLineCommand cmd) {
        return addLine(salesOrderId, cmd, false);
    }

    private SalesOrderView addLine(UUID salesOrderId, AddSalesOrderLineCommand cmd, boolean requireSalable) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"PENDING".equals(so.getStatus()) && !"IN_PROGRESS".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot add lines to order in status " + so.getStatus());
        }
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("quantity must be > 0");
        }
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(cmd.partId());
        if (requireSalable && !part.salable()) {
            throw new BusinessRuleException("Part is not marked as salable");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        saveDiscountSharesIfMoved(so);
        BigDecimal oldTotal = currentTotal(so);
        BigDecimal discountPct = OrderDiscountCalculator.normalizeDiscountPercent(cmd.discountPercent());
        SalesOrderLineItem line = new SalesOrderLineItem();
        line.setSalesOrderId(so.getId());
        line.setPartId(part.id());
        line.setQuantity(cmd.quantity());
        String lineCurrency = currencyConversionPort.requireTenantBaseCurrency(cmd.salePriceCurrency());
        line.setSalePrice(cmd.salePrice());
        line.setSalePriceCurrency(lineCurrency);
        line.setDiscountPercent(discountPct);
        line.setReference(cmd.reference());
        line.setNotes(cmd.notes());
        lineItemRepository.saveAndFlush(line);
        refreshAndSavePaymentStatus(so);
        checkCreditLimitIfIncreased(so, oldTotal);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.editSo(before, toSoSnapshot(view)));
        return view;
    }

    @Transactional
    public SalesOrderView updateLineItem(UUID salesOrderId, UUID lineId, UpdateSalesOrderLineCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"PENDING".equals(so.getStatus()) && !"IN_PROGRESS".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot update lines on order in status " + so.getStatus());
        }
        SalesOrderLineItem line = lineItemRepository.findById(lineId)
                .filter(l -> l.getSalesOrderId().equals(so.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Sales order line not found: " + lineId));
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("quantity must be > 0");
        }
        BigDecimal allocated = allocationRepository.findByLineItemIdOrderByCreatedAtAsc(line.getId()).stream()
                .filter(a -> !a.isShipped())
                .map(SalesOrderAllocation::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal minAllowed = line.getShipped().add(allocated);
        if (cmd.quantity().compareTo(minAllowed) < 0) {
            throw new BusinessRuleException(
                    "Cannot reduce quantity below already allocated/shipped amount (" + minAllowed + ")"
            );
        }
        SalesOrderSnapshot beforeLineEdit = toSoSnapshot(toView(so, true));
        saveDiscountSharesIfMoved(so);
        BigDecimal oldTotal = currentTotal(so);
        if (line.getShipped().signum() > 0) {
            assertShippedLineValueUnchanged(line, cmd);
        } else {
            line.setDiscountPercent(OrderDiscountCalculator.normalizeDiscountPercent(cmd.discountPercent()));
        }
        // A line shipped without a price may still have the missing price entered.
        if (line.getShipped().signum() == 0 || line.getSalePrice() == null) {
            line.setSalePrice(cmd.salePrice());
        }
        line.setQuantity(cmd.quantity());
        if (cmd.notes() != null) {
            line.setNotes(cmd.notes());
        }
        lineItemRepository.saveAndFlush(line);

        List<SalesOrderLineItem> allLines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        var breakdown = computeBreakdown(so, allLines);
        OrderDiscountCalculator.validateFixedDiscountWithinSubtotal(
                breakdown.discountType(),
                breakdown.discountValue(),
                breakdown.subtotal(),
                !allLines.isEmpty()
        );
        BigDecimal newTotal = breakdown.netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        assertTotalCoversSettled(so.getId(), newTotal);
        refreshAndSavePaymentStatus(so, allLines, newTotal);
        checkCreditLimitIfIncreased(so, oldTotal);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.editSo(beforeLineEdit, toSoSnapshot(view)));
        return view;
    }

    @Transactional
    public SalesOrderView updateOrderDiscount(UUID salesOrderId, UpdateSalesOrderDiscountCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"PENDING".equals(so.getStatus()) && !"IN_PROGRESS".equals(so.getStatus())) {
            throw new ConflictException("Cannot update discount on order in status " + so.getStatus());
        }
        List<SalesOrderLineItem> allLines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        boolean anyShipped = allLines.stream().anyMatch(l -> l.getShipped().compareTo(BigDecimal.ZERO) > 0);
        if (anyShipped) {
            throw new ConflictException("Cannot change order discount after items have been shipped");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        BigDecimal oldTotal = currentTotal(so);
        allLines.forEach(l -> l.setOrderDiscountShare(null));

        OrderDiscountCalculator.NormalizedHeaderDiscount header =
                OrderDiscountCalculator.normalizeHeaderDiscount(cmd.discountType(), cmd.discountValue());
        var breakdown = OrderDiscountCalculator.compute(
                toLineInputs(so, allLines),
                header.type().name(),
                header.value()
        );
        OrderDiscountCalculator.validateFixedDiscountWithinSubtotal(
                header.type(),
                header.value(),
                breakdown.subtotal(),
                !allLines.isEmpty()
        );
        BigDecimal newTotal = breakdown.netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        assertTotalCoversSettled(so.getId(), newTotal);

        so.setDiscountType(header.type().name());
        so.setDiscountValue(header.value());
        refreshAndSavePaymentStatus(so, allLines, newTotal);
        checkCreditLimitIfIncreased(so, oldTotal);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.editSo(before, toSoSnapshot(view)));
        return view;
    }

    @Transactional
    public SalesOrderView deleteLineItem(UUID salesOrderId, UUID lineId) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"PENDING".equals(so.getStatus()) && !"IN_PROGRESS".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot delete lines from order in status " + so.getStatus());
        }
        SalesOrderLineItem line = lineItemRepository.findById(lineId)
                .filter(l -> l.getSalesOrderId().equals(so.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Sales order line not found: " + lineId));
        if (line.getShipped().compareTo(BigDecimal.ZERO) > 0) {
            throw new BusinessRuleException("Cannot delete a line that already has shipped items");
        }
        boolean hasAllocations = allocationRepository.findByLineItemIdOrderByCreatedAtAsc(line.getId()).stream()
                .anyMatch(a -> !a.isShipped());
        if (hasAllocations) {
            throw new BusinessRuleException("Cannot delete a line with allocated stock; deallocate stock first");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        saveDiscountSharesIfMoved(so);
        List<SalesOrderLineItem> remainingLines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId()).stream()
                .filter(l -> !l.getId().equals(line.getId()))
                .toList();
        BigDecimal newTotal = computeBreakdown(so, remainingLines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        assertTotalCoversSettled(so.getId(), newTotal);

        lineItemRepository.delete(line);
        lineItemRepository.flush();
        refreshAndSavePaymentStatus(so, remainingLines, newTotal);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.editSo(before, toSoSnapshot(view)));
        return view;
    }

    @Transactional
    public SalesOrderView deallocateAllocation(UUID salesOrderId, UUID allocationId) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"PENDING".equals(so.getStatus()) && !"IN_PROGRESS".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot deallocate stock on order in status " + so.getStatus());
        }
        SalesOrderAllocation alloc = allocationRepository.findById(allocationId)
                .orElseThrow(() -> new ResourceNotFoundException("Allocation not found: " + allocationId));
        SalesOrderLineItem line = lineItemRepository.findById(alloc.getLineItemId())
                .filter(l -> l.getSalesOrderId().equals(so.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Allocation does not belong to sales order " + so.getReference()));
        if (alloc.isShipped()) {
            throw new BusinessRuleException("Cannot deallocate an already shipped allocation");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        stockOperationsPort.adjustAllocatedToSalesDelta(line.getPartId(), alloc.getQuantity().negate());
        allocationRepository.delete(alloc);
        allocationRepository.flush();
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.DEALLOCATE_STOCK, before, toSoSnapshot(view), null, null,
                Map.of("stockItemId", alloc.getStockItemId().toString(), "quantity", alloc.getQuantity())
        ));
        return view;
    }

    @Transactional
    public SalesOrderView issueSalesOrder(UUID salesOrderId) {
        return issueSalesOrder(salesOrderId, CreditLimitCheck.NOW);
    }

    @Transactional
    public SalesOrderView issueSalesOrder(UUID salesOrderId, CreditLimitCheck creditLimitCheck) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"PENDING".equals(so.getStatus())) {
            throw new BusinessRuleException("Only PENDING sales orders can be issued");
        }
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (lines.isEmpty()) {
            throw new BusinessRuleException("Cannot issue a sales order with no line items");
        }
        assertPriced(lines, "issuing the order");
        applyExchangeCredit(so, orderTotal(so, lines));
        enforceCreditHoldIfUnpaid(so, lines, "issuing order");
        if (creditLimitCheck == CreditLimitCheck.NOW) {
            enforceCreditLimit(so);
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        so.setStatus("IN_PROGRESS");
        refreshAndSavePaymentStatus(so);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(AuditAction.ISSUE, before, toSoSnapshot(view), null, null, Map.of()));
        return view;
    }

    @Transactional
    public SalesOrderShipmentView createShipment(UUID salesOrderId, CreateShipmentCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if ("CANCELLED".equals(so.getStatus()) || "SHIPPED".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot create shipment for order in status " + so.getStatus());
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        List<SalesOrderShipment> existing = shipmentRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        String ref = cmd != null && cmd.reference() != null && !cmd.reference().isBlank()
                ? cmd.reference().trim()
                : so.getReference() + "-SHP-" + (existing.size() + 1);
        SalesOrderShipment shipment = new SalesOrderShipment();
        shipment.setSalesOrderId(so.getId());
        shipment.setReference(ref);
        if (cmd != null) {
            shipment.setTrackingNumber(cmd.trackingNumber());
            shipment.setCarrier(cmd.carrier());
            shipment.setNotes(cmd.notes());
        }
        SalesOrderShipment saved = shipmentRepository.saveAndFlush(shipment);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.CREATE_SHIPMENT, before, toSoSnapshot(toView(so, true)), null, saved.getReference(),
                Map.of("shipmentReference", saved.getReference())
        ));
        return toShipmentView(saved);
    }

    @Transactional
    public SalesOrderAllocationView allocateStock(UUID salesOrderId, AllocateSalesStockCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if ("CANCELLED".equals(so.getStatus()) || "SHIPPED".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot allocate stock to order in status " + so.getStatus());
        }
        SalesOrderLineItem line = lineItemRepository.findById(cmd.lineItemId())
                .filter(l -> l.getSalesOrderId().equals(so.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Sales order line not found"));
        if (catalogReadPort.findPartSummary(line.getPartId()).filter(CatalogReadPort.PartSummary::isService).isPresent()) {
            throw new BusinessRuleException("SERVICE_NOT_ALLOCATABLE: Services are delivered, not allocated from stock");
        }

        if (cmd.shipmentId() != null) {
            shipmentRepository.findById(cmd.shipmentId())
                    .filter(s -> s.getSalesOrderId().equals(so.getId()))
                    .orElseThrow(() -> new ResourceNotFoundException("Shipment not found"));
        }

        StockReadPort.StockItemSnapshot item = stockOperationsPort.lockStockItemForUpdate(cmd.stockItemId());
        if (!item.partId().equals(line.getPartId())) {
            throw new BusinessRuleException("Stock item part does not match sales order line");
        }
        if (!item.countsTowardInStock() || item.building()) {
            throw new BusinessRuleException("Stock item is not available for sale");
        }
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0 || cmd.quantity().compareTo(item.quantity()) > 0) {
            throw new BusinessRuleException("Invalid allocation quantity");
        }
        BigDecimal alreadyAllocated = allocationRepository.findByLineItemIdOrderByCreatedAtAsc(line.getId()).stream()
                .filter(a -> !a.isShipped())
                .map(SalesOrderAllocation::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal remainingToAllocate = line.getQuantity().subtract(line.getShipped()).subtract(alreadyAllocated);
        if (cmd.quantity().compareTo(remainingToAllocate) > 0) {
            throw new BusinessRuleException(
                    "Cannot allocate more than remaining ordered quantity (" + remainingToAllocate + ")"
            );
        }

        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        SalesOrderAllocation alloc = new SalesOrderAllocation();
        alloc.setLineItemId(line.getId());
        alloc.setShipmentId(cmd.shipmentId());
        alloc.setStockItemId(item.id());
        alloc.setQuantity(cmd.quantity());
        alloc.setShipped(false);
        SalesOrderAllocation saved = allocationRepository.saveAndFlush(alloc);

        stockOperationsPort.adjustAllocatedToSalesDelta(line.getPartId(), cmd.quantity());
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.ALLOCATE_STOCK, before, toSoSnapshot(toView(so, true)), null, null,
                Map.of("stockItemId", item.id().toString(), "quantity", cmd.quantity())
        ));
        return toAllocationView(saved, item);
    }

    @Transactional
    public SalesOrderView completeShipment(UUID salesOrderId, UUID shipmentId, CompleteShipmentCommand cmd) {
        return completeShipment(salesOrderId, shipmentId, cmd, CreditLimitCheck.NOW);
    }

    @Transactional
    public SalesOrderView completeShipment(
            UUID salesOrderId, UUID shipmentId, CompleteShipmentCommand cmd, CreditLimitCheck creditLimitCheck
    ) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        SalesOrderShipment shipment = shipmentRepository.findById(shipmentId)
                .filter(s -> s.getSalesOrderId().equals(so.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Shipment not found"));
        if (shipment.getShipmentDate() != null) {
            throw new BusinessRuleException("Shipment already completed");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));

        List<SalesOrderLineItem> allLinesBeforeShip = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (allLinesBeforeShip.stream().allMatch(l -> l.getSalePrice() != null)) {
            applyExchangeCredit(so, orderTotal(so, allLinesBeforeShip));
        }
        enforceCreditHoldIfUnpaid(so, allLinesBeforeShip, "completing shipment");

        List<SalesOrderAllocation> allocations = allocationRepository.findByShipmentId(shipment.getId());
        if (allocations.isEmpty()) {
            throw new BusinessRuleException("Shipment has no allocated stock items");
        }
        Set<UUID> shippingLineIds = allocations.stream().map(SalesOrderAllocation::getLineItemId).collect(Collectors.toSet());
        assertPriced(allLinesBeforeShip.stream().filter(l -> shippingLineIds.contains(l.getId())).toList(), "shipping");
        requireWalkInPaid(so);
        if (creditLimitCheck == CreditLimitCheck.NOW) {
            enforceCreditLimit(so);
        }
        LocalDate shipmentDate = businessDates.resolveDate(cmd != null ? cmd.shipmentDate() : null, "shipmentDate");
        var breakdown = computeBreakdown(so, allLinesBeforeShip);
        SalesOrderAllocation lastShipped = null;
        List<SalesPostingPort.Item> sold = new ArrayList<>();

        for (SalesOrderAllocation alloc : allocations) {
            if (alloc.isShipped()) continue;
            SalesOrderLineItem line = lineItemRepository.findById(alloc.getLineItemId())
                    .orElseThrow(() -> new ResourceNotFoundException("Line item not found"));
            StockReadPort.StockItemSnapshot shippedItem = stockOperationsPort.shipAllocatedStockToCustomer(
                    alloc.getStockItemId(),
                    alloc.getQuantity(),
                    so.getCustomerId(),
                    "Shipped via " + shipment.getReference()
            );
            stockOperationsPort.adjustAllocatedToSalesDelta(line.getPartId(), alloc.getQuantity().negate());
            alloc.setStockItemId(shippedItem.id());
            alloc.setShipped(true);
            alloc.setCostAmount(shippedItem.bookValue());
            alloc.setNetRevenue(line.deliver(alloc.getQuantity(), breakdown.linesByKey().get(line.getId()).effectiveLineTotal()));
            allocationRepository.saveAndFlush(alloc);
            lineItemRepository.saveAndFlush(line);
            lastShipped = alloc;
            sold.add(new SalesPostingPort.Item(line.getPartId(), alloc.getNetRevenue(), Money.round(alloc.getCostAmount())));
        }

        if (cmd != null) {
            if (cmd.trackingNumber() != null) shipment.setTrackingNumber(cmd.trackingNumber());
            if (cmd.invoiceNumber() != null) shipment.setInvoiceNumber(cmd.invoiceNumber());
        }
        shipment.setShipmentDate(shipmentDate);
        shipmentRepository.saveAndFlush(shipment);
        so.recordDelivery(shipmentDate);

        if (markShippedIfFulfilled(so, shipment.getShipmentDate())) {
            BigDecimal rounding = assignRoundingDifference(so, lastShipped != null ? lastShipped.getLineItemId() : null);
            if (rounding.signum() != 0) {
                sold.add(new SalesPostingPort.Item(sold.getLast().partId(), rounding, Money.ZERO));
                lastShipped.setNetRevenue(lastShipped.getNetRevenue().add(rounding));
                allocationRepository.saveAndFlush(lastShipped);
            }
        } else if ("PENDING".equals(so.getStatus())) {
            so.setStatus("IN_PROGRESS");
        }
        SalesOrder saved = salesOrderRepository.saveAndFlush(so);
        ledger.goodsShipped(ledgerOrder(so), shipment.getId(), shipment.getReference(), shipmentDate, sold);

        SalesOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.COMPLETE_SHIPMENT, before, toSoSnapshot(view), null, shipment.getReference(),
                Map.of("shipmentReference", shipment.getReference())
        ));
        outboxWriter.enqueue("sales_order.shipped", "SalesOrder", saved.getId(), Map.of(
                "reference", saved.getReference(),
                "shipmentReference", shipment.getReference()
        ));
        return view;
    }

    /** Marks every outstanding service line as delivered. No stock movement or shipment is created. */
    @Transactional
    public SalesOrderView deliverServices(UUID salesOrderId) {
        return deliverServices(salesOrderId, CreditLimitCheck.NOW);
    }

    @Transactional
    public SalesOrderView deliverServices(UUID salesOrderId, CreditLimitCheck creditLimitCheck) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"IN_PROGRESS".equals(so.getStatus())) {
            throw new BusinessRuleException("Services can be delivered only on an issued order; current status is " + so.getStatus());
        }
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        List<SalesOrderLineItem> outstanding = serviceLines(lines).stream()
                .filter(l -> l.getShipped().compareTo(l.getQuantity()) < 0)
                .toList();
        if (outstanding.isEmpty()) {
            throw new BusinessRuleException("Order has no outstanding services to deliver");
        }
        assertPriced(outstanding, "delivering services");
        enforceCreditHoldIfUnpaid(so, lines, "delivering services");
        requireWalkInPaid(so);
        if (creditLimitCheck == CreditLimitCheck.NOW) {
            enforceCreditLimit(so);
        }

        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        var breakdown = computeBreakdown(so, lines);
        List<SalesPostingPort.Item> sold = new ArrayList<>();
        for (SalesOrderLineItem line : outstanding) {
            sold.add(new SalesPostingPort.Item(line.getPartId(), line.deliver(line.getQuantity().subtract(line.getShipped()),
                    breakdown.linesByKey().get(line.getId()).effectiveLineTotal()), Money.ZERO));
        }
        lineItemRepository.saveAllAndFlush(outstanding);
        LocalDate deliveredOn = businessDates.today();
        so.recordDelivery(deliveredOn);
        if (markShippedIfFulfilled(so, deliveredOn)) {
            sold.add(new SalesPostingPort.Item(outstanding.getLast().getPartId(),
                    assignRoundingDifference(so, outstanding.getLast().getId()), Money.ZERO));
        }
        SalesOrder saved = salesOrderRepository.saveAndFlush(so);
        ledger.servicesDelivered(ledgerOrder(so), deliveredOn, sold);

        SalesOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.DELIVER_SERVICES, before, toSoSnapshot(view), null, null,
                Map.of("lineCount", outstanding.size())
        ));
        outboxWriter.enqueue("sales_order.services_delivered", "SalesOrder", saved.getId(), Map.of(
                "reference", saved.getReference(),
                "status", saved.getStatus()
        ));
        return view;
    }

    /**
     * A percentage discount is rounded across the lines again whenever a line changes, which can move a cent between
     * lines that have already shipped. When the order is complete, the last line takes that cent so that the recorded
     * revenue equals the order total.
     */
    private BigDecimal assignRoundingDifference(SalesOrder so, UUID lastLineId) {
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (lastLineId == null || lines.stream().anyMatch(l -> l.getDeliveredRevenue() == null)) {
            return Money.ZERO;
        }
        BigDecimal recorded = lines.stream().map(SalesOrderLineItem::getDeliveredRevenue).reduce(Money.ZERO, BigDecimal::add);
        BigDecimal difference = computeBreakdown(so, lines).netMerchandiseTotal().subtract(recorded);
        if (difference.signum() != 0) {
            SalesOrderLineItem last = lines.stream().filter(l -> l.getId().equals(lastLineId)).findFirst().orElseThrow();
            last.addDeliveredRevenue(difference);
            lineItemRepository.saveAndFlush(last);
        }
        return difference;
    }

    @Transactional
    public SalesOrderView undoServiceDelivery(UUID salesOrderId, UndoServiceDeliveryCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"IN_PROGRESS".equals(so.getStatus()) && !"SHIPPED".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot undo service delivery on order in status " + so.getStatus());
        }
        List<SalesOrderLineItem> delivered = serviceLines(
                lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId())).stream()
                .filter(l -> l.getShipped().signum() > 0)
                .toList();
        if (delivered.isEmpty()) {
            throw new BusinessRuleException("Order has no delivered services to undo");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        var breakdown = computeBreakdown(so, lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId()));
        List<SalesPostingPort.Item> undone = new ArrayList<>();
        for (SalesOrderLineItem line : delivered) {
            undone.add(new SalesPostingPort.Item(line.getPartId(),
                    line.deliveredValue(breakdown.linesByKey().get(line.getId()).effectiveLineTotal()), Money.ZERO));
            line.undoDelivery();
        }
        lineItemRepository.saveAllAndFlush(delivered);
        resetDiscountSharesIfNothingMoved(so);
        so.setStatus("IN_PROGRESS");
        so.setShipmentDate(null);
        so.resetLastDelivery(shipmentRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId()).stream()
                .map(SalesOrderShipment::getShipmentDate)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null));
        SalesOrder saved = salesOrderRepository.saveAndFlush(so);
        ledger.serviceDeliveryUndone(ledgerOrder(so), businessDates.today(), undone);
        assertCreditsWithinDelivered(so);

        SalesOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.UNDO_SERVICE_DELIVERY, before, toSoSnapshot(view), cmd.reason().trim(), null,
                Map.of("lineCount", delivered.size())
        ));
        return view;
    }

    private List<SalesOrderLineItem> serviceLines(List<SalesOrderLineItem> lines) {
        Set<UUID> partIds = new HashSet<>();
        for (SalesOrderLineItem line : lines) {
            partIds.add(line.getPartId());
        }
        Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);
        return lines.stream()
                .filter(l -> {
                    CatalogReadPort.PartSummary part = partsById.get(l.getPartId());
                    return part != null && part.isService();
                })
                .toList();
    }

    /** Goods count as fulfilled when shipped, services when delivered; both are recorded in line.shipped. */
    private boolean markShippedIfFulfilled(SalesOrder so, LocalDate fulfilledOn) {
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        boolean fulfilled = !lines.isEmpty() && lines.stream().allMatch(l -> l.getShipped().compareTo(l.getQuantity()) >= 0);
        if (fulfilled) {
            so.setStatus("SHIPPED");
            so.setShipmentDate(fulfilledOn);
        }
        return fulfilled;
    }

    @Transactional
    public SalesOrderView cancelSalesOrder(UUID salesOrderId) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if ("SHIPPED".equals(so.getStatus()) || "CANCELLED".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot cancel order in status " + so.getStatus());
        }
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (anyMoved(lines)) {
            throw new BusinessRuleException("Cannot cancel an order after goods have shipped or services have been delivered; "
                    + "use Close remaining for the outstanding quantity");
        }
        BigDecimal netSettled = settledWithoutExchangeCredit(so.getId());
        if (netSettled.compareTo(BigDecimal.ZERO) > 0) {
            throw new BusinessRuleException("Cannot cancel sales order with active payments or return offsets (" + netSettled + "); void them first");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        releaseUnshippedAllocations(lines);
        applyExchangeCredit(so, Money.ZERO);
        so.setStatus("CANCELLED");
        so.setPaymentStatus("UNPAID");
        SalesOrder saved = salesOrderRepository.saveAndFlush(so);
        SalesOrderView view = toView(saved, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(AuditAction.CANCEL, before, toSoSnapshot(view), null, null, Map.of()));
        return view;
    }

    /**
     * Ends a partly fulfilled order at the quantity already shipped or delivered. The balance for those goods
     * remains due, which cancelling the order would remove.
     */
    @Transactional
    public SalesOrderView closeRemaining(UUID salesOrderId) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"PENDING".equals(so.getStatus()) && !"IN_PROGRESS".equals(so.getStatus())) {
            throw new BusinessRuleException("Cannot close the remaining quantity on an order in status " + so.getStatus());
        }
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (!anyMoved(lines)) {
            throw new BusinessRuleException("Nothing has shipped or been delivered on this order; cancel it instead");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        saveDiscountSharesIfMoved(so);
        releaseUnshippedAllocations(lines);
        return closeAtShippedQuantity(so, lines, before, AuditAction.CLOSE_REMAINING, null);
    }

    /** Restores the customer balance of an order that was cancelled after goods had shipped, which earlier versions allowed. */
    @Transactional
    public SalesOrderView restoreCancelledOrder(UUID salesOrderId, String reason) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (!"CANCELLED".equals(so.getStatus()) || !anyMoved(lines)) {
            throw new ConflictException("Only a cancelled order with shipped goods or delivered services can be restored");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        saveDiscountSharesIfMoved(so);
        return closeAtShippedQuantity(so, lines, before, AuditAction.RESTORE_BALANCE, reason);
    }

    private SalesOrderView closeAtShippedQuantity(
            SalesOrder so, List<SalesOrderLineItem> lines, SalesOrderSnapshot before, AuditAction action, String reason
    ) {
        List<SalesOrderLineItem> kept = lines.stream().filter(l -> l.getShipped().signum() > 0).toList();
        List<SalesOrderLineItem> removed = lines.stream().filter(l -> l.getShipped().signum() == 0).toList();
        kept.forEach(l -> l.setQuantity(l.getShipped()));

        BigDecimal newTotal = computeBreakdown(so, kept).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal excess = settledWithoutExchangeCredit(so.getId()).subtract(newTotal);
        if (excess.signum() > 0) {
            throw new BusinessRuleException("Payments exceed the value of the goods shipped by "
                    + HtmlDocumentBuilder.formatMoney(excess) + " " + so.getCurrency()
                    + "; void or reduce the payments before closing the remaining quantity");
        }

        lineItemRepository.deleteAll(removed);
        lineItemRepository.saveAllAndFlush(kept);
        recordClosingDifference(so, kept.getLast().getId());
        List<SalesOrderShipment> shipments = shipmentRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        shipmentRepository.deleteAll(shipments.stream().filter(s -> s.getShipmentDate() == null).toList());
        LocalDate lastShipped = shipments.stream()
                .map(SalesOrderShipment::getShipmentDate)
                .filter(Objects::nonNull)
                .max(LocalDate::compareTo)
                .orElseGet(businessDates::today);
        so.setStatus("SHIPPED");
        so.setShipmentDate(lastShipped);
        refreshAndSavePaymentStatus(so, kept, newTotal);

        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                action, before, toSoSnapshot(view), reason, null,
                Map.of("linesRemoved", removed.size())
        ));
        return view;
    }

    /** Reducing the lines to the shipped quantity can change the rounded order total by a cent. */
    private void recordClosingDifference(SalesOrder so, UUID lastLineId) {
        BigDecimal difference = assignRoundingDifference(so, lastLineId);
        if (difference.signum() == 0) {
            return;
        }
        allocationRepository.findByLineItemIdOrderByCreatedAtAsc(lastLineId).stream()
                .filter(a -> a.isShipped() && a.getNetRevenue() != null)
                .reduce((first, second) -> second)
                .ifPresent(a -> {
                    a.setNetRevenue(a.getNetRevenue().add(difference));
                    allocationRepository.saveAndFlush(a);
                });
        ledger.orderRounded(ledgerOrder(so), businessDates.today(),
                lineItemRepository.findById(lastLineId).orElseThrow().getPartId(), difference);
    }

    /** Enters the price of a line that was saved without one, even after shipment. Zero confirms that the item was free. */
    @Transactional
    public SalesOrderView enterMissingLinePrice(UUID salesOrderId, UUID lineId, BigDecimal salePrice, String reason) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        SalesOrderLineItem line = lineItemRepository.findById(lineId)
                .filter(l -> l.getSalesOrderId().equals(so.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Sales order line not found: " + lineId));
        if ("CANCELLED".equals(so.getStatus()) || line.getSalePrice() != null) {
            throw new ConflictException("A price has already been entered, or the order is cancelled");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        saveDiscountSharesIfMoved(so);
        line.setSalePrice(salePrice);
        lineItemRepository.saveAndFlush(line);
        refreshAndSavePaymentStatus(so);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.ENTER_MISSING_PRICE, before, toSoSnapshot(view), reason, null, Map.of("lineId", lineId.toString())));
        return view;
    }

    /** Orders whose saved payment status differs from the one calculated from their total and payments. */
    @Transactional(readOnly = true)
    public List<UUID> findPaymentStatusDifferences() {
        List<SalesOrder> orders = salesOrderRepository.findByStatusNot("CANCELLED");
        Set<UUID> ids = orders.stream().map(SalesOrder::getId).collect(Collectors.toSet());
        Map<UUID, List<SalesOrderLineItem>> lines = lineItemRepository.findBySalesOrderIdInOrderByCreatedAtAsc(ids).stream()
                .collect(Collectors.groupingBy(SalesOrderLineItem::getSalesOrderId));
        Map<UUID, List<SalesOrderPayment>> payments = paymentRepository.findBySalesOrderIdInOrderByPaidAtAsc(ids).stream()
                .collect(Collectors.groupingBy(SalesOrderPayment::getSalesOrderId));
        return orders.stream().filter(so -> {
            List<SalesOrderLineItem> soLines = lines.getOrDefault(so.getId(), List.of());
            String calculated = PaymentTermsUtils.computePaymentStatus(
                    so.getStatus(), !soLines.isEmpty(), computeBreakdown(so, soLines).netMerchandiseTotal(),
                    sumNetSettled(payments.getOrDefault(so.getId(), List.of())));
            return !calculated.equals(so.getPaymentStatus());
        }).map(SalesOrder::getId).toList();
    }

    @Transactional
    public SalesOrderView recalculatePaymentStatus(UUID salesOrderId, String reason) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        refreshAndSavePaymentStatus(so);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.RECALCULATE_PAYMENT_STATUS, before, toSoSnapshot(view), reason, null, Map.of()));
        return view;
    }

    private void releaseUnshippedAllocations(List<SalesOrderLineItem> lines) {
        for (SalesOrderLineItem line : lines) {
            for (SalesOrderAllocation alloc : allocationRepository.findByLineItemIdOrderByCreatedAtAsc(line.getId())) {
                if (!alloc.isShipped()) {
                    stockOperationsPort.adjustAllocatedToSalesDelta(line.getPartId(), alloc.getQuantity().negate());
                    allocationRepository.delete(alloc);
                }
            }
        }
        allocationRepository.flush();
    }

    private static boolean anyMoved(List<SalesOrderLineItem> lines) {
        return lines.stream().anyMatch(l -> l.getShipped().signum() > 0);
    }

    /** Saves each line's share of a fixed order discount before the first line change that follows a shipment. */
    private void saveDiscountSharesIfMoved(SalesOrder so) {
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (!OrderDiscountCalculator.DiscountType.FIXED.name().equals(so.getDiscountType())
                || !anyMoved(lines)
                || lines.stream().anyMatch(l -> l.getOrderDiscountPerUnit() != null)) {
            return;
        }
        var breakdown = computeBreakdown(so, lines);
        for (SalesOrderLineItem line : lines) {
            line.setOrderDiscountShare(OrderDiscountCalculator.discountShare(
                    breakdown.linesByKey().get(line.getId()), line.getQuantity()));
        }
        lineItemRepository.saveAllAndFlush(lines);
    }

    private void resetDiscountSharesIfNothingMoved(SalesOrder so) {
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (anyMoved(lines) || lines.stream().allMatch(l -> l.getOrderDiscountPerUnit() == null)) {
            return;
        }
        lines.forEach(l -> l.setOrderDiscountShare(null));
        lineItemRepository.saveAllAndFlush(lines);
        BigDecimal newTotal = orderTotal(so, lines);
        assertTotalCoversSettled(so.getId(), newTotal);
        refreshAndSavePaymentStatus(so, lines, newTotal);
    }

    private static void assertShippedLineValueUnchanged(SalesOrderLineItem line, UpdateSalesOrderLineCommand cmd) {
        boolean priceChanged = line.getSalePrice() != null && cmd.salePrice() != null
                && cmd.salePrice().compareTo(line.getSalePrice()) != 0;
        boolean discountChanged = cmd.discountPercent() != null
                && cmd.discountPercent().compareTo(line.getDiscountPercent()) != 0;
        if (priceChanged || discountChanged) {
            throw new ConflictException("Cannot change the price or discount of a line after part of it has shipped or been delivered; "
                    + "add a new line for a different price");
        }
        boolean hasDiscountShare = line.getOrderDiscountPerUnit() != null && line.getOrderDiscountPerUnit().signum() > 0;
        if (hasDiscountShare && cmd.quantity().compareTo(line.getOrderDiscountUnits()) > 0) {
            throw new ConflictException("Cannot increase a partly shipped line that has a share of the fixed order discount; "
                    + "add a new line for the extra quantity");
        }
    }

    private void assertPriced(List<SalesOrderLineItem> lines, String action) {
        Set<UUID> unpriced = lines.stream()
                .filter(l -> l.getSalePrice() == null)
                .map(SalesOrderLineItem::getPartId)
                .collect(Collectors.toSet());
        if (!unpriced.isEmpty()) {
            String parts = catalogReadPort.getPartSummaries(unpriced).values().stream()
                    .map(CatalogReadPort.PartSummary::ipn)
                    .sorted()
                    .collect(Collectors.joining(", "));
            throw new BusinessRuleException("Enter a sale price before " + action + ": " + parts + " (enter 0 if the item is free)");
        }
    }

    // =========================================================================
    // Order Payments, Credit Redemptions & Voiding
    // =========================================================================

    @Transactional
    public SalesOrderView recordPayment(UUID salesOrderId, RecordSalesOrderPaymentCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if ("CANCELLED".equals(so.getStatus())) {
            throw new ConflictException("Cannot record payment on a cancelled sales order");
        }
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        String method = cmd.paymentMethod() != null && !cmd.paymentMethod().isBlank()
                ? cmd.paymentMethod().trim().toUpperCase(Locale.ROOT)
                : "CASH";
        if (!ALL_PAYMENT_METHODS.contains(method)) {
            throw new ValidationException("Invalid paymentMethod: " + method);
        }
        if (so.isWalkIn() && !DIRECT_PAYMENT_METHODS.contains(method)) {
            throw new BusinessRuleException("WALK_IN_PAYMENT_METHOD",
                    "Customer credit cannot be used for a walk-in guest because the record is shared.");
        }

        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        BigDecimal totalAmount = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal netSettled = computeNetSettled(so.getId());
        BigDecimal balanceDue = HtmlDocumentBuilder.scaleMoney(totalAmount.subtract(netSettled).max(BigDecimal.ZERO));
        BigDecimal amount = cmd.amount().setScale(Money.SCALE, Money.ROUNDING);

        if (balanceDue.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessRuleException("Sales order is already paid in full");
        }
        if (amount.compareTo(balanceDue) > 0) {
            throw new BusinessRuleException("Payment amount (" + amount + ") exceeds balance due (" + balanceDue + ")");
        }

        Instant paidAt = businessDates.resolveInstant(cmd.paidAt(), "paidAt");
        moneyAccounts.check(cmd.moneyAccountId(), DIRECT_PAYMENT_METHODS.contains(method));

        if (DIRECT_PAYMENT_METHODS.contains(method)) {
            SalesOrderPayment payment = new SalesOrderPayment();
            payment.setSalesOrderId(so.getId());
            payment.setAmount(amount);
            payment.setCurrency(so.getCurrency());
            payment.setPaymentMethod(method);
            payment.setReference(cmd.reference());
            payment.setPaidAt(paidAt);
            payment.setNotes(cmd.notes());
            payment.setMoneyAccountId(cmd.moneyAccountId());
            savePayment(so, payment);
        } else if ("STORE_CREDIT".equals(method)) {
            redeemStoreCredit(so, amount, cmd.sourceRmaSettlementId(), cmd.reference(), paidAt, cmd.notes());
        } else if ("CUSTOMER_ADVANCE".equals(method)) {
            redeemCustomerAdvance(so, amount, cmd.sourceReceiptId(), cmd.reference(), paidAt, cmd.notes());
        } else {
            redeemAutoCredit(so, amount, cmd.reference(), paidAt, cmd.notes());
        }

        refreshAndSavePaymentStatus(so, lines, totalAmount);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.RECORD_PAYMENT, before, toSoSnapshot(view), null, null,
                Map.of("method", method, "amount", amount.toPlainString(), "paymentStatus", so.getPaymentStatus())
        ));
        outboxWriter.enqueue("sales_order.payment_recorded", "SalesOrder", so.getId(),
                Map.of("reference", so.getReference(), "method", method, "amount", amount.toPlainString()));
        return view;
    }

    @Transactional
    public SalesOrderView voidPayment(UUID salesOrderId, UUID paymentId, VoidPaymentCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        SalesOrderPayment payment = paymentRepository.findByIdAndSalesOrderIdForUpdate(paymentId, so.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Sales order payment not found: " + paymentId));
        if (payment.isVoided()) {
            throw new ConflictException("Payment is already voided");
        }
        if (exchangeCreditPayments(so.getId()).stream().anyMatch(p -> p.getId().equals(payment.getId()))) {
            throw new BusinessRuleException("The credit of an exchange is applied automatically; change the return or the replacement order instead");
        }
        if (CREDIT_NOTE.equals(payment.getPaymentMethod())) {
            throw new BusinessRuleException("This amount comes from credit note " + payment.getReference() + ". Void the credit note instead.");
        }
        boolean movedMoney = ledgerPayment(payment).source() == SalesPostingPort.PaymentSource.MONEY;
        UUID returnedThrough = cmd != null ? cmd.moneyAccountId() : null;
        moneyAccounts.checkVoid(movedMoney ? payment.getMoneyAccountId() : null, returnedThrough, movedMoney);
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));

        String reason = cmd != null && cmd.reason() != null && !cmd.reason().isBlank() ? cmd.reason().trim() : null;
        Instant now = Instant.now();

        if (!"RMA_OFFSET".equals(payment.getPaymentMethod())) {
            List<SalesOrderPayment> allPayments = paymentRepository.findBySalesOrderIdOrderByPaidAtAsc(so.getId());
            BigDecimal currentPaid = sumPaidAmount(allPayments);
            BigDecimal remainingPaidAfterVoid = currentPaid.subtract(payment.getAmount()).max(BigDecimal.ZERO);
            BigDecimal priorRmaPayouts = rmaSettlementRepository.findActiveByLinkedSalesOrderId(so.getId()).stream()
                    .filter(s -> "CUSTOMER_REFUND".equals(s.getSettlementType()) || "STORE_CREDIT".equals(s.getSettlementType()))
                    .map(ReturnOrderSettlement::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (remainingPaidAfterVoid.compareTo(priorRmaPayouts) < 0) {
                throw new BusinessRuleException(
                        "Cannot void payment because linked RMA refunds/store credits (" + priorRmaPayouts
                                + ") already drew against this paid balance"
                );
            }
        }

        if ("RMA_OFFSET".equals(payment.getPaymentMethod()) && payment.getSourceRmaSettlementId() != null) {
            ReturnOrderSettlement settlement = rmaSettlementRepository.findByIdForUpdate(payment.getSourceRmaSettlementId())
                    .orElse(null);
            if (settlement != null && !settlement.isVoided()) {
                settlement.setVoided(true);
                settlement.setVoidedAt(now);
                settlement.setVoidReason(reason);
                rmaSettlementRepository.saveAndFlush(settlement);
            }
        } else if ("STORE_CREDIT".equals(payment.getPaymentMethod()) && payment.getSourceRmaSettlementId() != null) {
            ReturnOrderSettlement settlement = rmaSettlementRepository.findByIdForUpdate(payment.getSourceRmaSettlementId())
                    .orElseThrow(() -> new ResourceNotFoundException("Source RMA store credit not found"));
            BigDecimal currentRemaining = settlement.getRemainingCreditAmount() != null
                    ? settlement.getRemainingCreditAmount() : BigDecimal.ZERO;
            settlement.setRemainingCreditAmount(currentRemaining.add(payment.getAmount()).setScale(Money.SCALE, Money.ROUNDING));
            rmaSettlementRepository.saveAndFlush(settlement);
        } else if (payment.getCustomerReceiptId() != null) {
            CustomerPaymentReceipt receipt = receiptRepository.findByIdForUpdate(payment.getCustomerReceiptId())
                    .orElseThrow(() -> new ResourceNotFoundException("Source customer receipt not found"));
            if (receipt.isVoided()) {
                throw new ConflictException("Parent customer receipt is already voided");
            }
            receipt.setUnappliedAmount(receipt.getUnappliedAmount().add(payment.getAmount()).setScale(Money.SCALE, Money.ROUNDING));
            receiptRepository.saveAndFlush(receipt);
        }

        payment.setVoided(true);
        payment.setVoidedAt(now);
        payment.setVoidReason(reason);
        paymentRepository.saveAndFlush(payment);
        ledger.paymentVoided(ledgerOrder(so), ledgerPayment(payment), returnedThrough, businessDates.toDate(now));

        refreshAndSavePaymentStatus(so);
        SalesOrderView view = toView(so, true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.VOID_PAYMENT, before, toSoSnapshot(view), reason, null,
                Map.of("paymentId", payment.getId().toString(), "amount", payment.getAmount().toPlainString())
        ));
        return view;
    }

    // =========================================================================
    // Lump-Sum Customer Payment Receipts (RCPT-*)
    // =========================================================================

    @Transactional
    public CustomerPaymentReceiptView createCustomerPaymentReceipt(CreateCustomerPaymentReceiptCommand cmd) {
        PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(cmd.customerId());
        if (!customer.customer()) {
            throw new BusinessRuleException("Company is not marked as a customer");
        }
        if (customer.walkIn()) {
            throw new BusinessRuleException("WALK_IN_RECEIPT",
                    "A receipt cannot be recorded for walk-in guests, because it could settle the order of another guest. "
                            + "Record the payment on the order.");
        }
        String method = cmd.paymentMethod().trim().toUpperCase(Locale.ROOT);
        if (!DIRECT_PAYMENT_METHODS.contains(method)) {
            throw new ValidationException("Receipt paymentMethod must be CASH, CARD, BANK_TRANSFER, CHECK, or OTHER");
        }
        String currency = currencyConversionPort.requireTenantBaseCurrency(cmd.currency());
        BigDecimal totalAmount = cmd.amount().setScale(Money.SCALE, Money.ROUNDING);
        Instant receivedAt = businessDates.resolveInstant(cmd.receivedAt(), "receivedAt");
        moneyAccounts.check(cmd.moneyAccountId(), true);

        CustomerPaymentReceipt receipt = new CustomerPaymentReceipt();
        receipt.setReceiptNumber(sequenceService.nextReference("RCPT"));
        receipt.setCustomerId(customer.id());
        receipt.setAmount(totalAmount);
        receipt.setUnappliedAmount(totalAmount);
        receipt.setCurrency(currency);
        receipt.setPaymentMethod(method);
        receipt.setReference(cmd.reference());
        receipt.setReceivedAt(receivedAt);
        receipt.setNotes(cmd.notes());
        receipt.setMoneyAccountId(cmd.moneyAccountId());
        receipt = receiptRepository.saveAndFlush(receipt);

        BigDecimal remainingToApply = totalAmount;
        List<SalesOrderPayment> createdPayments = new ArrayList<>();
        Map<UUID, SalesOrderSnapshot> beforeSoSnapshots = new LinkedHashMap<>();
        List<SalesOrder> touchedSos = new ArrayList<>();

        if (cmd.allocations() == null || cmd.allocations().isEmpty()) {
            List<SalesOrder> candidates = salesOrderRepository.findOpenByCustomerId(customer.id(), currency);
            List<UUID> candidateIds = new ArrayList<>();
            if (!candidates.isEmpty()) {
                Set<UUID> allCandIds = candidates.stream().map(SalesOrder::getId).collect(Collectors.toSet());
                Map<UUID, List<SalesOrderLineItem>> preLines = new HashMap<>();
                for (SalesOrderLineItem l : lineItemRepository.findBySalesOrderIdInOrderByCreatedAtAsc(allCandIds)) {
                    preLines.computeIfAbsent(l.getSalesOrderId(), k -> new ArrayList<>()).add(l);
                }
                Map<UUID, List<SalesOrderPayment>> prePayments = new HashMap<>();
                for (SalesOrderPayment p : paymentRepository.findBySalesOrderIdInOrderByPaidAtAsc(allCandIds)) {
                    prePayments.computeIfAbsent(p.getSalesOrderId(), k -> new ArrayList<>()).add(p);
                }
                BigDecimal projectedRemaining = totalAmount;
                for (SalesOrder cand : candidates) {
                    if (projectedRemaining.compareTo(BigDecimal.ZERO) <= 0) break;
                    List<SalesOrderLineItem> lines = preLines.getOrDefault(cand.getId(), List.of());
                    BigDecimal soTotal = computeBreakdown(cand, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
                    BigDecimal soSettled = sumNetSettled(prePayments.getOrDefault(cand.getId(), List.of()));
                    BigDecimal soBalanceDue = HtmlDocumentBuilder.scaleMoney(soTotal.subtract(soSettled).max(BigDecimal.ZERO));
                    if (soBalanceDue.compareTo(BigDecimal.ZERO) <= 0) continue;
                    candidateIds.add(cand.getId());
                    projectedRemaining = projectedRemaining.subtract(soBalanceDue);
                }
            }
            if (!candidateIds.isEmpty()) {
                List<UUID> sortedIds = candidateIds.stream().sorted().toList();
                List<SalesOrder> openOrders = new ArrayList<>(salesOrderRepository.findAllByIdInForUpdate(sortedIds));
                openOrders.sort(Comparator
                        .comparing((SalesOrder s) -> s.getDueDate() != null ? s.getDueDate() : s.getOrderDate(),
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(SalesOrder::getCreatedAt)
                        .thenComparing(SalesOrder::getId));
                for (SalesOrder so : openOrders) {
                    if (remainingToApply.compareTo(BigDecimal.ZERO) <= 0) break;
                    if ("CANCELLED".equals(so.getStatus()) || "PAID".equals(so.getPaymentStatus())) continue;
                    List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
                    BigDecimal soTotal = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
                    BigDecimal soSettled = computeNetSettled(so.getId());
                    BigDecimal soBalanceDue = HtmlDocumentBuilder.scaleMoney(soTotal.subtract(soSettled).max(BigDecimal.ZERO));
                    if (soBalanceDue.compareTo(BigDecimal.ZERO) <= 0) continue;

                    beforeSoSnapshots.put(so.getId(), toSoSnapshot(toView(so, true)));
                    BigDecimal allocAmt = remainingToApply.min(soBalanceDue).setScale(Money.SCALE, Money.ROUNDING);
                    SalesOrderPayment sop = createReceiptAllocationPayment(so, receipt, allocAmt, method, receivedAt, cmd.notes());
                    createdPayments.add(sop);
                    remainingToApply = remainingToApply.subtract(allocAmt).setScale(Money.SCALE, Money.ROUNDING);
                    refreshAndSavePaymentStatus(so, lines, soTotal);
                    touchedSos.add(so);
                }
            }
        } else {
            Map<UUID, BigDecimal> requestedBySo = new LinkedHashMap<>();
            for (ReceiptInvoiceAllocationInput input : cmd.allocations()) {
                BigDecimal amt = input.amount().setScale(Money.SCALE, Money.ROUNDING);
                requestedBySo.merge(input.salesOrderId(), amt, BigDecimal::add);
            }
            BigDecimal sumRequested = requestedBySo.values().stream()
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(Money.SCALE, Money.ROUNDING);
            if (sumRequested.compareTo(totalAmount) > 0) {
                throw new BusinessRuleException("Sum of invoice allocations (" + sumRequested + ") exceeds receipt amount (" + totalAmount + ")");
            }

            List<UUID> sortedIds = requestedBySo.keySet().stream().sorted().toList();
            Map<UUID, SalesOrder> lockedSos = new HashMap<>();
            for (SalesOrder so : salesOrderRepository.findAllByIdInForUpdate(sortedIds)) {
                lockedSos.put(so.getId(), so);
            }

            for (Map.Entry<UUID, BigDecimal> entry : requestedBySo.entrySet()) {
                SalesOrder so = lockedSos.get(entry.getKey());
                if (so == null) {
                    throw new ResourceNotFoundException("Sales order not found: " + entry.getKey());
                }
                if (!so.getCustomerId().equals(customer.id())) {
                    throw new BusinessRuleException("Sales order " + so.getReference() + " does not belong to this customer");
                }
                if (!so.getCurrency().equalsIgnoreCase(currency)) {
                    throw new BusinessRuleException("Sales order " + so.getReference() + " currency (" + so.getCurrency() + ") does not match receipt currency (" + currency + ")");
                }
                if ("CANCELLED".equals(so.getStatus())) {
                    throw new BusinessRuleException("Cannot allocate payment to cancelled sales order " + so.getReference());
                }
                List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
                BigDecimal soTotal = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
                BigDecimal soSettled = computeNetSettled(so.getId());
                BigDecimal soBalanceDue = HtmlDocumentBuilder.scaleMoney(soTotal.subtract(soSettled).max(BigDecimal.ZERO));
                if (entry.getValue().compareTo(soBalanceDue) > 0) {
                    throw new BusinessRuleException("Allocation (" + entry.getValue() + ") for " + so.getReference() + " exceeds balance due (" + soBalanceDue + ")");
                }

                beforeSoSnapshots.put(so.getId(), toSoSnapshot(toView(so, true)));
                SalesOrderPayment sop = createReceiptAllocationPayment(so, receipt, entry.getValue(), method, receivedAt, cmd.notes());
                createdPayments.add(sop);
                remainingToApply = remainingToApply.subtract(entry.getValue()).setScale(Money.SCALE, Money.ROUNDING);
                refreshAndSavePaymentStatus(so, lines, soTotal);
                touchedSos.add(so);
            }
        }

        receipt.setUnappliedAmount(remainingToApply);
        receipt = receiptRepository.saveAndFlush(receipt);
        ledger.receiptRecorded(ledgerReceipt(receipt, createdPayments,
                touchedSos.stream().collect(Collectors.toMap(SalesOrder::getId, Function.identity()))), businessDates.toDate(receivedAt));

        CustomerPaymentReceiptView receiptView = toReceiptView(receipt, customer.name(), createdPayments);
        auditRecorder.record(FulfillmentAuditEntry.createReceipt(
                toReceiptSnapshot(receiptView),
                Map.of("allocatedOrderCount", touchedSos.size(), "unappliedAmount", receipt.getUnappliedAmount().toPlainString())
        ));
        for (SalesOrder touched : touchedSos) {
            auditRecorder.record(FulfillmentAuditEntry.soAction(
                    AuditAction.ALLOCATE_RECEIPT_PAYMENT,
                    beforeSoSnapshots.get(touched.getId()),
                    toSoSnapshot(toView(touched, true)),
                    null,
                    receipt.getReceiptNumber(),
                    Map.of("receiptNumber", receipt.getReceiptNumber())
            ));
        }
        outboxWriter.enqueue("customer_payment_receipt.created", "CustomerPaymentReceipt", receipt.getId(),
                Map.of("receiptNumber", receipt.getReceiptNumber(), "customerId", customer.id().toString()));
        return receiptView;
    }

    /** Reduces the price of delivered goods or services. Goods that come back are recorded as a customer return instead. */
    @Transactional
    public CustomerPaymentReceiptView issueCreditNote(UUID salesOrderId, IssueCreditNoteCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        String currency = currencyConversionPort.requireTenantBaseCurrency(so.getCurrency());
        BigDecimal amount = Money.round(cmd.amount());
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        BigDecimal total = orderTotal(so, lines);
        BigDecimal toOrder = amount.min(total.subtract(computeNetSettled(so.getId())).max(BigDecimal.ZERO));
        BigDecimal unused = Money.round(amount.subtract(toOrder));
        boolean refund = cmd.refundMethod() != null && !cmd.refundMethod().isBlank();
        if (!refund && cmd.moneyAccountId() != null) {
            throw new ValidationException("moneyAccountId applies only when the credit is paid back at once");
        }
        if (unused.signum() > 0 && !refund && customerProvisioningPort.isWalkInCustomer(so.getCustomerId())) {
            throw new BusinessRuleException("WALK_IN_STORE_CREDIT",
                    "Credit cannot be kept for a walk-in guest because the record is shared. Pay the amount back at once.");
        }
        Instant issuedAt = businessDates.resolveInstant(cmd.issuedAt(), "issuedAt");

        CustomerPaymentReceipt note = new CustomerPaymentReceipt();
        note.setReceiptNumber(sequenceService.nextReference("CN"));
        note.setCustomerId(so.getCustomerId());
        note.setCreditNoteOrderId(so.getId());
        note.setAmount(amount);
        note.setUnappliedAmount(unused);
        note.setCurrency(currency);
        note.setPaymentMethod(CREDIT_NOTE);
        note.setReference(so.getReference());
        note.setReceivedAt(issuedAt);
        note.setNotes(cmd.reason().trim());
        note = receiptRepository.saveAndFlush(note);
        assertCreditsWithinDelivered(so);

        List<SalesOrderPayment> allocations = toOrder.signum() == 0 ? List.of()
                : List.of(createReceiptAllocationPayment(so, note, toOrder, CREDIT_NOTE, issuedAt, note.getNotes()));
        ledger.receiptRecorded(ledgerReceipt(note, allocations, Map.of(so.getId(), so)), businessDates.toDate(issuedAt));
        refreshAndSavePaymentStatus(so, lines, total);

        String customerName = partnerReadPort.requireCompanySummary(so.getCustomerId()).name();
        auditRecorder.record(FulfillmentAuditEntry.createReceipt(toReceiptSnapshot(toReceiptView(note, customerName, allocations)),
                Map.of("creditNoteFor", so.getReference(), "reason", note.getNotes())));
        auditRecorder.record(FulfillmentAuditEntry.soAction(AuditAction.ALLOCATE_RECEIPT_PAYMENT, before, toSoSnapshot(toView(so, true)),
                note.getNotes(), note.getReceiptNumber(), Map.of("receiptNumber", note.getReceiptNumber())));
        if (refund && unused.signum() > 0) {
            return refundReceipt(note.getId(), new RefundReceiptCommand(unused, cmd.refundMethod(), null, cmd.issuedAt(), null, cmd.moneyAccountId()));
        }
        return toReceiptView(note, customerName, allocations);
    }

    @Transactional
    public CustomerPaymentReceiptView voidCreditNote(UUID creditNoteId, VoidPaymentCommand cmd) {
        return voidReceipt(creditNoteId, cmd, true);
    }

    /** Credit notes and returned goods together cannot be worth more than what was delivered on the order. */
    private void assertCreditsWithinDelivered(SalesOrder so) {
        BigDecimal notes = Money.round(receiptRepository.sumCreditNotes(so.getId()));
        if (notes.signum() == 0) {
            return;
        }
        BigDecimal returned = returnLineRepository.findReceivedBySalesOrderId(so.getId()).stream()
                .map(l -> l.getCreditAmount() != null ? l.getCreditAmount() : Money.amount(l.getQuantity(), l.getUnitCreditPrice()))
                .reduce(Money.ZERO, BigDecimal::add);
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        var breakdown = computeBreakdown(so, lines);
        BigDecimal delivered = lines.stream()
                .map(l -> l.deliveredValue(breakdown.linesByKey().get(l.getId()).effectiveLineTotal())).reduce(Money.ZERO, BigDecimal::add);
        if (notes.add(returned).compareTo(delivered) > 0) {
            throw new BusinessRuleException("The credit notes (" + notes + ") and returned goods (" + returned + ") of " + so.getReference()
                    + " would be more than the value delivered (" + delivered + "). Void or reduce the credit note first.");
        }
    }

    /** Called when goods come back from an order that may have a credit note. */
    @Transactional(readOnly = true)
    public void assertCreditsWithinDelivered(UUID salesOrderId) {
        assertCreditsWithinDelivered(requireSalesOrder(salesOrderId));
    }

    /** Pays unused credit of a receipt or credit note back to the customer. */
    @Transactional
    public CustomerPaymentReceiptView refundReceipt(UUID receiptId, RefundReceiptCommand cmd) {
        CustomerPaymentReceipt receipt = requireActiveReceiptForUpdate(receiptId);
        String method = cmd.paymentMethod().trim().toUpperCase(Locale.ROOT);
        if (!DIRECT_PAYMENT_METHODS.contains(method)) {
            throw new ValidationException("Refund paymentMethod must be CASH, CARD, BANK_TRANSFER, CHECK, or OTHER");
        }
        BigDecimal amount = Money.round(cmd.amount());
        if (amount.compareTo(receipt.getUnappliedAmount()) > 0) {
            throw new BusinessRuleException("Refund (" + amount + ") exceeds the unused credit (" + Money.round(receipt.getUnappliedAmount()) + ")");
        }
        Instant refundedAt = businessDates.resolveInstant(cmd.refundedAt(), "refundedAt");
        if (businessDates.toDate(refundedAt).isBefore(businessDates.toDate(receipt.getReceivedAt()))) {
            throw new ValidationException("refundedAt cannot be earlier than the receipt");
        }
        moneyAccounts.check(cmd.moneyAccountId(), true);
        CustomerReceiptRefund refund = new CustomerReceiptRefund(receipt.getId(), refundedAt);
        refund.setAmount(amount);
        refund.setCurrency(receipt.getCurrency());
        refund.setPaymentMethod(method);
        refund.setReference(cmd.reference());
        refund.setNotes(cmd.notes());
        refund.setMoneyAccountId(cmd.moneyAccountId());
        CustomerReceiptSnapshot before = toReceiptSnapshot(toReceiptView(receipt));
        refundRepository.saveAndFlush(refund);
        receipt.setUnappliedAmount(Money.round(receipt.getUnappliedAmount().subtract(amount)));
        receiptRepository.saveAndFlush(receipt);
        ledger.creditRefunded(ledgerRefund(receipt, refund), businessDates.toDate(refundedAt));
        return auditReceiptChange(receipt, before, AuditAction.RECORD_PAYMENT, null, refund);
    }

    @Transactional
    public CustomerPaymentReceiptView voidReceiptRefund(UUID receiptId, UUID refundId, VoidPaymentCommand cmd) {
        CustomerPaymentReceipt receipt = requireActiveReceiptForUpdate(receiptId);
        CustomerReceiptRefund refund = refundRepository.findById(refundId).filter(r -> r.getReceiptId().equals(receiptId))
                .orElseThrow(() -> new ResourceNotFoundException("Refund not found: " + refundId));
        if (refund.isVoided()) {
            throw new ConflictException("Refund is already voided");
        }
        UUID returnedThrough = cmd != null ? cmd.moneyAccountId() : null;
        moneyAccounts.checkVoid(refund.getMoneyAccountId(), returnedThrough, true);
        String reason = cmd != null && cmd.reason() != null && !cmd.reason().isBlank() ? cmd.reason().trim() : null;
        CustomerReceiptSnapshot before = toReceiptSnapshot(toReceiptView(receipt));
        refund.setVoided(true);
        refund.setVoidedAt(Instant.now());
        refund.setVoidReason(reason);
        refundRepository.saveAndFlush(refund);
        receipt.setUnappliedAmount(Money.round(receipt.getUnappliedAmount().add(refund.getAmount())));
        receiptRepository.saveAndFlush(receipt);
        ledger.creditRefundVoided(ledgerRefund(receipt, refund), returnedThrough, businessDates.today());
        return auditReceiptChange(receipt, before, AuditAction.VOID_PAYMENT, reason, refund);
    }

    private CustomerPaymentReceipt requireActiveReceiptForUpdate(UUID receiptId) {
        CustomerPaymentReceipt receipt = receiptRepository.findByIdForUpdate(receiptId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer payment receipt not found: " + receiptId));
        if (receipt.isVoided()) {
            throw new ConflictException("Customer payment receipt is already voided");
        }
        return receipt;
    }

    private CustomerPaymentReceiptView toReceiptView(CustomerPaymentReceipt receipt) {
        return toReceiptView(receipt, partnerReadPort.requireCompanySummary(receipt.getCustomerId()).name(),
                paymentRepository.findByCustomerReceiptIdOrderByPaidAtAsc(receipt.getId()));
    }

    private CustomerPaymentReceiptView auditReceiptChange(CustomerPaymentReceipt receipt, CustomerReceiptSnapshot before, AuditAction action,
                                                          String reason, CustomerReceiptRefund refund) {
        CustomerPaymentReceiptView view = toReceiptView(receipt);
        auditRecorder.record(FulfillmentAuditEntry.receiptRefund(action, before, toReceiptSnapshot(view), reason,
                Map.of("refundId", refund.getId().toString(), "amount", refund.getAmount().toPlainString())));
        return view;
    }

    private static SalesPostingPort.Refund ledgerRefund(CustomerPaymentReceipt receipt, CustomerReceiptRefund refund) {
        return new SalesPostingPort.Refund(refund.getId(), receipt.getReceiptNumber(), receipt.getCustomerId(),
                Money.round(refund.getAmount()), refund.getMoneyAccountId());
    }

    @Transactional(readOnly = true)
    public Page<CustomerPaymentReceiptView> listCustomerPaymentReceipts(UUID customerId, Pageable pageable) {
        Page<CustomerPaymentReceipt> page = customerId != null
                ? receiptRepository.findByCustomerId(customerId, pageable)
                : receiptRepository.findAll(pageable);
        List<CustomerPaymentReceipt> receipts = page.getContent();
        if (receipts.isEmpty()) {
            return page.map(r -> toReceiptView(r, "", List.of(), Map.of(), List.of()));
        }
        Set<UUID> customerIds = new HashSet<>();
        Set<UUID> receiptIds = new HashSet<>();
        for (CustomerPaymentReceipt r : receipts) {
            customerIds.add(r.getCustomerId());
            receiptIds.add(r.getId());
        }
        Map<UUID, PartnerReadPort.CompanySummary> customersById = partnerReadPort.getCompanySummaries(customerIds);
        Map<UUID, List<CustomerReceiptRefund>> refundsByReceiptId = refundRepository.findByReceiptIdInOrderByRefundedAtAsc(receiptIds)
                .stream().collect(Collectors.groupingBy(CustomerReceiptRefund::getReceiptId));
        Map<UUID, List<SalesOrderPayment>> allocsByReceiptId = new HashMap<>();
        Set<UUID> soIds = new HashSet<>();
        for (SalesOrderPayment p : paymentRepository.findByCustomerReceiptIdInOrderByPaidAtAsc(receiptIds)) {
            if (p.getCustomerReceiptId() != null) {
                allocsByReceiptId.computeIfAbsent(p.getCustomerReceiptId(), k -> new ArrayList<>()).add(p);
            }
            soIds.add(p.getSalesOrderId());
        }
        Map<UUID, String> soRefsById = new HashMap<>();
        if (!soIds.isEmpty()) {
            for (SalesOrder so : salesOrderRepository.findAllById(soIds)) {
                soRefsById.put(so.getId(), so.getReference());
            }
        }
        return page.map(r -> {
            PartnerReadPort.CompanySummary cust = customersById.get(r.getCustomerId());
            List<SalesOrderPayment> allocs = allocsByReceiptId.getOrDefault(r.getId(), List.of());
            return toReceiptView(r, cust != null ? cust.name() : "", allocs, soRefsById, refundsByReceiptId.getOrDefault(r.getId(), List.of()));
        });
    }

    @Transactional
    public CustomerPaymentReceiptView voidCustomerPaymentReceipt(UUID receiptId, VoidPaymentCommand cmd) {
        return voidReceipt(receiptId, cmd, false);
    }

    private CustomerPaymentReceiptView voidReceipt(UUID receiptId, VoidPaymentCommand cmd, boolean creditNote) {
        CustomerPaymentReceipt preReceipt = receiptRepository.findById(receiptId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer payment receipt not found: " + receiptId));
        if (preReceipt.isCreditNote() != creditNote) {
            throw new BusinessRuleException(creditNote ? "This receipt is not a credit note"
                    : "This is a credit note. Only an administrator can void it, from the credit notes of the order.");
        }
        if (preReceipt.isVoided()) {
            throw new ConflictException("Customer payment receipt is already voided");
        }
        List<UUID> preAffectedSoIds = paymentRepository.findByCustomerReceiptIdOrderByPaidAtAsc(preReceipt.getId()).stream()
                .filter(p -> !p.isVoided())
                .map(SalesOrderPayment::getSalesOrderId)
                .distinct()
                .sorted()
                .toList();

        // Lock SalesOrders before CustomerPaymentReceipt to match voidPayment/recordPayment lock order
        Map<UUID, SalesOrder> lockedSos = new HashMap<>();
        if (!preAffectedSoIds.isEmpty()) {
            for (SalesOrder so : salesOrderRepository.findAllByIdInForUpdate(preAffectedSoIds)) {
                lockedSos.put(so.getId(), so);
            }
        }

        CustomerPaymentReceipt receipt = receiptRepository.findByIdForUpdate(receiptId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer payment receipt not found: " + receiptId));
        if (receipt.isVoided()) {
            throw new ConflictException("Customer payment receipt is already voided");
        }
        if (refundRepository.existsByReceiptIdAndVoidedFalse(receipt.getId())) {
            throw new BusinessRuleException("Part of this receipt was paid back to the customer. Void that refund first.");
        }
        UUID returnedThrough = cmd != null ? cmd.moneyAccountId() : null;
        moneyAccounts.checkVoid(receipt.getMoneyAccountId(), returnedThrough, !creditNote);
        String reason = cmd != null && cmd.reason() != null && !cmd.reason().isBlank() ? cmd.reason().trim() : null;
        Instant now = Instant.now();

        List<SalesOrderPayment> linkedPayments = paymentRepository.findByCustomerReceiptIdOrderByPaidAtAsc(receipt.getId());
        List<SalesOrderPayment> activeAllocations = linkedPayments.stream()
                .filter(p -> !p.isVoided())
                .toList();

        boolean hasAdvanceRedemptions = activeAllocations.stream()
                .anyMatch(p -> "CUSTOMER_ADVANCE".equals(p.getPaymentMethod()));
        if (hasAdvanceRedemptions) {
            throw new BusinessRuleException(
                    "Cannot void receipt because its unapplied advance balance has already been redeemed on sales order(s); void those advance redemptions first"
            );
        }

        Set<UUID> currentAffectedSoIds = activeAllocations.stream()
                .map(SalesOrderPayment::getSalesOrderId)
                .collect(Collectors.toSet());
        if (!lockedSos.keySet().containsAll(currentAffectedSoIds)) {
            throw new ConflictException("Receipt allocations changed concurrently; please retry");
        }

        Map<UUID, BigDecimal> voidedBySo = new HashMap<>();
        for (SalesOrderPayment p : activeAllocations) {
            voidedBySo.merge(p.getSalesOrderId(), p.getAmount(), BigDecimal::add);
        }

        for (Map.Entry<UUID, BigDecimal> entry : voidedBySo.entrySet()) {
            UUID soId = entry.getKey();
            BigDecimal currentPaid = sumPaidAmount(paymentRepository.findBySalesOrderIdOrderByPaidAtAsc(soId));
            BigDecimal remainingPaid = currentPaid.subtract(entry.getValue()).max(BigDecimal.ZERO);
            BigDecimal priorRmaPayouts = rmaSettlementRepository.findActiveByLinkedSalesOrderId(soId).stream()
                    .filter(s -> "CUSTOMER_REFUND".equals(s.getSettlementType()) || "STORE_CREDIT".equals(s.getSettlementType()))
                    .map(ReturnOrderSettlement::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (remainingPaid.compareTo(priorRmaPayouts) < 0) {
                SalesOrder so = lockedSos.get(soId);
                throw new BusinessRuleException("Cannot void receipt: linked RMA payouts on "
                        + (so != null ? so.getReference() : soId) + " depend on this payment");
            }
        }

        PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(receipt.getCustomerId());
        CustomerReceiptSnapshot beforeReceiptSnap = toReceiptSnapshot(toReceiptView(receipt, customer.name(), linkedPayments));
        Map<UUID, SalesOrderSnapshot> beforeSoSnapshots = new LinkedHashMap<>();
        for (UUID soId : currentAffectedSoIds) {
            SalesOrder so = lockedSos.get(soId);
            if (so != null) {
                beforeSoSnapshots.put(soId, toSoSnapshot(toView(so, true)));
            }
        }

        for (SalesOrderPayment p : activeAllocations) {
            p.setVoided(true);
            p.setVoidedAt(now);
            p.setVoidReason(reason);
            paymentRepository.saveAndFlush(p);
        }

        for (UUID soId : currentAffectedSoIds) {
            SalesOrder so = lockedSos.get(soId);
            if (so != null) {
                refreshAndSavePaymentStatus(so);
            }
        }

        receipt.setVoided(true);
        receipt.setVoidedAt(now);
        receipt.setVoidReason(reason);
        receipt.setUnappliedAmount(Money.ZERO);
        receipt = receiptRepository.saveAndFlush(receipt);
        ledger.receiptVoided(ledgerReceipt(receipt, activeAllocations, lockedSos), returnedThrough, businessDates.toDate(now));

        CustomerPaymentReceiptView afterReceiptView = toReceiptView(receipt, customer.name(), linkedPayments);
        auditRecorder.record(FulfillmentAuditEntry.voidReceipt(
                beforeReceiptSnap, toReceiptSnapshot(afterReceiptView), reason
        ));
        for (UUID soId : currentAffectedSoIds) {
            SalesOrder so = lockedSos.get(soId);
            if (so != null) {
                auditRecorder.record(FulfillmentAuditEntry.soAction(
                        AuditAction.VOID_PAYMENT,
                        beforeSoSnapshots.get(soId),
                        toSoSnapshot(toView(so, true)),
                        reason,
                        receipt.getReceiptNumber(),
                        Map.of("receiptNumber", receipt.getReceiptNumber())
                ));
            }
        }
        return afterReceiptView;
    }

    private SalesOrderSnapshot toSoSnapshot(SalesOrderView v) {
        List<SoLineSnapshot> lineSnaps = v.lines() != null ? v.lines().stream().map(l -> new SoLineSnapshot(
                l.id(), l.partId(), l.partIpn(), l.quantity(), l.shipped(), l.allocated(),
                l.salePrice(), l.discountPercent(), l.lineTotal(), l.reference()
        )).toList() : List.of();
        List<SoShipmentSnapshot> shipSnaps = v.shipments() != null ? v.shipments().stream().map(s -> new SoShipmentSnapshot(
                s.id(), s.reference(), s.trackingNumber(), s.invoiceNumber(), s.carrier(), s.shipmentDate(), s.shipped()
        )).toList() : List.of();
        List<SoPaymentSnapshot> paySnaps = v.payments() != null ? v.payments().stream().map(p -> new SoPaymentSnapshot(
                p.id(), p.amount(), p.currency(), p.paymentMethod(), p.receiptNumber(),
                p.reference(), p.paidAt(), p.voided(), p.voidReason()
        )).toList() : List.of();
        return new SalesOrderSnapshot(
                v.id(), v.reference(), v.customerId(), v.customerName(), v.status(), v.currency(),
                v.paymentTerms(), v.orderDate(), v.targetDate(), v.dueDate(), v.discountType(),
                v.discountValue(), v.subtotal(), v.totalAmount(), v.paidAmount(), v.balanceDue(),
                v.paymentStatus(), v.customerReference(), v.notes(), lineSnaps, shipSnaps, paySnaps,
                v.guestName(), v.guestPhone()
        );
    }

    private CustomerReceiptSnapshot toReceiptSnapshot(CustomerPaymentReceiptView v) {
        List<ReceiptAllocationSnapshot> allocSnaps = v.allocations() != null ? v.allocations().stream().map(a -> new ReceiptAllocationSnapshot(
                a.salesOrderPaymentId(), a.salesOrderId(), a.salesOrderReference(), a.amount(), a.voided()
        )).toList() : List.of();
        return new CustomerReceiptSnapshot(
                v.id(), v.receiptNumber(), v.customerId(), v.customerName(), v.amount(),
                v.unappliedAmount(), v.currency(), v.paymentMethod(), v.reference(),
                v.receivedAt(), v.notes(), v.voided(), v.voidReason(), allocSnaps
        );
    }

    // =========================================================================
    // Customer Credit Summary, Fleet AR Aging & Statement of Account
    // =========================================================================

    @Transactional(readOnly = true)
    public CustomerFinancialSummaryView getCustomerFinancialSummary(UUID customerId) {
        PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(customerId);
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        String customerCurrency = customer.defaultCurrency() != null ? customer.defaultCurrency() : baseCurrency;
        LocalDate today = businessDates.today();

        List<SalesOrder> orders = salesOrderRepository.findByCustomerIdAndStatusNot(customerId, "CANCELLED");
        OrderFinancialLines financialLines = loadLinesAndPayments(orders);
        Map<UUID, List<SalesOrderLineItem>> linesBySo = financialLines.linesBySo();
        Map<UUID, List<SalesOrderPayment>> paymentsBySo = financialLines.paymentsBySo();

        BigDecimal openInCust = Money.ZERO;
        BigDecimal overdueInCust = Money.ZERO;
        BigDecimal issuedInCust = Money.ZERO;
        BigDecimal openInBase = Money.ZERO;
        BigDecimal overdueInBase = Money.ZERO;
        BigDecimal currentBucket = Money.ZERO;
        BigDecimal days1To30Bucket = Money.ZERO;
        BigDecimal days31To60Bucket = Money.ZERO;
        BigDecimal days61PlusBucket = Money.ZERO;
        long openCount = 0;
        long overdueCount = 0;

        for (SalesOrder so : orders) {
            List<SalesOrderLineItem> lines = linesBySo.getOrDefault(so.getId(), List.of());
            List<SalesOrderPayment> payments = paymentsBySo.getOrDefault(so.getId(), List.of());
            BigDecimal total = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
            BigDecimal settled = sumNetSettled(payments);
            BigDecimal balanceDue = total.subtract(settled).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
            if (balanceDue.compareTo(BigDecimal.ZERO) <= 0) continue;

            openCount++;
            BigDecimal balCust = convertAmount(balanceDue, so.getCurrency(), customerCurrency);
            BigDecimal balBase = convertAmount(balanceDue, so.getCurrency(), baseCurrency);
            openInCust = openInCust.add(balCust);
            if (ISSUED_STATUSES.contains(so.getStatus())) {
                issuedInCust = issuedInCust.add(balCust);
            }
            openInBase = openInBase.add(balBase);

            long daysOver = PaymentTermsUtils.daysOverdue(so.getStatus(), balanceDue, so.getDueDate(), today);
            if (daysOver > 0) {
                overdueCount++;
                overdueInCust = overdueInCust.add(balCust);
                overdueInBase = overdueInBase.add(balBase);
            }
            switch (PaymentTermsUtils.classifyAgingBucket(daysOver)) {
                case CURRENT -> currentBucket = currentBucket.add(balCust);
                case DAYS_1_30 -> days1To30Bucket = days1To30Bucket.add(balCust);
                case DAYS_31_60 -> days31To60Bucket = days31To60Bucket.add(balCust);
                case DAYS_61_PLUS -> days61PlusBucket = days61PlusBucket.add(balCust);
            }
        }

        List<AvailableCustomerCreditItem> creditItems = loadAvailableCustomerCreditItems(customerId, customerCurrency);
        BigDecimal storeCreditInCust = Money.ZERO;
        BigDecimal advancesInCust = Money.ZERO;
        for (AvailableCustomerCreditItem item : creditItems) {
            if ("STORE_CREDIT".equals(item.sourceType())) {
                storeCreditInCust = storeCreditInCust.add(item.remainingAmountInCustomerCurrency());
            } else {
                advancesInCust = advancesInCust.add(item.remainingAmountInCustomerCurrency());
            }
        }
        BigDecimal totalCreditInCust = storeCreditInCust.add(advancesInCust).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal netExposure = openInCust.subtract(totalCreditInCust).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal creditLimit = customer.creditLimit();
        BigDecimal headroom = creditLimit != null ? creditLimit.subtract(netExposure).setScale(Money.SCALE, Money.ROUNDING) : null;
        boolean exceeded = creditLimit != null && netExposure.compareTo(creditLimit) > 0;

        return new CustomerFinancialSummaryView(
                customer.id(),
                customer.name(),
                customerCurrency,
                baseCurrency,
                customer.defaultPaymentTerms(),
                creditLimit,
                customer.creditHold(),
                customer.creditHoldReason(),
                openInCust,
                overdueInCust,
                openInBase,
                overdueInBase,
                storeCreditInCust,
                advancesInCust,
                totalCreditInCust,
                netExposure,
                headroom,
                exceeded,
                openCount,
                overdueCount,
                currentBucket,
                days1To30Bucket,
                days31To60Bucket,
                days61PlusBucket,
                creditItems,
                CreditPosition.of(issuedInCust, totalCreditInCust, creditLimit)
        );
    }

    @Transactional(readOnly = true)
    public ReceivablesOverviewResponse getReceivablesAging(String q, Boolean overdueOnly, Boolean creditAlertOnly) {
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        LocalDate today = businessDates.today();

        List<SalesOrder> openSos = salesOrderRepository.findByStatusNotAndPaymentStatusNot("CANCELLED", "PAID");
        List<ReturnOrderSettlement> allStoreCredits = rmaSettlementRepository.findAllAvailableStoreCredits();
        List<CustomerPaymentReceipt> allAdvances = receiptRepository.findByVoidedFalseAndUnappliedAmountGreaterThanOrderByReceivedAtAsc(BigDecimal.ZERO);

        Set<UUID> customerIds = new HashSet<>();
        Set<UUID> soIds = new HashSet<>();
        for (SalesOrder so : openSos) {
            customerIds.add(so.getCustomerId());
            soIds.add(so.getId());
        }
        for (CustomerPaymentReceipt r : allAdvances) {
            customerIds.add(r.getCustomerId());
        }

        Map<UUID, UUID> rmaCustomerByRoId = new HashMap<>();
        if (!allStoreCredits.isEmpty()) {
            Set<UUID> roIds = new HashSet<>();
            for (ReturnOrderSettlement s : allStoreCredits) {
                roIds.add(s.getReturnOrderId());
            }
            for (ReturnOrder ro : returnOrderRepository.findAllById(roIds)) {
                rmaCustomerByRoId.put(ro.getId(), ro.getCustomerId());
                customerIds.add(ro.getCustomerId());
            }
        }

        if (customerIds.isEmpty()) {
            return new ReceivablesOverviewResponse(
                    baseCurrency, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0, 0, List.of()
            );
        }

        Map<UUID, PartnerReadPort.CompanySummary> customersById = partnerReadPort.getCompanySummaries(customerIds);
        Map<UUID, List<SalesOrderLineItem>> linesBySo = new HashMap<>();
        Map<UUID, List<SalesOrderPayment>> paymentsBySo = new HashMap<>();
        if (!soIds.isEmpty()) {
            for (SalesOrderLineItem l : lineItemRepository.findBySalesOrderIdInOrderByCreatedAtAsc(soIds)) {
                linesBySo.computeIfAbsent(l.getSalesOrderId(), k -> new ArrayList<>()).add(l);
            }
            for (SalesOrderPayment p : paymentRepository.findBySalesOrderIdInOrderByPaidAtAsc(soIds)) {
                paymentsBySo.computeIfAbsent(p.getSalesOrderId(), k -> new ArrayList<>()).add(p);
            }
        }

        class Accumulator {
            BigDecimal open = BigDecimal.ZERO;
            BigDecimal current = BigDecimal.ZERO;
            BigDecimal d1_30 = BigDecimal.ZERO;
            BigDecimal d31_60 = BigDecimal.ZERO;
            BigDecimal d61 = BigDecimal.ZERO;
            BigDecimal credit = BigDecimal.ZERO;
            long openOrders = 0;
            long overdueOrders = 0;
        }
        Map<UUID, Accumulator> accByCustomer = new HashMap<>();

        for (SalesOrder so : openSos) {
            List<SalesOrderLineItem> lines = linesBySo.getOrDefault(so.getId(), List.of());
            List<SalesOrderPayment> payments = paymentsBySo.getOrDefault(so.getId(), List.of());
            BigDecimal total = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
            BigDecimal settled = sumNetSettled(payments);
            BigDecimal balanceDue = total.subtract(settled).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
            if (balanceDue.compareTo(BigDecimal.ZERO) <= 0) continue;

            BigDecimal balBase = convertAmount(balanceDue, so.getCurrency(), baseCurrency);
            Accumulator acc = accByCustomer.computeIfAbsent(so.getCustomerId(), k -> new Accumulator());
            acc.openOrders++;
            acc.open = acc.open.add(balBase);

            long daysOver = PaymentTermsUtils.daysOverdue(so.getStatus(), balanceDue, so.getDueDate(), today);
            if (daysOver > 0) {
                acc.overdueOrders++;
            }
            switch (PaymentTermsUtils.classifyAgingBucket(daysOver)) {
                case CURRENT -> acc.current = acc.current.add(balBase);
                case DAYS_1_30 -> acc.d1_30 = acc.d1_30.add(balBase);
                case DAYS_31_60 -> acc.d31_60 = acc.d31_60.add(balBase);
                case DAYS_61_PLUS -> acc.d61 = acc.d61.add(balBase);
            }
        }

        for (ReturnOrderSettlement s : allStoreCredits) {
            UUID custId = rmaCustomerByRoId.get(s.getReturnOrderId());
            if (custId == null || s.getRemainingCreditAmount() == null) continue;
            Accumulator acc = accByCustomer.computeIfAbsent(custId, k -> new Accumulator());
            acc.credit = acc.credit.add(convertAmount(s.getRemainingCreditAmount(), s.getCurrency(), baseCurrency));
        }

        for (CustomerPaymentReceipt r : allAdvances) {
            Accumulator acc = accByCustomer.computeIfAbsent(r.getCustomerId(), k -> new Accumulator());
            acc.credit = acc.credit.add(convertAmount(r.getUnappliedAmount(), r.getCurrency(), baseCurrency));
        }

        BigDecimal fleetOpen = Money.ZERO;
        BigDecimal fleetCurrent = Money.ZERO;
        BigDecimal fleet1_30 = Money.ZERO;
        BigDecimal fleet31_60 = Money.ZERO;
        BigDecimal fleet61 = Money.ZERO;
        BigDecimal fleetCredit = Money.ZERO;
        long withBalance = 0;
        long overdueCustomers = 0;

        String needle = q != null && !q.isBlank() ? q.trim().toLowerCase(Locale.ROOT) : null;
        List<CustomerReceivableAgingRow> rows = new ArrayList<>();

        for (Map.Entry<UUID, Accumulator> entry : accByCustomer.entrySet()) {
            PartnerReadPort.CompanySummary cust = customersById.get(entry.getKey());
            if (cust == null) continue;
            Accumulator acc = entry.getValue();
            if (acc.open.compareTo(BigDecimal.ZERO) <= 0 && acc.credit.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            BigDecimal netExp = acc.open.subtract(acc.credit).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
            BigDecimal limitInBase = cust.creditLimit() != null
                    ? convertAmount(cust.creditLimit(), cust.defaultCurrency(), baseCurrency)
                    : null;
            boolean limitExceeded = limitInBase != null && netExp.compareTo(limitInBase) > 0;

            if (acc.open.compareTo(BigDecimal.ZERO) > 0) {
                withBalance++;
            }
            if (acc.overdueOrders > 0) {
                overdueCustomers++;
            }
            fleetOpen = fleetOpen.add(acc.open);
            fleetCurrent = fleetCurrent.add(acc.current);
            fleet1_30 = fleet1_30.add(acc.d1_30);
            fleet31_60 = fleet31_60.add(acc.d31_60);
            fleet61 = fleet61.add(acc.d61);
            fleetCredit = fleetCredit.add(acc.credit);

            if (needle != null) {
                String name = cust.name() != null ? cust.name().toLowerCase(Locale.ROOT) : "";
                String code = cust.code() != null ? cust.code().toLowerCase(Locale.ROOT) : "";
                if (!name.contains(needle) && !code.contains(needle)) continue;
            }
            if (Boolean.TRUE.equals(overdueOnly) && acc.overdueOrders == 0) continue;
            if (Boolean.TRUE.equals(creditAlertOnly) && !cust.creditHold() && !limitExceeded) continue;

            rows.add(new CustomerReceivableAgingRow(
                    cust.id(),
                    cust.name(),
                    cust.code(),
                    cust.defaultCurrency(),
                    acc.open.setScale(Money.SCALE, Money.ROUNDING),
                    acc.current.setScale(Money.SCALE, Money.ROUNDING),
                    acc.d1_30.setScale(Money.SCALE, Money.ROUNDING),
                    acc.d31_60.setScale(Money.SCALE, Money.ROUNDING),
                    acc.d61.setScale(Money.SCALE, Money.ROUNDING),
                    acc.credit.setScale(Money.SCALE, Money.ROUNDING),
                    netExp,
                    limitInBase,
                    cust.creditHold(),
                    limitExceeded,
                    acc.openOrders,
                    acc.overdueOrders,
                    cust.walkIn()
            ));
        }

        rows.sort(Comparator.comparing(CustomerReceivableAgingRow::openReceivableInBase).reversed()
                .thenComparing(CustomerReceivableAgingRow::customerName));

        return new ReceivablesOverviewResponse(
                baseCurrency,
                fleetOpen,
                fleetCurrent,
                fleet1_30,
                fleet31_60,
                fleet61,
                fleetCredit,
                withBalance,
                overdueCustomers,
                rows
        );
    }

    @Transactional(readOnly = true)
    public CustomerStatementView getCustomerStatement(UUID customerId) {
        PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(customerId);
        if (customer.walkIn()) {
            throw new BusinessRuleException("WALK_IN_STATEMENT",
                    "A statement is not available for walk-in guests, because it would combine unrelated people.");
        }
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        String currency = customer.defaultCurrency() != null ? customer.defaultCurrency() : baseCurrency;
        LocalDate asOfDate = businessDates.today();

        List<SalesOrder> orders = salesOrderRepository.findByCustomerIdAndStatusNot(customerId, "CANCELLED");
        orders.sort(Comparator.comparing((SalesOrder s) -> s.getDueDate() != null ? s.getDueDate() : s.getOrderDate(),
                Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(SalesOrder::getCreatedAt));

        OrderFinancialLines financialLines = loadLinesAndPayments(orders);
        Map<UUID, List<SalesOrderLineItem>> linesBySo = financialLines.linesBySo();
        Map<UUID, List<SalesOrderPayment>> paymentsBySo = financialLines.paymentsBySo();

        List<StatementInvoiceLine> invoiceLines = new ArrayList<>();
        BigDecimal totalInvoiced = Money.ZERO;
        BigDecimal totalPaid = Money.ZERO;
        BigDecimal totalOpen = Money.ZERO;
        BigDecimal currentBucket = Money.ZERO;
        BigDecimal d1_30 = Money.ZERO;
        BigDecimal d31_60 = Money.ZERO;
        BigDecimal d61 = Money.ZERO;
        Map<String, BigDecimal> openByCurrency = new LinkedHashMap<>();

        for (SalesOrder so : orders) {
            List<SalesOrderLineItem> lines = linesBySo.getOrDefault(so.getId(), List.of());
            List<SalesOrderPayment> payments = paymentsBySo.getOrDefault(so.getId(), List.of());
            BigDecimal total = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
            BigDecimal settled = sumNetSettled(payments);
            BigDecimal balanceDue = total.subtract(settled).max(BigDecimal.ZERO).setScale(Money.SCALE, Money.ROUNDING);
            if (balanceDue.compareTo(BigDecimal.ZERO) <= 0) continue;

            String invCurr = so.getCurrency() != null ? so.getCurrency().toUpperCase(Locale.ROOT) : currency.toUpperCase(Locale.ROOT);
            openByCurrency.merge(invCurr, balanceDue, BigDecimal::add);

            BigDecimal totalInCust = convertAmount(total, so.getCurrency(), currency);
            BigDecimal settledInCust = convertAmount(settled, so.getCurrency(), currency);
            BigDecimal dueInCust = convertAmount(balanceDue, so.getCurrency(), currency);

            totalInvoiced = totalInvoiced.add(totalInCust);
            totalPaid = totalPaid.add(settledInCust);
            totalOpen = totalOpen.add(dueInCust);

            long daysOver = PaymentTermsUtils.daysOverdue(so.getStatus(), balanceDue, so.getDueDate(), asOfDate);
            switch (PaymentTermsUtils.classifyAgingBucket(daysOver)) {
                case CURRENT -> currentBucket = currentBucket.add(dueInCust);
                case DAYS_1_30 -> d1_30 = d1_30.add(dueInCust);
                case DAYS_31_60 -> d31_60 = d31_60.add(dueInCust);
                case DAYS_61_PLUS -> d61 = d61.add(dueInCust);
            }

            invoiceLines.add(new StatementInvoiceLine(
                    so.getId(),
                    so.getReference(),
                    so.getOrderDate(),
                    so.getDueDate(),
                    daysOver,
                    so.getPaymentTerms(),
                    so.getPaymentStatus(),
                    totalInCust,
                    settledInCust,
                    dueInCust
            ));
        }

        List<AvailableCustomerCreditItem> credits = loadAvailableCustomerCreditItems(customerId, currency);
        BigDecimal storeCredit = credits.stream()
                .filter(c -> "STORE_CREDIT".equals(c.sourceType()))
                .map(AvailableCustomerCreditItem::remainingAmountInCustomerCurrency)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal advances = credits.stream()
                .filter(c -> "CUSTOMER_ADVANCE".equals(c.sourceType()))
                .map(AvailableCustomerCreditItem::remainingAmountInCustomerCurrency)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal totalCredit = storeCredit.add(advances).setScale(Money.SCALE, Money.ROUNDING);
        Map<String, BigDecimal> creditByCurrency = new HashMap<>();
        for (AvailableCustomerCreditItem c : credits) {
            if (c.currency() != null && c.remainingAmount() != null) {
                creditByCurrency.merge(c.currency().toUpperCase(Locale.ROOT), c.remainingAmount(), BigDecimal::add);
            }
        }
        BigDecimal netPayable = Money.ZERO;
        for (Map.Entry<String, BigDecimal> entry : openByCurrency.entrySet()) {
            BigDecimal eligibleCredit = creditByCurrency.getOrDefault(entry.getKey(), BigDecimal.ZERO);
            BigDecimal netInInvCurrency = entry.getValue().subtract(eligibleCredit).max(BigDecimal.ZERO);
            netPayable = netPayable.add(convertAmount(netInInvCurrency, entry.getKey(), currency));
        }
        netPayable = netPayable.setScale(Money.SCALE, Money.ROUNDING);

        return new CustomerStatementView(
                customer.id(),
                customer.name(),
                customer.code(),
                currency,
                asOfDate,
                totalInvoiced,
                totalPaid,
                totalOpen,
                currentBucket,
                d1_30,
                d31_60,
                d61,
                storeCredit,
                advances,
                totalCredit,
                netPayable,
                invoiceLines,
                credits
        );
    }

    @Transactional(readOnly = true)
    String renderBasicDocumentHtml(UUID salesOrderId, String sellerHtml) {
        SalesOrderView so = getSalesOrder(salesOrderId);
        String escCurr = HtmlDocumentBuilder.escape(so.currency());
        StringBuilder rows = new StringBuilder();
        for (SalesOrderLineView line : so.lines()) {
            String discLabel = line.discountPercent() != null && line.discountPercent().compareTo(BigDecimal.ZERO) > 0
                    ? line.discountPercent().stripTrailingZeros().toPlainString() + "%"
                    : "—";
            String unitCurr = HtmlDocumentBuilder.escape(
                    line.salePriceCurrency() != null && !line.salePriceCurrency().isBlank()
                            ? line.salePriceCurrency()
                            : so.currency()
            );
            String unitPriceStr = line.salePrice() != null
                    ? HtmlDocumentBuilder.formatMoney(line.salePrice()) + " " + unitCurr
                    : "—";
            String lineTotalStr = line.salePrice() != null
                    ? HtmlDocumentBuilder.formatMoney(line.lineTotal()) + " " + escCurr
                    : "—";
            rows.append("<tr>")
                    .append(HtmlDocumentBuilder.tdLeft((line.partIpn() != null ? HtmlDocumentBuilder.escape(line.partIpn()) + " — " : "") + HtmlDocumentBuilder.escape(line.partName())))
                    .append(HtmlDocumentBuilder.tdRight(line.quantity() + (line.partUnit() != null ? " " + HtmlDocumentBuilder.escape(line.partUnit()) : "")))
                    .append(HtmlDocumentBuilder.tdRight(unitPriceStr))
                    .append(HtmlDocumentBuilder.tdRight(discLabel))
                    .append(HtmlDocumentBuilder.tdRightBold(lineTotalStr))
                    .append("</tr>");
        }
        StringBuilder totals = new StringBuilder();
        totals.append("<div>Subtotal: <strong>").append(HtmlDocumentBuilder.formatMoney(so.subtotal())).append(" ").append(escCurr).append("</strong></div>");
        if (so.lineDiscountTotal() != null && so.lineDiscountTotal().compareTo(BigDecimal.ZERO) > 0) {
            totals.append("<div style='color:#15803d'>Line Discounts Included: -").append(HtmlDocumentBuilder.formatMoney(so.lineDiscountTotal())).append(" ").append(escCurr).append("</div>");
        }
        if (so.orderDiscountAmount() != null && so.orderDiscountAmount().compareTo(BigDecimal.ZERO) > 0) {
            String label = "PERCENT".equals(so.discountType()) && so.discountValue() != null
                    ? "Order Discount (" + so.discountValue().stripTrailingZeros().toPlainString() + "%)"
                    : "Order Discount";
            totals.append("<div style='color:#15803d'>").append(label).append(": -").append(HtmlDocumentBuilder.formatMoney(so.orderDiscountAmount())).append(" ").append(escCurr).append("</div>");
        }
        totals.append("<div style=\"margin-top:8px;font-size:16px;border-top:2px solid #18181B;padding-top:8px\">Grand Total: <strong>")
                .append(HtmlDocumentBuilder.formatMoney(so.totalAmount())).append(" ").append(escCurr).append("</strong></div>");
        if (so.paidAmount() != null && so.paidAmount().compareTo(BigDecimal.ZERO) > 0) {
            totals.append("<div>Amount Paid: -").append(HtmlDocumentBuilder.formatMoney(so.paidAmount())).append(" ").append(escCurr).append("</div>");
        }
        if (so.appliedRmaOffsetAmount() != null && so.appliedRmaOffsetAmount().compareTo(BigDecimal.ZERO) > 0) {
            totals.append("<div>Return Offsets: -").append(HtmlDocumentBuilder.formatMoney(so.appliedRmaOffsetAmount())).append(" ").append(escCurr).append("</div>");
        }
        totals.append("<div><strong>Balance Due: ").append(HtmlDocumentBuilder.formatMoney(so.balanceDue())).append(" ").append(escCurr).append("</strong></div>");

        String leftHeaderHtml = sellerHtml + """
                <h1 style="margin:8px 0 0;font-size:24px">INVOICE / ORDER %s</h1>
                <p style="margin:4px 0;color:#52525B">Customer: <strong>%s</strong></p>
                """.formatted(
                HtmlDocumentBuilder.escape(so.reference()),
                HtmlDocumentBuilder.escape(so.billedTo())
        );
        String rightHeaderHtml = """
                <div>Status: <strong>%s</strong></div>
                <div>Currency: <strong>%s</strong></div>
                <div>Date: %s | Terms: %s</div>
                """.formatted(
                HtmlDocumentBuilder.escape(so.status()),
                escCurr,
                so.orderDate() != null ? so.orderDate().toString() : so.createdAt().toString().substring(0, 10),
                HtmlDocumentBuilder.escape(so.paymentTerms() != null ? so.paymentTerms() : "DUE_ON_RECEIPT")
        );
        return HtmlDocumentBuilder.renderDocument(
                so.reference(),
                leftHeaderHtml,
                rightHeaderHtml,
                List.of(
                        new HtmlDocumentBuilder.TableColumn("Item", false),
                        new HtmlDocumentBuilder.TableColumn("Qty", true),
                        new HtmlDocumentBuilder.TableColumn("Unit Price", true),
                        new HtmlDocumentBuilder.TableColumn("Disc %", true),
                        new HtmlDocumentBuilder.TableColumn("Total", true)
                ),
                rows.toString(),
                totals.toString()
        );
    }

    @Transactional(readOnly = true)
    public String renderCustomerStatementHtml(UUID customerId) {
        CustomerStatementView st = getCustomerStatement(customerId);
        String escCurr = HtmlDocumentBuilder.escape(st.currency());
        StringBuilder rows = new StringBuilder();
        for (StatementInvoiceLine line : st.openInvoices()) {
            rows.append("<tr>")
                    .append(HtmlDocumentBuilder.tdMono(HtmlDocumentBuilder.escape(line.reference())))
                    .append(HtmlDocumentBuilder.tdLeft(line.orderDate() != null ? line.orderDate().toString() : "—"))
                    .append(HtmlDocumentBuilder.tdLeft(line.dueDate() != null ? line.dueDate().toString() : "—"))
                    .append(HtmlDocumentBuilder.tdRight(line.daysOverdue() > 0 ? line.daysOverdue() + "d" : "Current"))
                    .append(HtmlDocumentBuilder.tdRight(HtmlDocumentBuilder.formatMoney(line.totalAmount()) + " " + escCurr))
                    .append(HtmlDocumentBuilder.tdRight(HtmlDocumentBuilder.formatMoney(line.paidOrCreditedAmount()) + " " + escCurr))
                    .append(HtmlDocumentBuilder.tdRightBold(HtmlDocumentBuilder.formatMoney(line.balanceDue()) + " " + escCurr))
                    .append("</tr>");
        }
        String totalsHtml = """
                <div>Current: %s %s &#160;|&#160; 1-30d: %s %s &#160;|&#160; 31-60d: %s %s &#160;|&#160; 61+d: %s %s</div>
                <div style="margin-top:6px">Open Invoices Total: <strong>%s %s</strong></div>
                <div>Available Credits &amp; Advances: -%s %s</div>
                <div style="font-size:16px;margin-top:8px">Net Balance Payable: <strong>%s %s</strong></div>
                """.formatted(
                HtmlDocumentBuilder.formatMoney(st.currentBucket()), escCurr,
                HtmlDocumentBuilder.formatMoney(st.days1To30Bucket()), escCurr,
                HtmlDocumentBuilder.formatMoney(st.days31To60Bucket()), escCurr,
                HtmlDocumentBuilder.formatMoney(st.days61PlusBucket()), escCurr,
                HtmlDocumentBuilder.formatMoney(st.totalOpenReceivable()), escCurr,
                HtmlDocumentBuilder.formatMoney(st.totalAvailableCredit()), escCurr,
                HtmlDocumentBuilder.formatMoney(st.netBalancePayable()), escCurr
        );
        return HtmlDocumentBuilder.renderDocument(new HtmlDocumentBuilder.DocumentSpec(
                new HtmlDocumentBuilder.DocumentHeader(
                        "STMT-" + (st.customerCode() != null ? st.customerCode() : st.customerId().toString().substring(0, 8)),
                        "STATEMENT OF ACCOUNT",
                        "Customer",
                        st.customerName(),
                        "OPEN",
                        "AS OF " + st.asOfDate(),
                        st.currency()
                ),
                List.of(
                        new HtmlDocumentBuilder.TableColumn("Invoice / SO #", false),
                        new HtmlDocumentBuilder.TableColumn("Order Date", false),
                        new HtmlDocumentBuilder.TableColumn("Due Date", false),
                        new HtmlDocumentBuilder.TableColumn("Overdue", true),
                        new HtmlDocumentBuilder.TableColumn("Total", true),
                        new HtmlDocumentBuilder.TableColumn("Paid or credited", true),
                        new HtmlDocumentBuilder.TableColumn("Balance Due", true)
                ),
                rows.toString(),
                totalsHtml
        ));
    }

    // =========================================================================
    // Internal Helpers
    // =========================================================================

    /** The business has no record of a walk-in guest to collect from later, so nothing is handed over unpaid. */
    private void requireWalkInPaid(SalesOrder so) {
        if (!so.isWalkIn()) {
            return;
        }
        BigDecimal balance = unpaidBalance(so);
        if (balance.signum() > 0) {
            throw new BusinessRuleException("WALK_IN_MUST_PAY_IN_FULL",
                    "A walk-in guest must pay in full. The remaining balance is " + so.getCurrency() + " "
                            + balance.toPlainString() + ".");
        }
    }

    private void enforceCreditHoldIfUnpaid(SalesOrder so, List<SalesOrderLineItem> lines, String action) {
        PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(so.getCustomerId());
        if (!customer.creditHold()) {
            return;
        }
        BigDecimal total = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal settled = computeNetSettled(so.getId());
        BigDecimal balanceDue = total.subtract(settled).max(BigDecimal.ZERO);
        if (balanceDue.compareTo(BigDecimal.ZERO) > 0) {
            throw new BusinessRuleException(
                    "Customer is on Credit Hold — clear hold or collect full payment before " + action
                            + (customer.creditHoldReason() != null && !customer.creditHoldReason().isBlank()
                            ? " (" + customer.creditHoldReason() + ")" : "")
            );
        }
    }

    /** Lets an order exceed the customer's credit limit up to an unpaid balance. A Credit Hold cannot be approved. */
    @Transactional
    public SalesOrderView approveCredit(UUID salesOrderId, ApproveCreditCommand cmd) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        if (!"PENDING".equals(so.getStatus()) && !"IN_PROGRESS".equals(so.getStatus())) {
            throw new ConflictException("Cannot approve credit for an order in status " + so.getStatus());
        }
        enforceCreditHoldIfUnpaid(so, lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId()), "approving credit");
        BigDecimal amount = cmd.amount() != null ? Money.round(cmd.amount()) : unpaidBalance(so);
        if (amount.signum() <= 0) {
            throw new BusinessRuleException("The order has no unpaid balance to approve");
        }
        return approveCredit(so, amount, cmd.reason());
    }

    private SalesOrderView approveCredit(SalesOrder so, BigDecimal amount, String reason) {
        SalesOrderSnapshot before = toSoSnapshot(toView(so, true));
        AuditContext.Snapshot actor = AuditContext.capture();
        so.approveCredit(amount, actor.actorId(), actor.actorName(), Instant.now(), reason.trim());
        SalesOrderView view = toView(salesOrderRepository.saveAndFlush(so), true);
        auditRecorder.record(FulfillmentAuditEntry.soAction(
                AuditAction.APPROVE_CREDIT, before, toSoSnapshot(view), reason.trim(), null,
                Map.of("approvedAmount", amount, "currency", so.getCurrency())
        ));
        return view;
    }

    /** Takes the lock before a long operation that checks the limit at its end, so that locks are taken in one order. */
    @Transactional
    public void lockCustomerCredit(UUID customerId) {
        if (partnerReadPort.requireCompanySummary(customerId).creditLimit() != null) {
            partnerReadPort.lockForCreditCheck(customerId);
        }
    }

    /**
     * Checks the limit after the payments of a checkout. An approval reason is used only when the limit is exceeded,
     * and only for a user who may approve credit.
     */
    @Transactional
    public void checkCreditLimit(UUID salesOrderId, String approvalReason) {
        SalesOrder so = requireSalesOrderForUpdate(salesOrderId);
        Optional<CreditLimitExceededException> exceeded = findCreditLimitExcess(so);
        if (exceeded.isEmpty()) {
            return;
        }
        if (approvalReason == null || approvalReason.isBlank()) {
            throw exceeded.get();
        }
        CreditApprovalAccess.requireApprover();
        approveCredit(so, unpaidBalance(so), approvalReason);
    }

    private void checkCreditLimitIfIncreased(SalesOrder so, BigDecimal oldTotal) {
        if ("IN_PROGRESS".equals(so.getStatus()) && currentTotal(so).compareTo(oldTotal) > 0) {
            enforceCreditLimit(so);
        }
    }

    private void enforceCreditLimit(SalesOrder so) {
        findCreditLimitExcess(so).ifPresent(exceeded -> {
            throw exceeded;
        });
    }

    /**
     * Credit used is the unpaid balance of every issued order less the credit the customer holds with the company.
     * The order itself always counts, also before it is issued.
     */
    private Optional<CreditLimitExceededException> findCreditLimitExcess(SalesOrder so) {
        PartnerReadPort.CompanySummary customer = partnerReadPort.requireCompanySummary(so.getCustomerId());
        BigDecimal limit = customer.creditLimit();
        BigDecimal balance = unpaidBalance(so);
        if (limit == null || balance.signum() == 0) {
            return Optional.empty();
        }
        if (so.getCreditApprovedAmount() != null && balance.compareTo(so.getCreditApprovedAmount()) <= 0) {
            return Optional.empty();
        }
        partnerReadPort.lockForCreditCheck(customer.id());

        String currency = customer.defaultCurrency() != null
                ? customer.defaultCurrency()
                : currencyConversionPort.getTenantBaseCurrency();
        List<SalesOrder> others = salesOrderRepository
                .findByCustomerIdAndStatusInAndPaymentStatusNot(customer.id(), ISSUED_STATUSES, "PAID").stream()
                .filter(other -> !other.getId().equals(so.getId()))
                .toList();
        OrderFinancialLines financialLines = loadLinesAndPayments(others);
        BigDecimal used = Money.ZERO;
        for (SalesOrder other : others) {
            BigDecimal total = Money.round(computeBreakdown(other,
                    financialLines.linesBySo().getOrDefault(other.getId(), List.of())).netMerchandiseTotal());
            BigDecimal settled = sumNetSettled(financialLines.paymentsBySo().getOrDefault(other.getId(), List.of()));
            used = used.add(convertAmount(total.subtract(settled).max(BigDecimal.ZERO), other.getCurrency(), currency));
        }
        for (AvailableCustomerCreditItem credit : loadAvailableCustomerCreditItems(customer.id(), currency)) {
            used = used.subtract(credit.remainingAmountInCustomerCurrency());
        }

        BigDecimal orderBalance = convertAmount(balance, so.getCurrency(), currency);
        BigDecimal exceededBy = Money.round(used.add(orderBalance).subtract(limit));
        if (exceededBy.signum() <= 0) {
            return Optional.empty();
        }
        return Optional.of(new CreditLimitExceededException(
                "This order would take " + customer.name() + " " + currency + " " + exceededBy.toPlainString()
                        + " above the credit limit of " + currency + " " + Money.round(limit).toPlainString()
                        + ". Record a payment or have the credit approved.",
                new CreditLimitExceededException.Details(
                        currency, Money.round(limit), Money.round(used), orderBalance, exceededBy, balance)
        ));
    }

    private BigDecimal currentTotal(SalesOrder so) {
        return Money.round(computeBreakdown(so, lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId()))
                .netMerchandiseTotal());
    }

    private BigDecimal unpaidBalance(SalesOrder so) {
        return Money.round(currentTotal(so).subtract(computeNetSettled(so.getId())).max(BigDecimal.ZERO));
    }

    private void assertTotalCoversSettled(UUID salesOrderId, BigDecimal newTotal) {
        BigDecimal settled = settledWithoutExchangeCredit(salesOrderId);
        if (newTotal.compareTo(settled) < 0) {
            throw new BusinessRuleException(
                    "Cannot reduce order total (" + newTotal + ") below already paid/credited amount (" + settled + ")"
            );
        }
    }

    private BigDecimal computeNetSettled(UUID salesOrderId) {
        return sumNetSettled(paymentRepository.findBySalesOrderIdOrderByPaidAtAsc(salesOrderId));
    }

    @EventListener
    @Transactional
    public void onExchangeRateUpdated(ExchangeRateUpdatedEvent event) {
        List<SalesOrder> activeOrders = salesOrderRepository.findByStatusNot("CANCELLED");
        if (activeOrders.isEmpty()) {
            return;
        }
        Set<UUID> soIds = activeOrders.stream().map(SalesOrder::getId).collect(Collectors.toSet());
        Map<UUID, List<SalesOrderLineItem>> linesBySo = new HashMap<>();
        for (SalesOrderLineItem l : lineItemRepository.findBySalesOrderIdInOrderByCreatedAtAsc(soIds)) {
            linesBySo.computeIfAbsent(l.getSalesOrderId(), k -> new ArrayList<>()).add(l);
        }
        Map<UUID, List<SalesOrderPayment>> paymentsBySo = new HashMap<>();
        for (SalesOrderPayment p : paymentRepository.findBySalesOrderIdInOrderByPaidAtAsc(soIds)) {
            paymentsBySo.computeIfAbsent(p.getSalesOrderId(), k -> new ArrayList<>()).add(p);
        }
        for (SalesOrder so : activeOrders) {
            List<SalesOrderLineItem> lines = linesBySo.getOrDefault(so.getId(), List.of());
            boolean hasForeignLine = lines.stream().anyMatch(l ->
                    l.getSalePriceCurrency() != null && !l.getSalePriceCurrency().equalsIgnoreCase(so.getCurrency()));
            if (!hasForeignLine) {
                continue;
            }
            BigDecimal total = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
            BigDecimal settled = sumNetSettled(paymentsBySo.getOrDefault(so.getId(), List.of()));
            String newStatus = PaymentTermsUtils.computePaymentStatus(so.getStatus(), !lines.isEmpty(), total, settled);
            if (!newStatus.equals(so.getPaymentStatus())) {
                so.setPaymentStatus(newStatus);
                salesOrderRepository.save(so);
            }
        }
    }

    private void refreshAndSavePaymentStatus(SalesOrder so) {
        List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        BigDecimal total = computeBreakdown(so, lines).netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        refreshAndSavePaymentStatus(so, lines, total);
    }

    private void refreshAndSavePaymentStatus(SalesOrder so, List<SalesOrderLineItem> lines, BigDecimal totalAmount) {
        if ("IN_PROGRESS".equals(so.getStatus()) || "SHIPPED".equals(so.getStatus())) {
            applyExchangeCredit(so, totalAmount);
        }
        BigDecimal settled = computeNetSettled(so.getId());
        String status = PaymentTermsUtils.computePaymentStatus(so.getStatus(), !lines.isEmpty(), totalAmount, settled);
        so.setPaymentStatus(status);
        salesOrderRepository.saveAndFlush(so);
    }

    /** Records the revenue of goods shipped by an earlier version. Called when the books start. */
    @Transactional
    public void recordMissingRevenue() {
        for (UUID id : lineItemRepository.findOrdersWithoutDeliveredRevenue()) {
            SalesOrder so = requireSalesOrderForUpdate(id);
            List<SalesOrderLineItem> lines = lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(id);
            var breakdown = computeBreakdown(so, lines);
            lines.forEach(l -> l.recordMissingRevenue(breakdown.linesByKey().get(l.getId()).effectiveLineTotal()));
            lineItemRepository.saveAllAndFlush(lines);
        }
    }

    /** Called after a return changes, to apply the credit now available to its replacement order. */
    @Transactional
    public void refreshExchangeCredit(UUID salesOrderId) {
        refreshAndSavePaymentStatus(requireSalesOrderForUpdate(salesOrderId));
    }

    /**
     * Pays a replacement order with the credit of the returns it replaces, up to the balance that other payments leave.
     * Only goods already received give credit. The amount is recalculated after every change to the order or the return,
     * so credit is also given back when less is needed. A draft order receives its credit when it is issued.
     */
    private void applyExchangeCredit(SalesOrder so, BigDecimal total) {
        List<ReturnOrder> returns = returnOrderRepository.findByReplacementSalesOrderIdOrderByCreatedAtAsc(so.getId());
        if (returns.isEmpty()) {
            return;
        }
        List<SalesOrderPayment> applied = exchangeCreditPayments(so.getId());
        BigDecimal due = total.subtract(settledWithoutExchangeCredit(so.getId())).max(BigDecimal.ZERO);
        for (ReturnOrder ro : returns) {
            List<ReturnOrderSettlement> settlements = rmaSettlementRepository.findByReturnOrderIdOrderBySettledAtAsc(ro.getId());
            Map<UUID, ReturnOrderSettlement> pairs = settlements.stream()
                    .filter(s -> !s.isVoided() && ReturnOrderSettlement.REPLACEMENT_ORDER_CREDIT.equals(s.getSettlementType()))
                    .collect(Collectors.toMap(ReturnOrderSettlement::getId, Function.identity()));
            List<SalesOrderPayment> current = applied.stream().filter(p -> pairs.containsKey(p.getSourceRmaSettlementId())).toList();
            BigDecimal target = availableExchangeCredit(ro, settlements).min(due);
            due = due.subtract(target);
            BigDecimal amount = current.stream().map(SalesOrderPayment::getAmount).reduce(Money.ZERO, BigDecimal::add);
            for (SalesOrderPayment payment : current.reversed()) {
                if (amount.compareTo(target) <= 0) break;
                giveBackExchangeCredit(so, payment, pairs.get(payment.getSourceRmaSettlementId()));
                amount = amount.subtract(payment.getAmount());
            }
            if (amount.compareTo(target) < 0) {
                useExchangeCredit(so, ro, Money.round(target.subtract(amount)));
            }
        }
    }

    /** Credit for the goods received, less the fee, plus any extra payment, less what was refunded or used elsewhere. */
    private BigDecimal availableExchangeCredit(ReturnOrder ro, List<ReturnOrderSettlement> settlements) {
        BigDecimal received = returnLineRepository.findByReturnOrderIdOrderByCreatedAtAsc(ro.getId()).stream()
                .filter(l -> !"PENDING".equals(l.getOutcome()) && !"REJECTED".equals(l.getOutcome()))
                .map(l -> l.getCreditAmount() != null ? l.getCreditAmount() : Money.round(l.getQuantity().multiply(l.getUnitCreditPrice())))
                .reduce(Money.ZERO, BigDecimal::add);
        BigDecimal fee = ro.getRestockingFee() != null ? ro.getRestockingFee() : BigDecimal.ZERO;
        BigDecimal available = received.subtract(fee).max(BigDecimal.ZERO);
        for (ReturnOrderSettlement s : settlements) {
            if (!s.isVoided() && !ReturnOrderSettlement.REPLACEMENT_ORDER_CREDIT.equals(s.getSettlementType())) {
                available = "CUSTOMER_PAYMENT".equals(s.getSettlementType())
                        ? available.add(s.getAmount()) : available.subtract(s.getAmount());
            }
        }
        return Money.round(available.max(BigDecimal.ZERO));
    }

    private void useExchangeCredit(SalesOrder so, ReturnOrder ro, BigDecimal amount) {
        ReturnOrderSettlement settlement = new ReturnOrderSettlement();
        settlement.setReturnOrderId(ro.getId());
        settlement.populate(ReturnOrderSettlement.REPLACEMENT_ORDER_CREDIT, amount, so.getCurrency(), "INVOICE_OFFSET",
                so.getReference(), null, null);
        settlement = rmaSettlementRepository.saveAndFlush(settlement);
        saveCreditPayment(so, amount, "RMA_OFFSET", null, settlement.getId(), ro.getReference(), settlement.getSettledAt(), null);
    }

    private void giveBackExchangeCredit(SalesOrder so, SalesOrderPayment payment, ReturnOrderSettlement settlement) {
        Instant now = Instant.now();
        String reason = "Exchange credit recalculated";
        settlement.setVoided(true);
        settlement.setVoidedAt(now);
        settlement.setVoidReason(reason);
        rmaSettlementRepository.saveAndFlush(settlement);
        payment.setVoided(true);
        payment.setVoidedAt(now);
        payment.setVoidReason(reason);
        paymentRepository.saveAndFlush(payment);
        ledger.paymentVoided(ledgerOrder(so), ledgerPayment(payment), null, businessDates.toDate(now));
    }

    private List<SalesOrderPayment> exchangeCreditPayments(UUID salesOrderId) {
        return paymentRepository.findActiveBySettlementType(salesOrderId, ReturnOrderSettlement.REPLACEMENT_ORDER_CREDIT);
    }

    private BigDecimal settledWithoutExchangeCredit(UUID salesOrderId) {
        return computeNetSettled(salesOrderId).subtract(exchangeCreditPayments(salesOrderId).stream()
                .map(SalesOrderPayment::getAmount).reduce(Money.ZERO, BigDecimal::add));
    }

    private BigDecimal orderTotal(SalesOrder so, List<SalesOrderLineItem> lines) {
        return Money.round(computeBreakdown(so, lines).netMerchandiseTotal());
    }

    private SalesOrderPayment createReceiptAllocationPayment(
            SalesOrder so,
            CustomerPaymentReceipt receipt,
            BigDecimal amount,
            String method,
            Instant paidAt,
            String notes
    ) {
        SalesOrderPayment sop = new SalesOrderPayment();
        sop.setSalesOrderId(so.getId());
        sop.setAmount(amount);
        sop.setCurrency(so.getCurrency());
        sop.setPaymentMethod(method);
        sop.setCustomerReceiptId(receipt.getId());
        sop.setReference(receipt.getReceiptNumber());
        sop.setMoneyAccountId(receipt.getMoneyAccountId());
        sop.setPaidAt(paidAt);
        sop.setNotes(notes);
        return paymentRepository.saveAndFlush(sop);
    }

    private void redeemStoreCredit(
            SalesOrder so, BigDecimal amount, UUID sourceRmaSettlementId,
            String reference, Instant paidAt, String notes
    ) {
        if (sourceRmaSettlementId != null) {
            ReturnOrderSettlement credit = rmaSettlementRepository.findByIdForUpdate(sourceRmaSettlementId)
                    .orElseThrow(() -> new ResourceNotFoundException("RMA store credit not found: " + sourceRmaSettlementId));
            ReturnOrder ro = returnOrderRepository.findById(credit.getReturnOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Return order not found"));
            if (!ro.getCustomerId().equals(so.getCustomerId()) || "CANCELLED".equals(ro.getStatus())) {
                throw new BusinessRuleException("Store credit does not belong to an active RMA for this customer");
            }
            if (credit.isVoided() || !"STORE_CREDIT".equals(credit.getSettlementType())) {
                throw new BusinessRuleException("Selected settlement is not an active STORE_CREDIT");
            }
            if (!credit.getCurrency().equalsIgnoreCase(so.getCurrency())) {
                throw new BusinessRuleException("Store credit currency (" + credit.getCurrency() + ") does not match order currency (" + so.getCurrency() + ")");
            }
            BigDecimal available = credit.getRemainingCreditAmount() != null ? credit.getRemainingCreditAmount() : BigDecimal.ZERO;
            if (amount.compareTo(available) > 0) {
                throw new BusinessRuleException("Requested amount (" + amount + ") exceeds remaining store credit (" + available + ")");
            }
            credit.setRemainingCreditAmount(available.subtract(amount).setScale(Money.SCALE, Money.ROUNDING));
            rmaSettlementRepository.saveAndFlush(credit);
            saveCreditPayment(so, amount, "STORE_CREDIT", null, credit.getId(),
                    reference != null ? reference : ro.getReference(), paidAt, notes);
            return;
        }

        List<ReturnOrderSettlement> availableCredits = rmaSettlementRepository
                .findAvailableStoreCreditsForCustomerForUpdate(so.getCustomerId(), so.getCurrency());
        BigDecimal totalAvail = availableCredits.stream()
                .map(c -> c.getRemainingCreditAmount() != null ? c.getRemainingCreditAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (amount.compareTo(totalAvail) > 0) {
            throw new BusinessRuleException("Requested store credit (" + amount + ") exceeds available store credit (" + totalAvail + ")");
        }
        BigDecimal rem = amount;
        for (ReturnOrderSettlement credit : availableCredits) {
            if (rem.compareTo(BigDecimal.ZERO) <= 0) break;
            BigDecimal avail = credit.getRemainingCreditAmount();
            BigDecimal take = rem.min(avail).setScale(Money.SCALE, Money.ROUNDING);
            credit.setRemainingCreditAmount(avail.subtract(take).setScale(Money.SCALE, Money.ROUNDING));
            rmaSettlementRepository.saveAndFlush(credit);
            saveCreditPayment(so, take, "STORE_CREDIT", null, credit.getId(), reference, paidAt, notes);
            rem = rem.subtract(take).setScale(Money.SCALE, Money.ROUNDING);
        }
    }

    private void redeemCustomerAdvance(
            SalesOrder so, BigDecimal amount, UUID sourceReceiptId,
            String reference, Instant paidAt, String notes
    ) {
        if (sourceReceiptId != null) {
            CustomerPaymentReceipt receipt = receiptRepository.findByIdForUpdate(sourceReceiptId)
                    .orElseThrow(() -> new ResourceNotFoundException("Customer payment receipt not found: " + sourceReceiptId));
            if (!receipt.getCustomerId().equals(so.getCustomerId()) || receipt.isVoided()) {
                throw new BusinessRuleException("Receipt is not an active advance for this customer");
            }
            if (!receipt.getCurrency().equalsIgnoreCase(so.getCurrency())) {
                throw new BusinessRuleException("Receipt currency (" + receipt.getCurrency() + ") does not match order currency (" + so.getCurrency() + ")");
            }
            if (amount.compareTo(receipt.getUnappliedAmount()) > 0) {
                throw new BusinessRuleException("Requested amount (" + amount + ") exceeds unapplied receipt balance (" + receipt.getUnappliedAmount() + ")");
            }
            receipt.setUnappliedAmount(receipt.getUnappliedAmount().subtract(amount).setScale(Money.SCALE, Money.ROUNDING));
            receiptRepository.saveAndFlush(receipt);
            saveCreditPayment(so, amount, "CUSTOMER_ADVANCE", receipt.getId(), null,
                    reference != null ? reference : receipt.getReceiptNumber(), paidAt, notes);
            return;
        }

        List<CustomerPaymentReceipt> availableAdvances = receiptRepository
                .findAvailableAdvancesForCustomerForUpdate(so.getCustomerId(), so.getCurrency());
        BigDecimal totalAvail = availableAdvances.stream()
                .map(CustomerPaymentReceipt::getUnappliedAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (amount.compareTo(totalAvail) > 0) {
            throw new BusinessRuleException("Requested customer advance (" + amount + ") exceeds available unapplied advances (" + totalAvail + ")");
        }
        BigDecimal rem = amount;
        for (CustomerPaymentReceipt receipt : availableAdvances) {
            if (rem.compareTo(BigDecimal.ZERO) <= 0) break;
            BigDecimal avail = receipt.getUnappliedAmount();
            BigDecimal take = rem.min(avail).setScale(Money.SCALE, Money.ROUNDING);
            receipt.setUnappliedAmount(avail.subtract(take).setScale(Money.SCALE, Money.ROUNDING));
            receiptRepository.saveAndFlush(receipt);
            saveCreditPayment(so, take, "CUSTOMER_ADVANCE", receipt.getId(), null,
                    reference != null ? reference : receipt.getReceiptNumber(), paidAt, notes);
            rem = rem.subtract(take).setScale(Money.SCALE, Money.ROUNDING);
        }
    }

    private void redeemAutoCredit(SalesOrder so, BigDecimal amount, String reference, Instant paidAt, String notes) {
        List<ReturnOrderSettlement> storeCredits = rmaSettlementRepository
                .findAvailableStoreCreditsForCustomerForUpdate(so.getCustomerId(), so.getCurrency());
        List<CustomerPaymentReceipt> advances = receiptRepository
                .findAvailableAdvancesForCustomerForUpdate(so.getCustomerId(), so.getCurrency());

        record CreditBucket(String type, Instant issuedAt, UUID id, ReturnOrderSettlement rma, CustomerPaymentReceipt rcpt) {}
        List<CreditBucket> buckets = new ArrayList<>();
        BigDecimal totalAvail = BigDecimal.ZERO;
        for (ReturnOrderSettlement c : storeCredits) {
            buckets.add(new CreditBucket("STORE_CREDIT", c.getSettledAt(), c.getId(), c, null));
            totalAvail = totalAvail.add(c.getRemainingCreditAmount());
        }
        for (CustomerPaymentReceipt r : advances) {
            buckets.add(new CreditBucket("CUSTOMER_ADVANCE", r.getReceivedAt(), r.getId(), null, r));
            totalAvail = totalAvail.add(r.getUnappliedAmount());
        }
        if (amount.compareTo(totalAvail) > 0) {
            throw new BusinessRuleException("Requested credit (" + amount + ") exceeds total available customer credit (" + totalAvail + ")");
        }
        buckets.sort(Comparator.comparing(CreditBucket::issuedAt).thenComparing(CreditBucket::id));

        BigDecimal rem = amount;
        for (CreditBucket b : buckets) {
            if (rem.compareTo(BigDecimal.ZERO) <= 0) break;
            if ("STORE_CREDIT".equals(b.type())) {
                BigDecimal avail = b.rma().getRemainingCreditAmount();
                BigDecimal take = rem.min(avail).setScale(Money.SCALE, Money.ROUNDING);
                b.rma().setRemainingCreditAmount(avail.subtract(take).setScale(Money.SCALE, Money.ROUNDING));
                rmaSettlementRepository.saveAndFlush(b.rma());
                saveCreditPayment(so, take, "STORE_CREDIT", null, b.rma().getId(), reference, paidAt, notes);
                rem = rem.subtract(take).setScale(Money.SCALE, Money.ROUNDING);
            } else {
                BigDecimal avail = b.rcpt().getUnappliedAmount();
                BigDecimal take = rem.min(avail).setScale(Money.SCALE, Money.ROUNDING);
                b.rcpt().setUnappliedAmount(avail.subtract(take).setScale(Money.SCALE, Money.ROUNDING));
                receiptRepository.saveAndFlush(b.rcpt());
                saveCreditPayment(so, take, "CUSTOMER_ADVANCE", b.rcpt().getId(), null,
                        reference != null ? reference : b.rcpt().getReceiptNumber(), paidAt, notes);
                rem = rem.subtract(take).setScale(Money.SCALE, Money.ROUNDING);
            }
        }
    }

    private void saveCreditPayment(
            SalesOrder so, BigDecimal amount, String method, UUID receiptId, UUID rmaSettlementId,
            String reference, Instant paidAt, String notes
    ) {
        SalesOrderPayment sop = new SalesOrderPayment();
        sop.setSalesOrderId(so.getId());
        sop.setAmount(amount);
        sop.setCurrency(so.getCurrency());
        sop.setPaymentMethod(method);
        sop.setCustomerReceiptId(receiptId);
        sop.setSourceRmaSettlementId(rmaSettlementId);
        sop.setReference(reference);
        sop.setPaidAt(paidAt);
        sop.setNotes(notes);
        savePayment(so, sop);
    }

    private void savePayment(SalesOrder so, SalesOrderPayment payment) {
        paymentRepository.saveAndFlush(payment);
        ledger.paymentRecorded(ledgerOrder(so), ledgerPayment(payment), businessDates.toDate(payment.getPaidAt()));
    }

    static SalesPostingPort.Order ledgerOrder(SalesOrder so) {
        return new SalesPostingPort.Order(so.getId(), so.getReference(), so.getCustomerId());
    }

    static SalesPostingPort.Payment ledgerPayment(SalesOrderPayment payment) {
        SalesPostingPort.PaymentSource source = switch (payment.getPaymentMethod()) {
            case "STORE_CREDIT", "RMA_OFFSET" -> SalesPostingPort.PaymentSource.CREDIT;
            case "CUSTOMER_ADVANCE" -> SalesPostingPort.PaymentSource.ADVANCE;
            default -> payment.getCustomerReceiptId() != null
                    ? SalesPostingPort.PaymentSource.RECEIPT : SalesPostingPort.PaymentSource.MONEY;
        };
        return new SalesPostingPort.Payment(payment.getId(), source, Money.round(payment.getAmount()), payment.getMoneyAccountId());
    }

    private static SalesPostingPort.Receipt ledgerReceipt(
            CustomerPaymentReceipt receipt, List<SalesOrderPayment> allocations, Map<UUID, SalesOrder> ordersById
    ) {
        return new SalesPostingPort.Receipt(receipt.getId(), receipt.getReceiptNumber(), receipt.getCustomerId(),
                Money.round(receipt.getAmount()), receipt.isCreditNote(), receipt.getMoneyAccountId(),
                allocations.stream()
                        .collect(Collectors.groupingBy(SalesOrderPayment::getSalesOrderId, LinkedHashMap::new,
                                Collectors.reducing(Money.ZERO, p -> Money.round(p.getAmount()), BigDecimal::add)))
                        .entrySet().stream()
                        .map(e -> new SalesPostingPort.Allocation(ledgerOrder(ordersById.get(e.getKey())), e.getValue()))
                        .toList());
    }

    private List<AvailableCustomerCreditItem> loadAvailableCustomerCreditItems(UUID customerId, String customerCurrency) {
        List<ReturnOrderSettlement> storeCredits = rmaSettlementRepository.findAvailableStoreCreditsForCustomer(customerId);
        List<CustomerPaymentReceipt> advances = receiptRepository.findAvailableAdvancesForCustomer(customerId);

        Map<UUID, String> rmaRefsById = new HashMap<>();
        if (!storeCredits.isEmpty()) {
            Set<UUID> roIds = new HashSet<>();
            for (ReturnOrderSettlement s : storeCredits) roIds.add(s.getReturnOrderId());
            for (ReturnOrder ro : returnOrderRepository.findAllById(roIds)) {
                rmaRefsById.put(ro.getId(), ro.getReference());
            }
        }

        List<AvailableCustomerCreditItem> items = new ArrayList<>();
        for (ReturnOrderSettlement s : storeCredits) {
            BigDecimal rem = s.getRemainingCreditAmount() != null ? s.getRemainingCreditAmount() : BigDecimal.ZERO;
            items.add(new AvailableCustomerCreditItem(
                    "STORE_CREDIT",
                    s.getId(),
                    rmaRefsById.getOrDefault(s.getReturnOrderId(), "RMA"),
                    s.getCurrency(),
                    rem.setScale(Money.SCALE, Money.ROUNDING),
                    convertAmount(rem, s.getCurrency(), customerCurrency),
                    s.getSettledAt()
            ));
        }
        for (CustomerPaymentReceipt r : advances) {
            items.add(new AvailableCustomerCreditItem(
                    "CUSTOMER_ADVANCE",
                    r.getId(),
                    r.getReceiptNumber(),
                    r.getCurrency(),
                    r.getUnappliedAmount().setScale(Money.SCALE, Money.ROUNDING),
                    convertAmount(r.getUnappliedAmount(), r.getCurrency(), customerCurrency),
                    r.getReceivedAt()
            ));
        }
        items.sort(Comparator.comparing(AvailableCustomerCreditItem::issuedAt).thenComparing(AvailableCustomerCreditItem::sourceId));
        return items;
    }

    private BigDecimal convertAmount(BigDecimal amount, String fromCurrency, String toCurrency) {
        if (amount == null) return Money.ZERO;
        if (fromCurrency == null || toCurrency == null || fromCurrency.equalsIgnoreCase(toCurrency)) {
            return amount.setScale(Money.SCALE, Money.ROUNDING);
        }
        return currencyConversionPort.convert(amount, fromCurrency, toCurrency).setScale(Money.SCALE, Money.ROUNDING);
    }

    private CustomerPaymentReceiptView toReceiptView(
            CustomerPaymentReceipt receipt,
            String customerName,
            List<SalesOrderPayment> allocations
    ) {
        Set<UUID> soIds = new HashSet<>();
        for (SalesOrderPayment p : allocations) soIds.add(p.getSalesOrderId());
        Map<UUID, String> soRefsById = new HashMap<>();
        if (!soIds.isEmpty()) {
            for (SalesOrder so : salesOrderRepository.findAllById(soIds)) {
                soRefsById.put(so.getId(), so.getReference());
            }
        }
        return toReceiptView(receipt, customerName, allocations, soRefsById,
                refundRepository.findByReceiptIdInOrderByRefundedAtAsc(List.of(receipt.getId())));
    }

    private CustomerPaymentReceiptView toReceiptView(
            CustomerPaymentReceipt receipt,
            String customerName,
            List<SalesOrderPayment> allocations,
            Map<UUID, String> soRefsById,
            List<CustomerReceiptRefund> refunds
    ) {
        List<ReceiptAllocationView> allocViews = allocations.stream()
                .map(p -> new ReceiptAllocationView(
                        p.getId(),
                        p.getSalesOrderId(),
                        soRefsById.getOrDefault(p.getSalesOrderId(), ""),
                        p.getAmount(),
                        p.isVoided()
                ))
                .toList();
        return new CustomerPaymentReceiptView(
                receipt.getId(),
                receipt.getReceiptNumber(),
                receipt.getCustomerId(),
                customerName,
                receipt.getAmount(),
                receipt.getUnappliedAmount(),
                receipt.getCurrency(),
                receipt.getPaymentMethod(),
                receipt.getReference(),
                receipt.getReceivedAt(),
                receipt.getNotes(),
                receipt.isVoided(),
                receipt.getVoidedAt(),
                receipt.getVoidReason(),
                allocViews,
                receipt.getCreditNoteOrderId(),
                refunds.stream().map(r -> new ReceiptRefundView(r.getId(), Money.round(r.getAmount()), r.getPaymentMethod(), r.getReference(),
                        r.getRefundedAt(), r.getMoneyAccountId(), r.isVoided(), r.getVoidReason())).toList()
        );
    }

    private static BigDecimal sumPaidAmount(List<SalesOrderPayment> payments) {
        return payments.stream()
                .filter(p -> !p.isVoided() && !"RMA_OFFSET".equals(p.getPaymentMethod()))
                .map(SalesOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
    }

    private static BigDecimal sumRmaOffset(List<SalesOrderPayment> payments) {
        return payments.stream()
                .filter(p -> !p.isVoided() && "RMA_OFFSET".equals(p.getPaymentMethod()))
                .map(SalesOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
    }

    private static BigDecimal sumCreditsApplied(List<SalesOrderPayment> payments) {
        return payments.stream()
                .filter(p -> !p.isVoided()
                        && Set.of("STORE_CREDIT", "CUSTOMER_ADVANCE", CREDIT_NOTE).contains(p.getPaymentMethod()))
                .map(SalesOrderPayment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, Money.ROUNDING);
    }

    private static BigDecimal sumNetSettled(List<SalesOrderPayment> payments) {
        return sumPaidAmount(payments).add(sumRmaOffset(payments)).setScale(Money.SCALE, Money.ROUNDING);
    }

    private SalesOrder requireSalesOrder(UUID id) {
        return salesOrderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Sales order not found"));
    }

    private SalesOrder requireSalesOrderForUpdate(UUID id) {
        return salesOrderRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Sales order not found"));
    }

    private SalesOrderView toView(SalesOrder so, boolean includeDetails) {
        Map<UUID, PartnerReadPort.CompanySummary> customers = so.getCustomerId() != null
                ? partnerReadPort.getCompanySummaries(List.of(so.getCustomerId()))
                : Map.of();
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        return toView(so, includeDetails, customers, null, null, baseCurrency, businessDates.today());
    }

    private SalesOrderView toView(
            SalesOrder so,
            boolean includeDetails,
            Map<UUID, PartnerReadPort.CompanySummary> customersById,
            Map<UUID, List<SalesOrderLineItem>> preloadedLinesBySo,
            Map<UUID, List<SalesOrderPayment>> preloadedPaymentsBySo,
            String baseCurrency,
            LocalDate asOfDate
    ) {
        PartnerReadPort.CompanySummary customer = Optional.ofNullable(customersById.get(so.getCustomerId()))
                .orElseGet(() -> partnerReadPort.requireCompanySummary(so.getCustomerId()));
        List<SalesOrderLineItem> lines = preloadedLinesBySo != null
                ? preloadedLinesBySo.getOrDefault(so.getId(), List.of())
                : lineItemRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId());
        List<SalesOrderPayment> payments = preloadedPaymentsBySo != null
                ? preloadedPaymentsBySo.getOrDefault(so.getId(), List.of())
                : paymentRepository.findBySalesOrderIdOrderByPaidAtAsc(so.getId());
        var breakdown = computeBreakdown(so, lines);

        List<SalesOrderLineView> lineViews = List.of();
        List<SalesOrderShipmentView> shipmentViews = List.of();
        List<SalesOrderPaymentView> paymentViews = List.of();
        if (includeDetails) {
            Set<UUID> partIds = new HashSet<>();
            for (SalesOrderLineItem line : lines) {
                partIds.add(line.getPartId());
            }
            Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);

            lineViews = lines.stream().map(line -> {
                CatalogReadPort.PartSummary part = partsById.get(line.getPartId());
                List<SalesOrderAllocation> allocs = allocationRepository.findByLineItemIdOrderByCreatedAtAsc(line.getId());
                Set<UUID> stockIds = new HashSet<>();
                for (SalesOrderAllocation a : allocs) {
                    stockIds.add(a.getStockItemId());
                }
                Map<UUID, StockReadPort.StockItemSnapshot> stockById = stockReadPort.getStockItemSnapshots(stockIds);

                BigDecimal allocated = allocs.stream()
                        .filter(a -> !a.isShipped())
                        .map(SalesOrderAllocation::getQuantity)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                List<SalesOrderAllocationView> allocViews = allocs.stream()
                        .map(a -> toAllocationView(a, stockById.get(a.getStockItemId())))
                        .toList();
                var lb = breakdown.linesByKey().get(line.getId());
                return new SalesOrderLineView(
                        line.getId(),
                        line.getSalesOrderId(),
                        line.getPartId(),
                        part != null ? part.ipn() : "",
                        part != null ? part.name() : "",
                        part != null ? part.unit() : "pcs",
                        line.getQuantity(),
                        line.getShipped(),
                        allocated,
                        line.getSalePrice(),
                        line.getSalePriceCurrency(),
                        lb.discountPercent(),
                        lb.grossLineTotal(),
                        lb.lineDiscountAmount(),
                        lb.netUnitPrice(),
                        lb.lineTotal(),
                        lb.effectiveUnitPrice(),
                        line.getReference(),
                        allocViews,
                        part != null ? part.itemType() : "GOODS"
                );
            }).toList();
            shipmentViews = shipmentRepository.findBySalesOrderIdOrderByCreatedAtAsc(so.getId()).stream()
                    .map(this::toShipmentView)
                    .toList();
            paymentViews = toPaymentViews(payments);
        }

        BigDecimal totalAmount = breakdown.netMerchandiseTotal().setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal totalAmountInBase = currencyConversionPort.convert(totalAmount, so.getCurrency(), baseCurrency);

        BigDecimal paidAmount = sumPaidAmount(payments);
        BigDecimal appliedRmaOffset = sumRmaOffset(payments);
        BigDecimal creditsApplied = sumCreditsApplied(payments);
        BigDecimal netSettled = paidAmount.add(appliedRmaOffset).setScale(Money.SCALE, Money.ROUNDING);
        BigDecimal balanceDue = HtmlDocumentBuilder.scaleMoney(totalAmount.subtract(netSettled).max(BigDecimal.ZERO));
        BigDecimal balanceDueInBase = currencyConversionPort.convert(balanceDue, so.getCurrency(), baseCurrency);
        String paymentStatus = PaymentTermsUtils.computePaymentStatus(so.getStatus(), !lines.isEmpty(), totalAmount, netSettled);
        long daysOver = PaymentTermsUtils.daysOverdue(so.getStatus(), balanceDue, so.getDueDate(), asOfDate != null ? asOfDate : businessDates.today());

        return new SalesOrderView(
                so.getId(),
                so.getReference(),
                so.getCustomerId(),
                customer.name(),
                so.getCustomerReference(),
                so.getDescription(),
                so.getStatus(),
                so.getCurrency(),
                baseCurrency,
                breakdown.grossSubtotal(),
                breakdown.lineDiscountTotal(),
                breakdown.subtotal(),
                breakdown.discountType().name(),
                breakdown.discountValue(),
                breakdown.orderDiscountAmount(),
                breakdown.totalDiscountAmount(),
                totalAmount,
                totalAmountInBase,
                paymentStatus,
                so.getPaymentTerms(),
                so.getDueDate(),
                daysOver > 0,
                daysOver,
                paidAmount,
                appliedRmaOffset,
                creditsApplied,
                balanceDue,
                balanceDueInBase,
                so.getOrderDate(),
                so.getTargetDate(),
                so.getShipmentDate(),
                so.getNotes(),
                lineViews,
                shipmentViews,
                paymentViews,
                so.getCreatedAt(),
                so.getUpdatedAt(),
                so.getLastDeliveryDate(),
                so.getCreditApprovedAmount() != null
                        ? new CreditApprovalView(so.getCreditApprovedAmount(), so.getCreditApprovedByName(),
                                so.getCreditApprovedAt(), so.getCreditApprovalReason())
                        : null,
                so.getGuestName(),
                so.getGuestPhone(),
                so.getSalespersonName()
        );
    }

    private List<SalesOrderPaymentView> toPaymentViews(List<SalesOrderPayment> payments) {
        if (payments.isEmpty()) return List.of();
        Set<UUID> rcptIds = new HashSet<>();
        Set<UUID> rmaSettleIds = new HashSet<>();
        for (SalesOrderPayment p : payments) {
            if (p.getCustomerReceiptId() != null) rcptIds.add(p.getCustomerReceiptId());
            if (p.getSourceRmaSettlementId() != null) rmaSettleIds.add(p.getSourceRmaSettlementId());
        }
        Map<UUID, String> rcptNumbers = new HashMap<>();
        if (!rcptIds.isEmpty()) {
            for (CustomerPaymentReceipt r : receiptRepository.findAllById(rcptIds)) {
                rcptNumbers.put(r.getId(), r.getReceiptNumber());
            }
        }
        Map<UUID, String> rmaRefsBySettleId = new HashMap<>();
        if (!rmaSettleIds.isEmpty()) {
            List<ReturnOrderSettlement> settles = rmaSettlementRepository.findAllById(rmaSettleIds);
            Set<UUID> roIds = new HashSet<>();
            for (ReturnOrderSettlement s : settles) roIds.add(s.getReturnOrderId());
            Map<UUID, String> roRefs = new HashMap<>();
            for (ReturnOrder ro : returnOrderRepository.findAllById(roIds)) {
                roRefs.put(ro.getId(), ro.getReference());
            }
            for (ReturnOrderSettlement s : settles) {
                rmaRefsBySettleId.put(s.getId(), roRefs.get(s.getReturnOrderId()));
            }
        }
        return payments.stream()
                .map(p -> new SalesOrderPaymentView(
                        p.getId(),
                        p.getSalesOrderId(),
                        p.getAmount(),
                        p.getCurrency(),
                        p.getPaymentMethod(),
                        p.getCustomerReceiptId(),
                        p.getCustomerReceiptId() != null ? rcptNumbers.get(p.getCustomerReceiptId()) : null,
                        p.getSourceRmaSettlementId(),
                        p.getSourceRmaSettlementId() != null ? rmaRefsBySettleId.get(p.getSourceRmaSettlementId()) : null,
                        p.getReference(),
                        p.getPaidAt(),
                        p.getNotes(),
                        p.isVoided(),
                        p.getVoidedAt(),
                        p.getVoidReason()
                ))
                .toList();
    }

    private OrderDiscountCalculator.OrderBreakdown<UUID> computeBreakdown(SalesOrder so, List<SalesOrderLineItem> lines) {
        return OrderDiscountCalculator.compute(
                toLineInputs(so, lines),
                so.getDiscountType(),
                so.getDiscountValue()
        );
    }

    private List<OrderDiscountCalculator.LineInput<UUID>> toLineInputs(SalesOrder so, List<SalesOrderLineItem> lines) {
        return lines.stream().map(line -> {
            BigDecimal normalizedPrice = line.getSalePrice();
            if (normalizedPrice != null
                    && line.getSalePriceCurrency() != null
                    && !line.getSalePriceCurrency().equalsIgnoreCase(so.getCurrency())) {
                normalizedPrice = currencyConversionPort.convert(
                        normalizedPrice,
                        line.getSalePriceCurrency(),
                        so.getCurrency()
                );
            }
            return new OrderDiscountCalculator.LineInput<>(
                    line.getId(),
                    line.getQuantity(),
                    normalizedPrice,
                    line.getDiscountPercent(),
                    line.getOrderDiscountPerUnit(),
                    line.getOrderDiscountUnits()
            );
        }).toList();
    }

    private SalesOrderShipmentView toShipmentView(SalesOrderShipment s) {
        return new SalesOrderShipmentView(
                s.getId(),
                s.getSalesOrderId(),
                s.getReference(),
                s.getTrackingNumber(),
                s.getInvoiceNumber(),
                s.getCarrier(),
                s.getShipmentDate(),
                s.getDeliveryDate(),
                s.getNotes(),
                s.getShipmentDate() != null
        );
    }

    private SalesOrderAllocationView toAllocationView(SalesOrderAllocation a, StockReadPort.StockItemSnapshot si) {
        return new SalesOrderAllocationView(
                a.getId(),
                a.getLineItemId(),
                a.getShipmentId(),
                a.getStockItemId(),
                si != null ? si.serialNumber() : null,
                si != null ? si.batchCode() : null,
                a.getQuantity(),
                a.isShipped()
        );
    }

    private record OrderFinancialLines(
            Map<UUID, List<SalesOrderLineItem>> linesBySo,
            Map<UUID, List<SalesOrderPayment>> paymentsBySo
    ) {}

    private OrderFinancialLines loadLinesAndPayments(List<SalesOrder> orders) {
        Set<UUID> soIds = new HashSet<>();
        for (SalesOrder so : orders) {
            soIds.add(so.getId());
        }
        Map<UUID, List<SalesOrderLineItem>> linesBySo = new HashMap<>();
        Map<UUID, List<SalesOrderPayment>> paymentsBySo = new HashMap<>();
        if (!soIds.isEmpty()) {
            for (SalesOrderLineItem l : lineItemRepository.findBySalesOrderIdInOrderByCreatedAtAsc(soIds)) {
                linesBySo.computeIfAbsent(l.getSalesOrderId(), k -> new ArrayList<>()).add(l);
            }
            for (SalesOrderPayment p : paymentRepository.findBySalesOrderIdInOrderByPaidAtAsc(soIds)) {
                paymentsBySo.computeIfAbsent(p.getSalesOrderId(), k -> new ArrayList<>()).add(p);
            }
        }
        return new OrderFinancialLines(linesBySo, paymentsBySo);
    }
}
