package com.ims.catalog.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.PartnerReadPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PartPricingServiceTest {

    @Mock
    private CatalogReadPort catalogReadPort;

    @Mock
    private PartnerReadPort partnerReadPort;

    @Mock
    private CurrencyConversionPort currencyConversionPort;

    @InjectMocks
    private PartPricingService service;

    @Test
    void computePricingCalculatesSupplierAndBomRollupCosts() {
        UUID asmId = UUID.randomUUID();
        UUID compId = UUID.randomUUID();

        CatalogReadPort.PartSummary asm = new CatalogReadPort.PartSummary(
                asmId, "ASM-1", "Assembly", "Main", "EA", "A", true, true, false, false, false, true, false
        );
        CatalogReadPort.PartSummary comp = new CatalogReadPort.PartSummary(
                compId, "CMP-1", "Resistor", "10k", "EA", "A", true, false, true, false, true, false, false
        );

        when(currencyConversionPort.getTenantBaseCurrency()).thenReturn("USD");
        when(catalogReadPort.requirePartSummary(asmId)).thenReturn(asm);
        when(catalogReadPort.requirePartSummary(compId)).thenReturn(comp);
        when(partnerReadPort.listSupplierPartsForPart(asmId)).thenReturn(List.of());
        when(catalogReadPort.listBomItems(asmId)).thenReturn(List.of(
                new CatalogReadPort.BomItemSummary(
                        UUID.randomUUID(), compId, "CMP-1", "Resistor", "EA", false,
                        new BigDecimal("3"), false, false, "R1"
                )
        ));
        when(partnerReadPort.listSupplierPartsForPart(compId)).thenReturn(List.of(
                new PartnerReadPort.SupplierPartSummary(
                        UUID.randomUUID(), compId, UUID.randomUUID(), "SUP-1", BigDecimal.ONE, "USD",
                        List.of(new PartnerReadPort.SupplierPriceBreakSummary(
                                UUID.randomUUID(), BigDecimal.ONE, new BigDecimal("2.50"), "USD", new BigDecimal("2.50")
                        ))
                )
        ));

        PartPricingService.PartPricingView view = service.computePricing(asmId, BigDecimal.ONE);
        assertThat(view.currency()).isEqualTo("USD");
        assertThat(view.bomMinUnitCost()).isEqualByComparingTo("7.50");
        assertThat(view.effectiveMinUnitCost()).isEqualByComparingTo("7.50");
        assertThat(view.bomBreakdown()).hasSize(1);
    }
}
