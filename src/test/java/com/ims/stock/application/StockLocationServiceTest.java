package com.ims.stock.application;

import com.ims.common.audit.AuditRecorder;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.domain.model.StockLocation;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import com.ims.stock.infrastructure.persistence.StockLocationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockLocationServiceTest {

    @Mock
    private StockLocationRepository locationRepository;

    @Mock
    private StockItemRepository stockItemRepository;

    @Mock
    private EntitlementFacade entitlementFacade;

    @Mock
    private AuditRecorder auditRecorder;

    @InjectMocks
    private StockLocationService service;

    @Test
    void createListAndUpdateLocationsEnforcesLimitsAndStructuralRule() {
        when(locationRepository.count()).thenReturn(2L);
        assertThat(service.countLocations()).isEqualTo(2L);

        assertThatThrownBy(() -> service.createLocation(new StockLocationService.CreateLocationCommand(" ", null, null, null, false, false, null)))
                .isInstanceOf(ValidationException.class);

        UUID parentId = UUID.randomUUID();
        StockLocation parent = new StockLocation();
        parent.setId(parentId);
        parent.setName("Main WH");
        parent.setPath("wh1");
        parent.setPathString("Main WH");
        when(locationRepository.findById(parentId)).thenReturn(Optional.of(parent));
        when(locationRepository.save(any(StockLocation.class))).thenAnswer(inv -> inv.getArgument(0));

        StockLocationService.LocationView created = service.createLocation(
                new StockLocationService.CreateLocationCommand("Bin A", "Top", parentId, "bin", false, false, "LOC-A")
        );
        verify(entitlementFacade, org.mockito.Mockito.atLeastOnce()).requireWithinLimit(Feature.MAX_LOCATIONS, 2L);
        assertThat(created.pathString()).isEqualTo("Main WH / Bin A");
        assertThat(created.locationType()).isEqualTo("BIN");

        when(locationRepository.findAllByOrderByPathStringAsc()).thenReturn(List.of(parent));
        when(stockItemRepository.countItemsGroupedByLocation()).thenReturn(List.<Object[]>of(new Object[]{parentId, 7L}));
        assertThat(service.listLocations().getFirst().directItemCount()).isEqualTo(7L);

        when(stockItemRepository.existsByLocationId(parentId)).thenReturn(true);
        assertThatThrownBy(() -> service.updateLocation(parentId, new StockLocationService.UpdateLocationCommand(null, null, null, true, null, null)))
                .isInstanceOf(BusinessRuleException.class);
    }
}
