package com.ims.purchasing.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.common.time.BusinessDateService;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.purchasing.domain.model.PurchaseOrder;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderExtraLineRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderPaymentRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnOrderRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseReturnSettlementRepository;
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
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PurchaseOrderServiceTest {

    @Mock private PurchaseOrderRepository poRepository;
    @Mock private PurchaseOrderLineItemRepository lineRepository;
    @Mock private PurchaseOrderExtraLineRepository extraLineRepository;
    @Mock private PurchaseOrderPaymentRepository paymentRepository;
    @Mock private PurchaseReturnSettlementRepository rtvSettlementRepository;
    @Mock private PurchaseReturnOrderRepository rtvRepository;
    @Mock private PartnerReadPort partnerReadPort;
    @Mock private CurrencyConversionPort currencyConversionPort;
    @Mock private CatalogReadPort catalogReadPort;
    @Mock private StockReadPort stockReadPort;
    @Mock private StockOperationsPort stockOperationsPort;
    @Mock private ReferenceSequenceService sequenceService;
    @Mock private EntitlementFacade entitlementFacade;
    @Mock private AuditRecorder auditRecorder;
    @Mock private BusinessDateService businessDates;
    @Mock private OutboxWriter outboxWriter;

    @InjectMocks
    private PurchaseOrderService service;

    @Test
    void createPurchaseOrderValidatesSupplierAndPersistsPendingOrder() {
        when(businessDates.today()).thenReturn(LocalDate.of(2026, 12, 31));
        assertThatThrownBy(() -> service.createPurchaseOrder(
                new PurchaseOrderService.CreatePurchaseOrderCommand(null, null, null, null, null, null, null, null, null, null, null, null, null, false)))
                .isInstanceOf(ValidationException.class);

        UUID nonSupplierId = UUID.randomUUID();
        when(partnerReadPort.requireCompanySummary(nonSupplierId)).thenReturn(
                new PartnerReadPort.CompanySummary(nonSupplierId, "Cust", "C1", "USD", false, false, true, false, true, "NET_30", null, false, null, false)
        );
        assertThatThrownBy(() -> service.createPurchaseOrder(
                new PurchaseOrderService.CreatePurchaseOrderCommand(nonSupplierId, null, null, null, null, null, null, null, null, null, null, null, null, false)))
                .isInstanceOf(BusinessRuleException.class);

        UUID supId = UUID.randomUUID();
        var sup = new PartnerReadPort.CompanySummary(supId, "DigiKey", "DK", "USD", true, false, false, false, true, "NET_30", null, false, null, false);
        when(partnerReadPort.requireCompanySummary(supId)).thenReturn(sup);
        when(sequenceService.nextReference("PO")).thenReturn("PO-0001");
        when(currencyConversionPort.getTenantBaseCurrency()).thenReturn("USD");
        when(poRepository.saveAndFlush(any(PurchaseOrder.class))).thenAnswer(inv -> {
            PurchaseOrder po = inv.getArgument(0);
            po.setId(UUID.randomUUID());
            po.setCreatedAt(Instant.now());
            po.setUpdatedAt(Instant.now());
            return po;
        });

        PurchaseOrderService.PurchaseOrderView view = service.createPurchaseOrder(
                new PurchaseOrderService.CreatePurchaseOrderCommand(supId, "REF-1", "Batch", "USD", null, null, "notes", null, null, null, null, null, null, false)
        );
        assertThat(view.reference()).isEqualTo("PO-0001");
        assertThat(view.status()).isEqualTo("PENDING");
        verify(auditRecorder).record(any());

        PurchaseOrder cancelled = new PurchaseOrder();
        cancelled.setId(view.id());
        cancelled.setStatus("CANCELLED");
        when(poRepository.findByIdForUpdate(view.id())).thenReturn(Optional.of(cancelled));
        assertThatThrownBy(() -> service.updatePaymentTerms(view.id(), new PurchaseOrderService.UpdatePurchaseOrderPaymentTermsCommand("NET_15", null)))
                .isInstanceOf(ConflictException.class);

        PurchaseOrder pending = new PurchaseOrder();
        pending.setId(view.id());
        pending.setReference("PO-0001");
        pending.setSupplierId(supId);
        pending.setStatus("PENDING");
        pending.setCurrency("USD");
        pending.setDiscountType("NONE");
        pending.setDiscountValue(BigDecimal.ZERO);
        pending.setPaymentStatus("UNPAID");
        pending.setPaymentTerms("NET_30");
        pending.setCreatedAt(Instant.now());
        pending.setUpdatedAt(Instant.now());
        when(poRepository.findByIdForUpdate(view.id())).thenReturn(Optional.of(pending));
        when(partnerReadPort.getCompanySummaries(any())).thenReturn(Map.of(supId, sup));

        PurchaseOrderService.PurchaseOrderView updated = service.updatePaymentTerms(
                view.id(), new PurchaseOrderService.UpdatePurchaseOrderPaymentTermsCommand("NET_15", null)
        );
        assertThat(updated.paymentTerms()).isEqualTo("NET_15");
    }
}
