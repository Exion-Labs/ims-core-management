package com.ims.stock.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.stock.domain.model.PartStockSummary;
import com.ims.stock.infrastructure.persistence.PartStockSummaryRepository;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockReconciliationJobTest {

    @Mock private CatalogReadPort catalogReadPort;
    @Mock private StockItemRepository stockItemRepository;
    @Mock private PartStockSummaryRepository summaryRepository;
    @Mock private StockDeltaAccumulator deltaAccumulator;
    @Mock private PlatformTransactionManager transactionManager;

    @Test
    void reconcileTenantDetectsAndRepairsStockDrift() {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        UUID tenantId = UUID.randomUUID();
        UUID partId = UUID.randomUUID();
        CatalogReadPort.PartSummary part = new CatalogReadPort.PartSummary(
                partId, "R-100", "Resistor", "", "EA", "A", true, false, true, false, true, false, false
        );
        PartStockSummary drifted = new PartStockSummary();
        drifted.setPartId(partId);
        drifted.setInStock(new BigDecimal("10"));

        when(catalogReadPort.listPartSummariesPage(0, 500)).thenReturn(List.of(part));
        when(stockItemRepository.computeActualInStockForPart(partId)).thenReturn(new BigDecimal("14"));
        when(summaryRepository.findByPartId(partId)).thenReturn(Optional.of(drifted));

        StockReconciliationJob job = new StockReconciliationJob(
                catalogReadPort, stockItemRepository, summaryRepository, deltaAccumulator, transactionManager, meterRegistry
        );

        StockReconciliationJob.ReconciliationReport report = job.reconcileTenant(tenantId);
        assertThat(report.partsChecked()).isEqualTo(1);
        assertThat(report.driftsFoundAndCorrected()).isEqualTo(1);
        assertThat(drifted.getInStock()).isEqualByComparingTo("14");
        verify(deltaAccumulator).flushCurrentTransactionDeltas();
        verify(summaryRepository).saveAndFlush(drifted);
        assertThat(meterRegistry.counter("ims.stock.reconciliation.drift.count").count()).isEqualTo(1.0);
    }
}
