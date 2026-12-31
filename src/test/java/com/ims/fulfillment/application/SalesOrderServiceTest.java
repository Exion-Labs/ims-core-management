package com.ims.fulfillment.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.common.time.BusinessDateService;
import com.ims.fulfillment.domain.model.SalesOrder;
import com.ims.fulfillment.infrastructure.persistence.CustomerPaymentReceiptRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderRepository;
import com.ims.fulfillment.infrastructure.persistence.ReturnOrderSettlementRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderAllocationRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderPaymentRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderRepository;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderShipmentRepository;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.spi.StockOperationsPort;
import com.ims.stock.spi.StockReadPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalesOrderServiceTest {

    @Mock private SalesOrderRepository salesOrderRepository;
    @Mock private SalesOrderLineItemRepository lineItemRepository;
    @Mock private SalesOrderShipmentRepository shipmentRepository;
    @Mock private SalesOrderAllocationRepository allocationRepository;
    @Mock private SalesOrderPaymentRepository paymentRepository;
    @Mock private CustomerPaymentReceiptRepository receiptRepository;
    @Mock private ReturnOrderSettlementRepository rmaSettlementRepository;
    @Mock private ReturnOrderRepository returnOrderRepository;
    @Mock private PartnerReadPort partnerReadPort;
    @Mock private CurrencyConversionPort currencyConversionPort;
    @Mock private CatalogReadPort catalogReadPort;
    @Mock private StockReadPort stockReadPort;
    @Mock private StockOperationsPort stockOperationsPort;
    @Mock private ReferenceSequenceService sequenceService;
    @Mock private AuditRecorder auditRecorder;
    @Mock private BusinessDateService businessDates;
    @Mock private OutboxWriter outboxWriter;

    @InjectMocks
    private SalesOrderService service;

    @Test
    void createSalesOrderEnforcesCustomerRoleAndCreditHoldAndPersists() {
        when(businessDates.today()).thenReturn(LocalDate.of(2026, 12, 31));
        assertThatThrownBy(() -> service.createSalesOrder(
                new SalesOrderService.CreateSalesOrderCommand(null, null, null, null, null, null, null, null, null, null)))
                .isInstanceOf(ValidationException.class);

        UUID holdId = UUID.randomUUID();
        when(partnerReadPort.requireCompanySummary(holdId)).thenReturn(
                new PartnerReadPort.CompanySummary(holdId, "Held Co", "HC", "USD", false, false, true, false, true, "NET_15", null, true, "Overdue", false)
        );
        assertThatThrownBy(() -> service.createSalesOrder(
                new SalesOrderService.CreateSalesOrderCommand(holdId, null, null, null, null, null, null, null, null, null)))
                .isInstanceOf(BusinessRuleException.class);

        UUID custId = UUID.randomUUID();
        var cust = new PartnerReadPort.CompanySummary(custId, "Acme", "ACME", "USD", false, false, true, false, true, "NET_30", null, false, null, false);
        when(partnerReadPort.requireCompanySummary(custId)).thenReturn(cust);
        when(sequenceService.nextReference("SO")).thenReturn("SO-0001");
        when(currencyConversionPort.getTenantBaseCurrency()).thenReturn("USD");
        when(partnerReadPort.getCompanySummaries(any())).thenReturn(Map.of(custId, cust));
        when(salesOrderRepository.saveAndFlush(any(SalesOrder.class))).thenAnswer(inv -> {
            SalesOrder so = inv.getArgument(0);
            so.setId(UUID.randomUUID());
            so.setCreatedAt(Instant.now());
            so.setUpdatedAt(Instant.now());
            return so;
        });

        SalesOrderService.SalesOrderView view = service.createSalesOrder(
                new SalesOrderService.CreateSalesOrderCommand(custId, "PO-99", "Order", null, null, null, null, null, null, null)
        );
        assertThat(view.reference()).isEqualTo("SO-0001");
        assertThat(view.paymentTerms()).isEqualTo("NET_30");
        verify(auditRecorder).record(any());

        SalesOrder cancelled = new SalesOrder();
        cancelled.setId(view.id());
        cancelled.setStatus("CANCELLED");
        when(salesOrderRepository.findByIdForUpdate(view.id())).thenReturn(Optional.of(cancelled));
        assertThatThrownBy(() -> service.updatePaymentTerms(view.id(), new SalesOrderService.UpdateSalesOrderPaymentTermsCommand("NET_15", null)))
                .isInstanceOf(ConflictException.class);
    }
}
