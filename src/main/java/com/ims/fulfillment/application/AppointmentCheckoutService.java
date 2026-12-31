package com.ims.fulfillment.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.fulfillment.domain.model.Appointment;
import com.ims.fulfillment.domain.model.SalesOrderAllocation;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderAllocationRepository;
import com.ims.partner.spi.CustomerProvisioningPort;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.spi.StockOperationsPort;
import com.ims.stock.spi.StockReadPort;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Turns an appointment into a paid, fulfilled sales order. Everything runs in one transaction, so a failure
 * at any step leaves no order, payment, or stock movement behind.
 */
@Service
public class AppointmentCheckoutService {

    /** Credits held on the shared walk-in record would belong to unrelated guests. */
    private static final Set<String> WALK_IN_PAYMENT_METHODS = Set.of("CASH", "CARD", "BANK_TRANSFER", "CHECK", "OTHER");

    public record CheckoutLine(
            @NotNull(message = "partId is required") UUID partId,
            @NotNull(message = "quantity is required")
            @Positive(message = "quantity must be > 0")
            @Digits(integer = 13, fraction = 4)
            BigDecimal quantity,
            @NotNull(message = "unitPrice is required")
            @PositiveOrZero(message = "unitPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitPrice,
            @PositiveOrZero @DecimalMax("100") @Digits(integer = 3, fraction = 4)
            BigDecimal discountPercent
    ) {}

    public record CheckoutPayment(
            @NotBlank(message = "method is required") @Size(max = 32) String method,
            @NotNull(message = "amount is required")
            @Positive(message = "amount must be > 0")
            @Digits(integer = 15, fraction = 2)
            BigDecimal amount,
            @Size(max = 128) String reference,
            UUID moneyAccountId
    ) {}

    /**
     * {@code customerId} and {@code saveAsClient} apply only to a walk-in appointment. {@code creditApprovalReason}
     * lets a user with the approval permission put the unpaid balance above the client's credit limit.
     */
    public record CheckoutCommand(
            UUID customerId,
            boolean saveAsClient,
            @Size(max = 50) List<@NotNull @Valid CheckoutLine> services,
            @Size(max = 50) List<@NotNull @Valid CheckoutLine> goods,
            @Size(max = 16) String discountType,
            @PositiveOrZero @Digits(integer = 13, fraction = 6) BigDecimal discountValue,
            @Size(max = 10) List<@NotNull @Valid CheckoutPayment> payments,
            @Size(max = 500) String creditApprovalReason
    ) {
        public CheckoutCommand {
            services = services != null ? services : List.of();
            goods = goods != null ? goods : List.of();
            payments = payments != null ? payments : List.of();
        }
    }

    public record CheckoutResult(
            AppointmentService.AppointmentView appointment,
            SalesOrderService.SalesOrderView order
    ) {}

    private record BillingCustomer(UUID id, boolean walkIn) {}

    private final AppointmentService appointmentService;
    private final SalesOrderService salesOrderService;
    private final SalesOrderAllocationRepository allocationRepository;
    private final CatalogReadPort catalogReadPort;
    private final StockReadPort stockReadPort;
    private final StockOperationsPort stockOperationsPort;
    private final CustomerProvisioningPort customerProvisioningPort;

    public AppointmentCheckoutService(
            AppointmentService appointmentService,
            SalesOrderService salesOrderService,
            SalesOrderAllocationRepository allocationRepository,
            CatalogReadPort catalogReadPort,
            StockReadPort stockReadPort,
            StockOperationsPort stockOperationsPort,
            CustomerProvisioningPort customerProvisioningPort
    ) {
        this.appointmentService = appointmentService;
        this.salesOrderService = salesOrderService;
        this.allocationRepository = allocationRepository;
        this.catalogReadPort = catalogReadPort;
        this.stockReadPort = stockReadPort;
        this.stockOperationsPort = stockOperationsPort;
        this.customerProvisioningPort = customerProvisioningPort;
    }

    @Transactional
    public CheckoutResult checkout(UUID appointmentId, CheckoutCommand cmd) {
        if (cmd.services().isEmpty() && cmd.goods().isEmpty()) {
            throw new ValidationException("Add at least one service or product to the bill.");
        }
        Appointment apt = appointmentService.lockForCheckout(appointmentId);
        Map<UUID, CatalogReadPort.PartSummary> parts = loadAndValidateItems(cmd, appointmentService.bookedPartIds(appointmentId));
        BillingCustomer customer = resolveCustomer(apt, cmd);
        if (customer.walkIn()) {
            requireDirectPayments(cmd.payments());
        } else {
            salesOrderService.lockCustomerCredit(customer.id());
        }

        UUID orderId = createOrder(apt, customer, cmd);
        salesOrderService.issueSalesOrder(orderId, SalesOrderService.CreditLimitCheck.BY_CALLER);
        if (!cmd.goods().isEmpty()) {
            shipGoods(orderId, parts);
        }
        if (!cmd.services().isEmpty()) {
            salesOrderService.deliverServices(orderId, SalesOrderService.CreditLimitCheck.BY_CALLER);
        }
        for (CheckoutPayment payment : cmd.payments()) {
            salesOrderService.recordPayment(orderId, new SalesOrderService.RecordSalesOrderPaymentCommand(
                    payment.amount(), payment.method(), null, null, payment.reference(), null, null,
                    payment.moneyAccountId()));
        }

        SalesOrderService.SalesOrderView order = salesOrderService.getSalesOrder(orderId);
        if (customer.walkIn() && order.balanceDue().signum() > 0) {
            throw new BusinessRuleException("WALK_IN_MUST_PAY_IN_FULL",
                    "A walk-in guest must pay in full. The remaining balance is " + order.currency() + " "
                            + order.balanceDue().toPlainString() + ".");
        }
        salesOrderService.checkCreditLimit(orderId, cmd.creditApprovalReason());
        order = salesOrderService.getSalesOrder(orderId);
        return new CheckoutResult(
                appointmentService.completeCheckout(apt, orderId, order.reference(), customer.walkIn() ? null : customer.id()),
                order
        );
    }

    /** A service that is already booked stays billable even if it was later deactivated or taken off sale. */
    private Map<UUID, CatalogReadPort.PartSummary> loadAndValidateItems(CheckoutCommand cmd, Set<UUID> booked) {
        Map<UUID, CatalogReadPort.PartSummary> parts = catalogReadPort.getPartSummaries(
                Stream.concat(cmd.services().stream(), cmd.goods().stream())
                        .map(CheckoutLine::partId).collect(Collectors.toSet()));
        for (CheckoutLine line : cmd.services()) {
            CatalogReadPort.PartSummary part = requirePart(parts, line);
            if (!part.isService()) {
                throw new ValidationException("'" + part.name() + "' is a product and must be listed under goods.");
            }
            if (!booked.contains(part.id())) {
                requireForSale(part);
            }
        }
        for (CheckoutLine line : cmd.goods()) {
            CatalogReadPort.PartSummary part = requirePart(parts, line);
            if (part.isService()) {
                throw new ValidationException("'" + part.name() + "' is a service and must be listed under services.");
            }
            requireForSale(part);
            if (part.trackable()) {
                throw new BusinessRuleException("SERIAL_SELECTION_REQUIRED",
                        "'" + part.name() + "' is tracked by serial number. Sell it from a sales order to choose the unit.");
            }
        }
        return parts;
    }

    private static CatalogReadPort.PartSummary requirePart(
            Map<UUID, CatalogReadPort.PartSummary> parts, CheckoutLine line
    ) {
        CatalogReadPort.PartSummary part = parts.get(line.partId());
        if (part == null) {
            throw new ResourceNotFoundException("Item not found: " + line.partId());
        }
        return part;
    }

    private static void requireForSale(CatalogReadPort.PartSummary part) {
        if (!part.active() || !part.salable()) {
            throw new BusinessRuleException("ITEM_NOT_FOR_SALE", "'" + part.name() + "' is inactive or not for sale.");
        }
    }

    private BillingCustomer resolveCustomer(Appointment apt, CheckoutCommand cmd) {
        if (cmd.saveAsClient() && (cmd.customerId() != null || apt.getCustomerId() != null)) {
            throw new ValidationException("Only an unregistered guest can be saved as a new client.");
        }
        UUID customerId;
        if (apt.getCustomerId() != null) {
            if (cmd.customerId() != null && !cmd.customerId().equals(apt.getCustomerId())) {
                throw new ValidationException("The bill must belong to the client on the appointment.");
            }
            customerId = apt.getCustomerId();
        } else if (cmd.customerId() != null) {
            customerId = cmd.customerId();
        } else if (cmd.saveAsClient()) {
            customerId = customerProvisioningPort.createCustomer(apt.getGuestName(), apt.getGuestPhone());
        } else {
            return new BillingCustomer(customerProvisioningPort.ensureWalkInCustomer(), true);
        }
        return new BillingCustomer(customerId, customerProvisioningPort.isWalkInCustomer(customerId));
    }

    private static void requireDirectPayments(List<CheckoutPayment> payments) {
        for (CheckoutPayment payment : payments) {
            if (!WALK_IN_PAYMENT_METHODS.contains(payment.method().trim().toUpperCase(Locale.ROOT))) {
                throw new ValidationException("Customer credit cannot be used for a walk-in guest.");
            }
        }
    }

    private UUID createOrder(Appointment apt, BillingCustomer customer, CheckoutCommand cmd) {
        String reference = apt.getReference();
        String description = "Appointment " + reference;
        if (customer.walkIn() && apt.getGuestName() != null) {
            reference += " (" + apt.getGuestName() + ")";
            description += " for walk-in guest " + apt.getGuestName()
                    + (apt.getGuestPhone() != null ? ", " + apt.getGuestPhone() : "");
        }
        UUID orderId = salesOrderService.createSalesOrder(new SalesOrderService.CreateSalesOrderCommand(
                customer.id(), reference.substring(0, Math.min(reference.length(), 128)), description,
                null, null, null, null, null, null, null)).id();

        for (CheckoutLine line : cmd.services()) {
            salesOrderService.addBookedServiceLine(orderId, toLineCommand(line));
        }
        for (CheckoutLine line : cmd.goods()) {
            salesOrderService.addLineItem(orderId, toLineCommand(line));
        }
        if (cmd.discountType() != null || cmd.discountValue() != null) {
            salesOrderService.updateOrderDiscount(orderId,
                    new SalesOrderService.UpdateSalesOrderDiscountCommand(cmd.discountType(), cmd.discountValue()));
        }
        return orderId;
    }

    private static SalesOrderService.AddSalesOrderLineCommand toLineCommand(CheckoutLine line) {
        return new SalesOrderService.AddSalesOrderLineCommand(
                line.partId(), line.quantity(), line.unitPrice(), null, line.discountPercent(), null, null);
    }

    /** Takes the oldest free stock first and ships it in one shipment. */
    private void shipGoods(UUID orderId, Map<UUID, CatalogReadPort.PartSummary> parts) {
        // Parts are locked in a fixed order so that two checkouts cannot block each other.
        TreeMap<UUID, List<SalesOrderService.SalesOrderLineView>> linesByPart = salesOrderService.getSalesOrder(orderId)
                .lines().stream()
                .filter(l -> !parts.get(l.partId()).isService())
                .collect(Collectors.groupingBy(
                        SalesOrderService.SalesOrderLineView::partId, TreeMap::new, Collectors.toList()));

        UUID shipmentId = salesOrderService.createShipment(orderId, null).id();
        linesByPart.forEach((partId, lines) -> allocateFifo(orderId, shipmentId, parts.get(partId), lines));
        salesOrderService.completeShipment(orderId, shipmentId, null, SalesOrderService.CreditLimitCheck.BY_CALLER);
    }

    private void allocateFifo(
            UUID orderId, UUID shipmentId, CatalogReadPort.PartSummary part,
            List<SalesOrderService.SalesOrderLineView> lines
    ) {
        List<StockReadPort.StockItemSnapshot> candidates = stockOperationsPort.lockAvailableFifoForUpdate(part.id());
        StockReadPort.StockSummaryView summary = stockReadPort.getStockSummariesForParts(List.of(part.id())).get(part.id());
        BigDecimal available = summary != null ? summary.availableStock().max(BigDecimal.ZERO) : BigDecimal.ZERO;
        Map<UUID, BigDecimal> reserved = allocationRepository.findByStockItemIdInAndShippedFalse(
                        candidates.stream().map(StockReadPort.StockItemSnapshot::id).toList()).stream()
                .collect(Collectors.groupingBy(SalesOrderAllocation::getStockItemId,
                        Collectors.reducing(BigDecimal.ZERO, SalesOrderAllocation::getQuantity, BigDecimal::add)));
        BigDecimal free = candidates.stream()
                .map(i -> i.quantity().subtract(reserved.getOrDefault(i.id(), BigDecimal.ZERO)).max(BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .min(available);
        BigDecimal required = lines.stream()
                .map(SalesOrderService.SalesOrderLineView::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (required.compareTo(free) > 0) {
            throw new BusinessRuleException("INSUFFICIENT_STOCK", "Not enough stock of '" + part.name() + "'. Available: "
                    + free.stripTrailingZeros().toPlainString() + " " + part.unit() + ".");
        }

        for (SalesOrderService.SalesOrderLineView line : lines) {
            BigDecimal needed = line.quantity();
            for (StockReadPort.StockItemSnapshot item : candidates) {
                if (needed.signum() <= 0) break;
                BigDecimal unreserved = item.quantity().subtract(reserved.getOrDefault(item.id(), BigDecimal.ZERO));
                if (unreserved.signum() <= 0) continue;
                BigDecimal take = needed.min(unreserved);
                salesOrderService.allocateStock(orderId, new SalesOrderService.AllocateSalesStockCommand(
                        line.id(), shipmentId, item.id(), take));
                reserved.merge(item.id(), take, BigDecimal::add);
                needed = needed.subtract(take);
            }
        }
    }
}
