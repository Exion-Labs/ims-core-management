package com.ims.fulfillment.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.fulfillment.domain.model.TransferOrder;
import com.ims.fulfillment.infrastructure.persistence.TransferOrderLineItemRepository;
import com.ims.fulfillment.infrastructure.persistence.TransferOrderRepository;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.spi.StockOperationsPort;
import com.ims.stock.spi.StockReadPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TransferOrderServiceTest {

    @Mock
    private TransferOrderRepository transferOrderRepository;

    @Mock
    private TransferOrderLineItemRepository lineItemRepository;

    @Mock
    private StockReadPort stockReadPort;

    @Mock
    private StockOperationsPort stockOperationsPort;

    @Mock
    private CatalogReadPort catalogReadPort;

    @Mock
    private ReferenceSequenceService sequenceService;

    @Mock
    private AuditRecorder auditRecorder;

    @Mock
    private OutboxWriter outboxWriter;

    @InjectMocks
    private TransferOrderService service;

    private StockReadPort.LocationView loc(UUID id, String name, String path, String type, boolean structural) {
        return new StockReadPort.LocationView(
                id, name, null, null, path, path, 0, type, structural, false, null, 0L, Instant.now(), Instant.now()
        );
    }

    @Test
    void createTransferOrderValidatesLocationsAndPersists() {
        UUID srcId = UUID.randomUUID();
        UUID destId = UUID.randomUUID();

        assertThatThrownBy(() -> service.createTransferOrder(
                new TransferOrderService.CreateTransferOrderCommand(null, destId, null, null, null)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.createTransferOrder(
                new TransferOrderService.CreateTransferOrderCommand(srcId, srcId, null, null, null)))
                .isInstanceOf(BusinessRuleException.class);

        when(stockReadPort.requireLocation(srcId)).thenReturn(loc(srcId, "WH1", "WH1", "WAREHOUSE", false));
        when(stockReadPort.requireLocation(destId)).thenReturn(loc(destId, "Zone", "Zone", "ZONE", true));
        assertThatThrownBy(() -> service.createTransferOrder(
                new TransferOrderService.CreateTransferOrderCommand(srcId, destId, null, null, null)))
                .isInstanceOf(BusinessRuleException.class);

        when(stockReadPort.requireLocation(destId)).thenReturn(loc(destId, "Bin 2", "WH2/Bin 2", "BIN", false));
        when(sequenceService.nextReference("TRF")).thenReturn("TRF-0001");
        when(transferOrderRepository.saveAndFlush(any(TransferOrder.class))).thenAnswer(inv -> {
            TransferOrder to = inv.getArgument(0);
            to.setId(UUID.randomUUID());
            to.setCreatedAt(Instant.now());
            to.setUpdatedAt(Instant.now());
            return to;
        });
        when(stockReadPort.getLocations(any())).thenReturn(Map.of(
                srcId, loc(srcId, "WH1", "WH1", "WAREHOUSE", false),
                destId, loc(destId, "Bin 2", "WH2/Bin 2", "BIN", false)
        ));
        when(lineItemRepository.findByTransferOrderIdOrderByCreatedAtAsc(any())).thenReturn(List.of());

        TransferOrderService.TransferOrderView view = service.createTransferOrder(
                new TransferOrderService.CreateTransferOrderCommand(srcId, destId, "Restock", null, "urgent")
        );
        assertThat(view.reference()).isEqualTo("TRF-0001");
        assertThat(view.status()).isEqualTo("PENDING");
        verify(auditRecorder).record(any());
    }
}
