package com.ims.purchasing.infrastructure.adapter;

import com.ims.accounting.spi.DataReviewSource;
import com.ims.accounting.spi.DataReviewType;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditCategory;
import com.ims.common.audit.AuditEntityType;
import com.ims.purchasing.application.PurchaseOrderService;
import com.ims.purchasing.application.PurchaseReturnOrderService;
import com.ims.purchasing.domain.model.PurchaseOrder;
import com.ims.purchasing.domain.model.PurchaseOrderExtraLine;
import com.ims.purchasing.domain.model.PurchaseOrderLineItem;
import com.ims.purchasing.domain.model.PurchaseReturnLineItem;
import com.ims.purchasing.domain.model.PurchaseReturnOrder;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderExtraLineRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnOrderRepository;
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
public class PurchasingDataReviewSource implements DataReviewSource {

    private static final String CANCELLED = "CANCELLED";

    private final PurchaseOrderService orderService;
    private final PurchaseReturnOrderService returnService;
    private final PurchaseOrderRepository orderRepository;
    private final PurchaseOrderLineItemRepository lineRepository;
    private final PurchaseOrderExtraLineRepository extraLineRepository;
    private final PurchaseReturnOrderRepository returnRepository;
    private final PurchaseReturnLineItemRepository returnLineRepository;
    private final CatalogReadPort catalogReadPort;

    public PurchasingDataReviewSource(
            PurchaseOrderService orderService,
            PurchaseReturnOrderService returnService,
            PurchaseOrderRepository orderRepository,
            PurchaseOrderLineItemRepository lineRepository,
            PurchaseOrderExtraLineRepository extraLineRepository,
            PurchaseReturnOrderRepository returnRepository,
            PurchaseReturnLineItemRepository returnLineRepository,
            CatalogReadPort catalogReadPort
    ) {
        this.orderService = orderService;
        this.returnService = returnService;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.extraLineRepository = extraLineRepository;
        this.returnRepository = returnRepository;
        this.returnLineRepository = returnLineRepository;
        this.catalogReadPort = catalogReadPort;
    }

    @Override
    public Set<DataReviewType> types() {
        return Set.of(DataReviewType.CANCELLED_PURCHASE_ORDER, DataReviewType.PURCHASE_LINE_PRICE,
                DataReviewType.PURCHASE_EXTRA_PRICE, DataReviewType.SUPPLIER_RETURN_PRICE,
                DataReviewType.PURCHASE_PAYMENT_STATUS);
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
            case CANCELLED_PURCHASE_ORDER -> describeCancelled(ids);
            case PURCHASE_PAYMENT_STATUS -> describeOrders(ids);
            case PURCHASE_LINE_PRICE -> describeLines(ids);
            case PURCHASE_EXTRA_PRICE -> describeExtraLines(ids);
            default -> describeReturnLines(ids);
        };
    }

    private Map<UUID, Details> describeCancelled(Collection<UUID> ids) {
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (PurchaseOrder po : orderRepository.findAllById(ids)) {
            if (!CANCELLED.equals(po.getStatus())) {
                continue;
            }
            var view = orderService.getPurchaseOrder(po.getId());
            BigDecimal received = view.lines().stream()
                    .map(l -> Money.amount(l.received(), l.effectiveUnitPrice()))
                    .reduce(view.extraLinesTotal(), BigDecimal::add);
            result.put(po.getId(), order(view, received));
        }
        return result;
    }

    private Map<UUID, Details> describeOrders(Collection<UUID> ids) {
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (UUID id : ids) {
            var view = orderService.getPurchaseOrder(id);
            result.put(id, order(view, view.balanceDue()));
        }
        return result;
    }

    private static Details order(PurchaseOrderService.PurchaseOrderView view, BigDecimal amount) {
        return new Details(AuditCategory.PURCHASING, AuditEntityType.PURCHASE_ORDER, view.id(), view.reference(),
                view.supplierName(), null, null, amount, view.currency());
    }

    private Map<UUID, Details> describeLines(Collection<UUID> ids) {
        List<PurchaseOrderLineItem> lines = lineRepository.findAllById(ids).stream()
                .filter(l -> l.getUnitPrice().signum() == 0).toList();
        Map<UUID, PurchaseOrder> orders = activeOrders(lines.stream().map(PurchaseOrderLineItem::getPurchaseOrderId).toList());
        var parts = catalogReadPort.getPartSummaries(lines.stream().map(PurchaseOrderLineItem::getPartId).distinct().toList());
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (PurchaseOrderLineItem line : lines) {
            PurchaseOrder po = orders.get(line.getPurchaseOrderId());
            if (po != null) {
                result.put(line.getId(), new Details(AuditCategory.PURCHASING, AuditEntityType.PURCHASE_ORDER, po.getId(),
                        po.getReference(), describe(parts.get(line.getPartId())), line.getQuantity(), line.getUnitPrice(),
                        null, po.getCurrency()));
            }
        }
        return result;
    }

    private Map<UUID, Details> describeExtraLines(Collection<UUID> ids) {
        List<PurchaseOrderExtraLine> lines = extraLineRepository.findAllById(ids).stream()
                .filter(l -> l.getUnitPrice().signum() == 0).toList();
        Map<UUID, PurchaseOrder> orders = activeOrders(lines.stream().map(PurchaseOrderExtraLine::getPurchaseOrderId).toList());
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (PurchaseOrderExtraLine line : lines) {
            PurchaseOrder po = orders.get(line.getPurchaseOrderId());
            if (po != null) {
                result.put(line.getId(), new Details(AuditCategory.PURCHASING, AuditEntityType.PURCHASE_ORDER, po.getId(),
                        po.getReference(), line.getDescription(), line.getQuantity(), line.getUnitPrice(),
                        null, po.getCurrency()));
            }
        }
        return result;
    }

    private Map<UUID, Details> describeReturnLines(Collection<UUID> ids) {
        List<PurchaseReturnLineItem> lines = returnLineRepository.findAllById(ids).stream()
                .filter(l -> l.getUnitDebitPrice().signum() == 0).toList();
        Map<UUID, PurchaseReturnOrder> returns = returnRepository
                .findAllById(lines.stream().map(PurchaseReturnLineItem::getPurchaseReturnOrderId).distinct().toList()).stream()
                .filter(r -> !CANCELLED.equals(r.getStatus()))
                .collect(Collectors.toMap(PurchaseReturnOrder::getId, Function.identity()));
        var parts = catalogReadPort.getPartSummaries(lines.stream().map(PurchaseReturnLineItem::getPartId).distinct().toList());
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (PurchaseReturnLineItem line : lines) {
            PurchaseReturnOrder rtv = returns.get(line.getPurchaseReturnOrderId());
            if (rtv != null) {
                result.put(line.getId(), new Details(AuditCategory.PURCHASING, AuditEntityType.PURCHASE_RETURN_ORDER, rtv.getId(),
                        rtv.getReference(), describe(parts.get(line.getPartId())), line.getQuantity(), line.getUnitDebitPrice(),
                        null, rtv.getCurrency()));
            }
        }
        return result;
    }

    private Map<UUID, PurchaseOrder> activeOrders(Collection<UUID> orderIds) {
        return orderRepository.findAllById(Set.copyOf(orderIds)).stream()
                .filter(po -> !CANCELLED.equals(po.getStatus()))
                .collect(Collectors.toMap(PurchaseOrder::getId, Function.identity()));
    }

    private static String describe(CatalogReadPort.PartSummary part) {
        return part == null ? null : part.ipn() + " \u00b7 " + part.name();
    }

    @Override
    public void correct(DataReviewType type, UUID id, BigDecimal price, String reason) {
        switch (type) {
            case CANCELLED_PURCHASE_ORDER -> orderService.restoreCancelledOrder(id, reason);
            case PURCHASE_PAYMENT_STATUS -> orderService.recalculatePaymentStatus(id, reason);
            case PURCHASE_LINE_PRICE -> orderService.enterMissingLinePrice(
                    lineRepository.findById(id).orElseThrow().getPurchaseOrderId(), id, price, reason);
            case PURCHASE_EXTRA_PRICE -> orderService.enterMissingExtraPrice(
                    extraLineRepository.findById(id).orElseThrow().getPurchaseOrderId(), id, price, reason);
            default -> returnService.enterMissingLinePrice(
                    returnLineRepository.findById(id).orElseThrow().getPurchaseReturnOrderId(), id, price, reason);
        }
    }
}
