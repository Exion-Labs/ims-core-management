package com.ims.fulfillment.infrastructure.adapter;

import com.ims.accounting.spi.DataReviewSource;
import com.ims.accounting.spi.DataReviewType;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditCategory;
import com.ims.common.audit.AuditEntityType;
import com.ims.fulfillment.application.ReturnOrderService;
import com.ims.fulfillment.application.SalesOrderService;
import com.ims.fulfillment.domain.model.ReturnOrder;
import com.ims.fulfillment.domain.model.ReturnOrderLineItem;
import com.ims.fulfillment.domain.model.SalesOrder;
import com.ims.fulfillment.domain.model.SalesOrderLineItem;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderRepository;
import com.ims.shared.Money;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class FulfillmentDataReviewSource implements DataReviewSource {

    private static final String CANCELLED = "CANCELLED";

    private final SalesOrderService orderService;
    private final ReturnOrderService returnService;
    private final SalesOrderRepository orderRepository;
    private final SalesOrderLineItemRepository lineRepository;
    private final ReturnOrderRepository returnRepository;
    private final ReturnOrderLineItemRepository returnLineRepository;
    private final CatalogReadPort catalogReadPort;

    public FulfillmentDataReviewSource(
            SalesOrderService orderService,
            ReturnOrderService returnService,
            SalesOrderRepository orderRepository,
            SalesOrderLineItemRepository lineRepository,
            ReturnOrderRepository returnRepository,
            ReturnOrderLineItemRepository returnLineRepository,
            CatalogReadPort catalogReadPort
    ) {
        this.orderService = orderService;
        this.returnService = returnService;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.returnRepository = returnRepository;
        this.returnLineRepository = returnLineRepository;
        this.catalogReadPort = catalogReadPort;
    }

    @Override
    public Set<DataReviewType> types() {
        return Set.of(DataReviewType.CANCELLED_SALES_ORDER, DataReviewType.SALES_LINE_PRICE,
                DataReviewType.CUSTOMER_RETURN_PRICE, DataReviewType.SALES_PAYMENT_STATUS);
    }

    @Override
    public String requiredPermission() {
        return "ORDER:UPDATE";
    }

    @Override
    public List<UUID> detect(DataReviewType type) {
        return orderService.findPaymentStatusDifferences();
    }

    @Override
    public Map<UUID, Details> describe(DataReviewType type, Collection<UUID> ids) {
        return switch (type) {
            case CANCELLED_SALES_ORDER -> describeCancelled(ids);
            case SALES_PAYMENT_STATUS -> describeOrders(ids);
            case SALES_LINE_PRICE -> describeLines(ids);
            default -> describeReturnLines(ids);
        };
    }

    private Map<UUID, Details> describeCancelled(Collection<UUID> ids) {
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (SalesOrder so : orderRepository.findAllById(ids)) {
            if (!CANCELLED.equals(so.getStatus())) {
                continue;
            }
            var view = orderService.getSalesOrder(so.getId());
            BigDecimal shipped = view.lines().stream()
                    .filter(l -> l.effectiveUnitPrice() != null)
                    .map(l -> Money.amount(l.shipped(), l.effectiveUnitPrice()))
                    .reduce(Money.ZERO, BigDecimal::add);
            result.put(so.getId(), order(view, shipped));
        }
        return result;
    }

    private Map<UUID, Details> describeOrders(Collection<UUID> ids) {
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (UUID id : ids) {
            var view = orderService.getSalesOrder(id);
            result.put(id, order(view, view.balanceDue()));
        }
        return result;
    }

    private static Details order(SalesOrderService.SalesOrderView view, BigDecimal amount) {
        return new Details(AuditCategory.FULFILLMENT, AuditEntityType.SALES_ORDER, view.id(), view.reference(),
                view.customerName(), null, null, amount, view.currency());
    }

    private Map<UUID, Details> describeLines(Collection<UUID> ids) {
        List<SalesOrderLineItem> lines = lineRepository.findAllById(ids).stream()
                .filter(l -> l.getSalePrice() == null).toList();
        Map<UUID, SalesOrder> orders = orderRepository
                .findAllById(lines.stream().map(SalesOrderLineItem::getSalesOrderId).distinct().toList()).stream()
                .filter(so -> !CANCELLED.equals(so.getStatus()))
                .collect(Collectors.toMap(SalesOrder::getId, Function.identity()));
        var parts = catalogReadPort.getPartSummaries(lines.stream().map(SalesOrderLineItem::getPartId).distinct().toList());
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (SalesOrderLineItem line : lines) {
            SalesOrder so = orders.get(line.getSalesOrderId());
            if (so != null) {
                result.put(line.getId(), new Details(AuditCategory.FULFILLMENT, AuditEntityType.SALES_ORDER, so.getId(),
                        so.getReference(), describe(parts.get(line.getPartId())), line.getQuantity(), null, null,
                        line.getSalePriceCurrency() != null ? line.getSalePriceCurrency() : so.getCurrency()));
            }
        }
        return result;
    }

    private Map<UUID, Details> describeReturnLines(Collection<UUID> ids) {
        List<ReturnOrderLineItem> lines = returnLineRepository.findAllById(ids).stream()
                .filter(l -> l.getUnitCreditPrice().signum() == 0).toList();
        Map<UUID, ReturnOrder> returns = returnRepository
                .findAllById(lines.stream().map(ReturnOrderLineItem::getReturnOrderId).distinct().toList()).stream()
                .filter(r -> !CANCELLED.equals(r.getStatus()))
                .collect(Collectors.toMap(ReturnOrder::getId, Function.identity()));
        var parts = catalogReadPort.getPartSummaries(lines.stream().map(ReturnOrderLineItem::getPartId).distinct().toList());
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (ReturnOrderLineItem line : lines) {
            ReturnOrder ro = returns.get(line.getReturnOrderId());
            if (ro != null) {
                result.put(line.getId(), new Details(AuditCategory.FULFILLMENT, AuditEntityType.RETURN_ORDER, ro.getId(),
                        ro.getReference(), describe(parts.get(line.getPartId())), line.getQuantity(),
                        line.getUnitCreditPrice(), null, ro.getCurrency()));
            }
        }
        return result;
    }

    private static String describe(CatalogReadPort.PartSummary part) {
        return part == null ? null : part.ipn() + " \u00b7 " + part.name();
    }

    @Override
    public void correct(DataReviewType type, UUID id, BigDecimal price, String reason) {
        switch (type) {
            case CANCELLED_SALES_ORDER -> orderService.restoreCancelledOrder(id, reason);
            case SALES_PAYMENT_STATUS -> orderService.recalculatePaymentStatus(id, reason);
            case SALES_LINE_PRICE -> enterLinePrice(id, price, reason);
            default -> returnService.enterMissingLinePrice(
                    returnLineRepository.findById(id).orElseThrow().getReturnOrderId(), id, price, reason);
        }
    }

    /** A sales line has no price at all, so confirming that it was free saves a price of zero. */
    @Override
    public void keep(DataReviewType type, UUID id, String reason) {
        if (type == DataReviewType.SALES_LINE_PRICE) {
            enterLinePrice(id, BigDecimal.ZERO, reason);
        }
    }

    private void enterLinePrice(UUID lineId, BigDecimal price, String reason) {
        orderService.enterMissingLinePrice(
                lineRepository.findById(lineId).orElseThrow().getSalesOrderId(), lineId, price, reason);
    }
}
