package com.ims.stock.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.domain.model.StockItem;
import com.ims.stock.domain.model.StockItemTracking;
import com.ims.stock.domain.model.StockLocation;
import com.ims.stock.infrastructure.persistence.PartStockSummaryRepository;
import com.ims.stock.infrastructure.persistence.PartTestTemplateRepository;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import com.ims.stock.infrastructure.persistence.StockItemTestResultRepository;
import com.ims.stock.infrastructure.persistence.StockItemTrackingRepository;
import com.ims.stock.infrastructure.persistence.StockLocationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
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
class StockServiceTest {

    @Mock private StockItemRepository stockItemRepository;
    @Mock private StockLocationRepository locationRepository;
    @Mock private StockLocationService locationService;
    @Mock private StockItemTrackingRepository trackingRepository;
    @Mock private PartStockSummaryRepository summaryRepository;
    @Mock private PartTestTemplateRepository testTemplateRepository;
    @Mock private StockItemTestResultRepository testResultRepository;
    @Mock private StockDeltaAccumulator deltaAccumulator;
    @Mock private CatalogReadPort catalogReadPort;
    @Mock private EntitlementFacade entitlementFacade;
    @Mock private AuditRecorder auditRecorder;

    private StockService service;

    @BeforeEach
    void setUp() {
        service = new StockService(
                stockItemRepository, locationRepository, locationService, trackingRepository,
                summaryRepository, testTemplateRepository, testResultRepository, deltaAccumulator,
                catalogReadPort, entitlementFacade, auditRecorder
        );
    }

    @Test
    void createStockValidatesDomainRulesAndUpdatesSummaryDelta() {
        UUID partId = UUID.randomUUID();
        UUID locId = UUID.randomUUID();

        assertThatThrownBy(() -> service.createStock(new StockService.CreateStockCommand(
                null, locId, BigDecimal.TEN, null, null, null, null, null, null, null, false, null, null
        ))).isInstanceOf(ValidationException.class);

        when(catalogReadPort.requirePartSummary(partId)).thenReturn(
                new CatalogReadPort.PartSummary(partId, "R-1", "Resistor", "", "pcs", "A", true, false, true, false, true, false, false)
        );
        assertThatThrownBy(() -> service.createStock(new StockService.CreateStockCommand(
                partId, locId, BigDecimal.ZERO, null, null, null, null, null, null, null, false, null, null
        ))).isInstanceOf(ValidationException.class);

        StockLocation structLoc = new StockLocation();
        structLoc.setId(locId);
        structLoc.setName("Zone");
        structLoc.setStructural(true);
        when(locationService.requireLocation(locId)).thenReturn(structLoc);
        assertThatThrownBy(() -> service.createStock(new StockService.CreateStockCommand(
                partId, locId, BigDecimal.TEN, null, null, null, null, null, null, null, false, null, null
        ))).isInstanceOf(BusinessRuleException.class);

        StockLocation binLoc = new StockLocation();
        binLoc.setId(locId);
        binLoc.setName("Bin 1");
        binLoc.setPathString("WH / Bin 1");
        binLoc.setStructural(false);
        when(locationService.requireLocation(locId)).thenReturn(binLoc);
        when(locationRepository.findAllById(any())).thenReturn(List.of(binLoc));
        when(catalogReadPort.getPartSummaries(any())).thenReturn(Map.of(
                partId, new CatalogReadPort.PartSummary(partId, "R-1", "Resistor", "", "pcs", "A", true, false, true, false, true, false, false)
        ));

        // Non-trackable part cannot have serial
        assertThatThrownBy(() -> service.createStock(new StockService.CreateStockCommand(
                partId, locId, BigDecimal.ONE, "SN-1", null, null, null, null, null, null, false, null, null
        ))).isInstanceOf(BusinessRuleException.class);
        verify(entitlementFacade).requireFeature(Feature.SERIAL_TRACKING);

        // Trackable duplicate serial fails
        when(catalogReadPort.requirePartSummary(partId)).thenReturn(
                new CatalogReadPort.PartSummary(partId, "R-1", "Resistor", "", "pcs", "A", true, false, true, true, true, false, false)
        );
        when(stockItemRepository.existsByPartIdAndSerialNumberIgnoreCase(partId, "SN-1")).thenReturn(true);
        assertThatThrownBy(() -> service.createStock(new StockService.CreateStockCommand(
                partId, locId, BigDecimal.ONE, "SN-1", null, null, null, null, null, null, false, null, null
        ))).isInstanceOf(ConflictException.class);

        when(stockItemRepository.existsByPartIdAndSerialNumberIgnoreCase(partId, "SN-2")).thenReturn(false);
        when(stockItemRepository.saveAndFlush(any(StockItem.class))).thenAnswer(inv -> {
            StockItem s = inv.getArgument(0);
            s.setId(UUID.randomUUID());
            s.setCreatedAt(Instant.now());
            s.setUpdatedAt(Instant.now());
            return s;
        });
        when(trackingRepository.save(any(StockItemTracking.class))).thenAnswer(inv -> inv.getArgument(0));

        StockService.StockItemView created = service.createStock(new StockService.CreateStockCommand(
                partId, locId, BigDecimal.ONE, "SN-2", "B1", "OK", null, new BigDecimal("1.50"), "USD", "Reel", false, null, "Initial"
        ));
        assertThat(created.serialNumber()).isEqualTo("SN-2");
        assertThat(created.quantity()).isEqualByComparingTo("1");
        verify(deltaAccumulator).addInStockDelta(partId, BigDecimal.ONE);
        verify(summaryRepository, org.mockito.Mockito.atLeastOnce()).findByPartIdForUpdate(partId);

        // serializeStock rejects case-equivalent duplicate serials within the same request
        assertThatThrownBy(() -> service.serializeStock(UUID.randomUUID(),
                new StockService.SerializeStockCommand(List.of("SN-10", "sn-10"), null, null)))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void countStockValidatesNegativeQuantity() {
        UUID stockId = UUID.randomUUID();
        assertThatThrownBy(() -> service.countStock(stockId, new StockService.StockQuantityOperationCommand(new BigDecimal("-1"), "bad")))
                .isInstanceOf(ValidationException.class);
    }
}
