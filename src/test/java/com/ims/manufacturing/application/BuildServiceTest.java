package com.ims.manufacturing.application;

import com.ims.accounting.spi.BooksPort;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.outbox.OutboxWriter;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.manufacturing.domain.model.BuildAllocation;
import com.ims.manufacturing.domain.model.BuildLine;
import com.ims.manufacturing.domain.model.BuildOrder;
import com.ims.manufacturing.infrastructure.persistence.BuildAllocationRepository;
import com.ims.manufacturing.infrastructure.persistence.BuildLineRepository;
import com.ims.manufacturing.infrastructure.persistence.BuildOrderRepository;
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
    @Mock private BooksPort books;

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

    @Test
    void startBuildAndAllocateStockTransitionStatusAndRecordAudit() {
        UUID buildId = UUID.randomUUID();
        UUID partId = UUID.randomUUID();
        UUID lineId = UUID.randomUUID();
        UUID subPartId = UUID.randomUUID();
        UUID stockItemId = UUID.randomUUID();

        BuildOrder build = new BuildOrder();
        build.setId(buildId);
        build.setReference("BO-0001");
        build.setPartId(partId);
        build.setQuantity(new BigDecimal("2"));
        build.setCompleted(BigDecimal.ZERO);
        build.setStatus(BuildOrder.Status.PENDING.name());

        when(buildOrderRepository.findByIdForUpdate(buildId)).thenReturn(java.util.Optional.of(build));
        when(buildOrderRepository.saveAndFlush(any(BuildOrder.class))).thenAnswer(inv -> inv.getArgument(0));
        when(catalogReadPort.getPartSummaries(any())).thenReturn(Map.of(
                partId, new CatalogReadPort.PartSummary(partId, "ASM-1", "Board", "", "EA", "A", true, true, false, false, false, true, false),
                subPartId, new CatalogReadPort.PartSummary(subPartId, "R-1", "Res", "", "EA", "A", true, false, true, false, true, false, false)
        ));
        when(buildLineRepository.findByBuildOrderIdOrderByCreatedAtAsc(buildId)).thenReturn(List.of());
        when(allocationRepository.findByBuildOrderIdOrderByCreatedAtAsc(buildId)).thenReturn(List.of());

        BuildService.BuildOrderView started = service.startBuild(buildId);
        assertThat(started.status()).isEqualTo("PRODUCTION");

        // Starting an already PRODUCTION build fails with ConflictException
        assertThatThrownBy(() -> service.startBuild(buildId)).isInstanceOf(ConflictException.class);

        BuildLine line = new BuildLine();
        line.setId(lineId);
        line.setBuildOrderId(buildId);
        line.setSubPartId(subPartId);
        line.setQuantity(new BigDecimal("10"));
        line.setConsumed(BigDecimal.ZERO);

        when(buildLineRepository.findByIdAndBuildOrderIdForUpdate(lineId, buildId)).thenReturn(java.util.Optional.of(line));
        when(stockOperationsPort.lockStockItemForUpdate(stockItemId)).thenReturn(
                new StockReadPort.StockItemSnapshot(stockItemId, subPartId, null, null, new BigDecimal("20"), null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, "OK", true, null, null, true)
        );
        when(allocationRepository.sumUnconsumedAllocatedQuantity(stockItemId)).thenReturn(new BigDecimal("5"));
        when(allocationRepository.saveAndFlush(any(BuildAllocation.class))).thenAnswer(inv -> {
            BuildAllocation a = inv.getArgument(0);
            a.setId(UUID.randomUUID());
            return a;
        });

        var alloc = service.allocateStock(buildId, new BuildService.AllocateStockCommand(lineId, stockItemId, new BigDecimal("4"), null));
        assertThat(alloc.quantity()).isEqualByComparingTo("4");
        verify(stockOperationsPort).adjustAllocatedToBuildsDelta(subPartId, new BigDecimal("4"));
    }
}
