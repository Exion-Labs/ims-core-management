package com.ims.purchasing.infrastructure.adapter;

import com.ims.accounting.spi.BalanceSource;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.purchasing.application.PurchaseOrderService;
import com.ims.purchasing.domain.model.PurchaseOrder;
import com.ims.purchasing.domain.model.PurchaseReturnLineItem;
import com.ims.purchasing.domain.model.PurchaseReturnOrder;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderExtraLineRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderPaymentRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnSettlementRepository;
import com.ims.shared.Money;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Purchase orders and supplier returns. */
@Component
public class PurchasingBalanceSource implements BalanceSource {

    private static final String CANCELLED = "CANCELLED";

    private final PurchaseOrderService orderService;
    private final PurchaseOrderRepository orderRepository;
    private final PurchaseOrderLineItemRepository lineRepository;
    private final PurchaseOrderExtraLineRepository extraLineRepository;
    private final PurchaseOrderPaymentRepository paymentRepository;
    private final PurchaseReturnOrderRepository returnRepository;
    private final PurchaseReturnLineItemRepository returnLineRepository;
    private final PurchaseReturnSettlementRepository settlementRepository;
    private final CurrencyConversionPort currency;

    public PurchasingBalanceSource(PurchaseOrderService orderService, PurchaseOrderRepository orderRepository,
                                   PurchaseOrderLineItemRepository lineRepository, PurchaseOrderExtraLineRepository extraLineRepository,
                                   PurchaseOrderPaymentRepository paymentRepository, PurchaseReturnOrderRepository returnRepository,
                                   PurchaseReturnLineItemRepository returnLineRepository,
                                   PurchaseReturnSettlementRepository settlementRepository, CurrencyConversionPort currency) {
        this.orderService = orderService;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.extraLineRepository = extraLineRepository;
        this.paymentRepository = paymentRepository;
        this.returnRepository = returnRepository;
        this.returnLineRepository = returnLineRepository;
        this.settlementRepository = settlementRepository;
        this.currency = currency;
    }

    @Override
    public void prepare() {
        orderService.recordMissingReceivedValue();
    }

    @Override
    public List<Balance> balances() {
        List<Balance> result = new ArrayList<>();
        Map<UUID, BigDecimal> orders = new HashMap<>();
        paymentRepository.sumByOrder().forEach(a -> orders.merge(a.id(), a.amount(), BigDecimal::add));
        lineRepository.sumReceivedByOrder().forEach(a -> orders.merge(a.id(), a.amount().negate(), BigDecimal::add));
        extraLineRepository.sumChargedByOrder().forEach(a -> orders.merge(a.id(), a.amount().negate(), BigDecimal::add));
        for (PurchaseOrder po : orderRepository.findByStatusNot(CANCELLED)) {
            add(result, new Balance(Kind.PURCHASE_ORDER, Money.round(orders.get(po.getId())), po.getSupplierId(), po.getId(),
                    po.getReference(), po.getDueDate()));
        }

        Map<UUID, BigDecimal> credits = new HashMap<>();
        for (PurchaseReturnLineItem line : returnLineRepository.findSent()) {
            credits.merge(line.getPurchaseReturnOrderId(), Money.amount(line.getQuantity(), line.getUnitDebitPrice())
                    .subtract(Money.amount(line.getReplacementReceivedQty(), line.getUnitDebitPrice())), BigDecimal::add);
        }
        settlementRepository.sumCreditChangeByReturn().forEach(a -> credits.merge(a.id(), a.amount(), BigDecimal::add));
        for (PurchaseReturnOrder rtv : returnRepository.findByStatusNot(CANCELLED)) {
            add(result, new Balance(Kind.SUPPLIER_RETURN, Money.round(credits.get(rtv.getId())), rtv.getSupplierId(), rtv.getId(),
                    rtv.getReference(), null));
        }
        return result;
    }

    @Override
    public List<Blocker> blockers() {
        String base = currency.getTenantBaseCurrency();
        Set<UUID> open = balances().stream().map(Balance::documentId).collect(Collectors.toSet());
        List<String> references = new ArrayList<>();
        orderRepository.findByStatusNot(CANCELLED).stream()
                .filter(po -> !base.equalsIgnoreCase(po.getCurrency()) && (open.contains(po.getId()) || !"COMPLETE".equals(po.getStatus())))
                .forEach(po -> references.add(po.getReference()));
        returnRepository.findByStatusNot(CANCELLED).stream()
                .filter(r -> !base.equalsIgnoreCase(r.getCurrency()) && (open.contains(r.getId()) || !"COMPLETE".equals(r.getStatus())))
                .forEach(r -> references.add(r.getReference()));
        return references.isEmpty() ? List.of() : List.of(new Blocker("PURCHASES_IN_OTHER_CURRENCY",
                "These purchase records are in another currency and are still open. Settle or cancel them first.", references));
    }

    private static void add(List<Balance> result, Balance balance) {
        if (balance.amount().signum() != 0) {
            result.add(balance);
        }
    }
}
