package com.ims.manufacturing.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.manufacturing.domain.model.BuildOrder;
import com.ims.manufacturing.infrastructure.persistence.BuildAllocationRepository;
import com.ims.manufacturing.infrastructure.persistence.BuildLineRepository;
import com.ims.manufacturing.infrastructure.persistence.BuildOrderRepository;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.spi.StockOperationsPort;
import com.ims.stock.spi.StockReadPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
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
class BuildServiceTest {

    @Mock private BuildOrderRepository buildOrderRepository;
    @Mock private BuildLineRepository buildLineRepository;
    @Mock private BuildAllocationRepository allocationRepository;
    @Mock private CatalogReadPort catalogReadPort;
    @Mock private StockReadPort stockReadPort;
    @Mock private StockOperationsPort stockOperationsPort;
    @Mock private ReferenceSequenceService sequenceService;
    @Mock private AuditRecorder auditRecorder;
    @Mock private OutboxWriter outboxWriter;

    @InjectMocks
    private BuildService service;

    @Test
    void maxBuildableQuantityComputesMinimumComponentRatio() {
        UUID asmId = UUID.randomUUID();
        UUID compId = UUID.randomUUID();
        when(catalogReadPort.requirePartSummary(asmId)).thenReturn(
                new CatalogReadPort.PartSummary(asmId, "ASM-1", "Board", "", "EA", "A", true, true, false, false, false, true, false)
        );
        when(catalogReadPort.listBomItems(asmId)).thenReturn(List.of(
                new CatalogReadPort.BomItemSummary(UUID.randomUUID(), compId, "R-1", "Res", "EA", false, new BigDecimal("4"), false, false, "R1")
        ));
        when(stockReadPort.getStockSummariesForParts(List.of(compId))).thenReturn(Map.of(
                compId, new StockReadPort.StockSummaryView(compId, new BigDecimal("25"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("25"), BigDecimal.ZERO, BigDecimal.ZERO)
        ));

        assertThat(service.getMaxBuildableQuantity(asmId)).isEqualByComparingTo("6");
    }

    @Test
    void createBuildOrderValidatesAssemblyQuantityAndStructuralLocation() {
        UUID partId = UUID.randomUUID();
        assertThatThrownBy(() -> service.createBuildOrder(
                new BuildService.CreateBuildOrderCommand(null, null, BigDecimal.ONE, null, null, null, null, null, false)))
                .isInstanceOf(ValidationException.class);

        when(catalogReadPort.requirePartSummary(partId)).thenReturn(
                new CatalogReadPort.PartSummary(partId, "R-1", "Res", "", "EA", "A", true, false, true, false, true, false, false)
        );
        assertThatThrownBy(() -> service.createBuildOrder(
                new BuildService.CreateBuildOrderCommand(partId, null, BigDecimal.ONE, null, null, null, null, null, false)))
                .isInstanceOf(BusinessRuleException.class);

        UUID locId = UUID.randomUUID();
        when(catalogReadPort.requirePartSummary(partId)).thenReturn(
                new CatalogReadPort.PartSummary(partId, "ASM-1", "Board", "", "EA", "A", true, true, false, false, false, true, false)
        );
        when(stockReadPort.requireLocation(locId)).thenReturn(
                new StockReadPort.LocationView(locId, "Zone", null, null, "z", "Zone", 0, "ZONE", true, false, null, 0L, Instant.now(), Instant.now())
        );
        assertThatThrownBy(() -> service.createBuildOrder(
                new BuildService.CreateBuildOrderCommand(partId, null, BigDecimal.ONE, null, null, locId, null, null, false)))
                .isInstanceOf(BusinessRuleException.class);
    }
}
