package com.ims.fulfillment.infrastructure.adapter;

import com.ims.accounting.spi.BalanceSource;
import com.ims.fulfillment.application.ReturnOrderService;
import com.ims.fulfillment.application.SalesOrderService;
import com.ims.fulfillment.domain.model.CustomerPaymentReceipt;
import com.ims.fulfillment.domain.model.ReturnOrder;
import com.ims.fulfillment.domain.model.SalesOrder;
import com.ims.fulfillment.infrastructure.persistence.CustomerPaymentReceiptRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderSettlementRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderPaymentRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderRepository;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.shared.AmountById;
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

/** Sales orders, customer receipts, and customer returns. */
@Component
public class FulfillmentBalanceSource implements BalanceSource {

    private static final String CANCELLED = "CANCELLED";

    private final SalesOrderService orderService;
    private final ReturnOrderService returnService;
    private final SalesOrderRepository orderRepository;
    private final SalesOrderLineItemRepository lineRepository;
    private final SalesOrderPaymentRepository paymentRepository;
    private final CustomerPaymentReceiptRepository receiptRepository;
    private final ReturnOrderRepository returnRepository;
    private final ReturnOrderLineItemRepository returnLineRepository;
    private final ReturnOrderSettlementRepository settlementRepository;
    private final CurrencyConversionPort currency;

    public FulfillmentBalanceSource(SalesOrderService orderService, ReturnOrderService returnService,
                                    SalesOrderRepository orderRepository, SalesOrderLineItemRepository lineRepository,
                                    SalesOrderPaymentRepository paymentRepository, CustomerPaymentReceiptRepository receiptRepository,
                                    ReturnOrderRepository returnRepository, ReturnOrderLineItemRepository returnLineRepository,
                                    ReturnOrderSettlementRepository settlementRepository, CurrencyConversionPort currency) {
        this.orderService = orderService;
        this.returnService = returnService;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.paymentRepository = paymentRepository;
        this.receiptRepository = receiptRepository;
        this.returnRepository = returnRepository;
        this.returnLineRepository = returnLineRepository;
        this.settlementRepository = settlementRepository;
        this.currency = currency;
    }

    @Override
    public void prepare() {
        orderService.recordMissingRevenue();
        returnService.recordMissingAmounts();
    }

    @Override
    public List<Balance> balances() {
        List<Balance> result = new ArrayList<>();
        Map<UUID, BigDecimal> orders = orderBalances();
        for (SalesOrder so : orderRepository.findByStatusNot(CANCELLED)) {
            add(result, new Balance(Kind.SALES_ORDER, Money.round(orders.get(so.getId())), so.getCustomerId(), so.getId(),
                    so.getReference(), so.getDueDate()));
        }
        for (CustomerPaymentReceipt r : unusedReceipts()) {
            add(result, new Balance(Kind.CUSTOMER_RECEIPT, Money.round(r.getUnappliedAmount()).negate(), r.getCustomerId(), r.getId(),
                    r.getReceiptNumber(), null));
        }
        Map<UUID, BigDecimal> credits = returnCredits();
        for (ReturnOrder ro : returnRepository.findByStatusNot(CANCELLED)) {
            BigDecimal credit = credits.getOrDefault(ro.getId(), Money.ZERO)
                    .subtract(ro.getRecognizedFee() == null ? BigDecimal.ZERO : ro.getRecognizedFee());
            add(result, new Balance(Kind.CUSTOMER_RETURN, Money.round(credit).negate(), ro.getCustomerId(), ro.getId(), ro.getReference(), null));
        }
        return result;
    }

    @Override
    public List<Blocker> blockers() {
        String base = currency.getTenantBaseCurrency();
        Set<UUID> open = balances().stream().map(Balance::documentId).collect(Collectors.toSet());
        List<String> references = new ArrayList<>();
        orderRepository.findByStatusNot(CANCELLED).stream()
                .filter(so -> !base.equalsIgnoreCase(so.getCurrency()) && (open.contains(so.getId()) || !"SHIPPED".equals(so.getStatus())))
                .forEach(so -> references.add(so.getReference()));
        unusedReceipts().stream().filter(r -> !base.equalsIgnoreCase(r.getCurrency())).forEach(r -> references.add(r.getReceiptNumber()));
        returnRepository.findByStatusNot(CANCELLED).stream()
                .filter(ro -> !base.equalsIgnoreCase(ro.getCurrency()) && (open.contains(ro.getId()) || !"COMPLETE".equals(ro.getStatus())))
                .forEach(ro -> references.add(ro.getReference()));
        return references.isEmpty() ? List.of() : List.of(new Blocker("SALES_IN_OTHER_CURRENCY",
                "These sales records are in another currency and are still open. Settle or cancel them first.", references));
    }

    private Map<UUID, BigDecimal> orderBalances() {
        Map<UUID, BigDecimal> result = new HashMap<>();
        lineRepository.sumDeliveredByOrder().forEach(a -> result.merge(a.id(), a.amount(), BigDecimal::add));
        paymentRepository.sumByOrder().forEach(a -> result.merge(a.id(), a.amount().negate(), BigDecimal::add));
        return result;
    }

    /** Credit for the goods received, plus extra payments, less refunds and credit already used. */
    private Map<UUID, BigDecimal> returnCredits() {
        Map<UUID, BigDecimal> result = new HashMap<>();
        for (List<AmountById> amounts : List.of(returnLineRepository.sumCreditByReturn(), settlementRepository.sumCreditChangeByReturn())) {
            amounts.forEach(a -> result.merge(a.id(), a.amount(), BigDecimal::add));
        }
        return result;
    }

    private List<CustomerPaymentReceipt> unusedReceipts() {
        return receiptRepository.findByVoidedFalseAndUnappliedAmountGreaterThanOrderByReceivedAtAsc(BigDecimal.ZERO);
    }

    private static void add(List<Balance> result, Balance balance) {
        if (balance.amount().signum() != 0) {
            result.add(balance);
        }
    }
}
