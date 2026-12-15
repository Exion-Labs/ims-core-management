package com.ims.stock.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.domain.model.StockItem;
import com.ims.stock.domain.model.StockLocation;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import com.ims.stock.infrastructure.persistence.StockLocationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BarcodeServiceTest {

    @Mock
    private StockItemRepository stockItemRepository;

    @Mock
    private StockLocationRepository locationRepository;

    @Mock
    private StockService stockService;

    @Mock
    private StockLocationService locationService;

    @Mock
    private CatalogReadPort catalogReadPort;

    @Mock
    private PartnerReadPort partnerReadPort;

    @InjectMocks
    private BarcodeService service;

    @Test
    void generateBarcodePngSupportsQrCode128AndDataMatrix() {
        assertThatThrownBy(() -> service.generateBarcodePng("  ", "QR_CODE", 128, 128))
                .isInstanceOf(ValidationException.class);

        byte[] qr = service.generateBarcodePng("IMS:PART:123", "QR_CODE", 10, 10);
        byte[] c128 = service.generateBarcodePng("PART-001", "CODE_128", 200, 100);
        byte[] dm = service.generateBarcodePng("DM-001", "DATA_MATRIX", 128, 128);
        assertThat(qr).isNotEmpty();
        assertThat(c128).isNotEmpty();
        assertThat(dm).isNotEmpty();
    }

    @Test
    void resolveScanMatchesPrefixesCustomBarcodesAndPartIpn() {
        assertThatThrownBy(() -> service.resolveScan(" "))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.resolveScan("IMS:STOCK:not-a-uuid"))
                .isInstanceOf(ResourceNotFoundException.class);

        UUID stockId = UUID.randomUUID();
        UUID partId = UUID.randomUUID();
        UUID locId = UUID.randomUUID();

        StockService.StockItemView itemView = new StockService.StockItemView(
                stockId, partId, "IPN-1", "Resistor", "EA", false,
                locId, "Bin A", "WH/Bin A", null, null, null,
                BigDecimal.TEN, null, null, "OK", null, null, "USD", null, false, null,
                Instant.now(), Instant.now()
        );
        when(stockService.getStockItem(stockId)).thenReturn(itemView);
        assertThat(service.resolveScan("IMS:STOCK:" + stockId).matchedType()).isEqualTo("STOCK_ITEM");

        StockLocationService.LocationView locView = new StockLocationService.LocationView(
                locId, "Bin A", null, null, "loc", "WH/Bin A", 1, "BIN", false, false, null, 1L,
                Instant.now(), Instant.now()
        );
        when(locationService.getLocation(locId)).thenReturn(locView);
        assertThat(service.resolveScan("IMS:LOC:" + locId).matchedType()).isEqualTo("STOCK_LOCATION");

        CatalogReadPort.PartSummary partSummary = new CatalogReadPort.PartSummary(
                partId, "IPN-1", "Resistor", "EA", "A", "Resistors", false, true, false, false, true, false, false
        );
        when(catalogReadPort.requirePartSummary(partId)).thenReturn(partSummary);
        assertThat(service.resolveScan("IMS:PART:" + partId).matchedType()).isEqualTo("PART");

        // Custom barcode: exact match precedence + unambiguous case-insensitive fallback
        StockItem si = new StockItem();
        when(stockItemRepository.findByCustomBarcode("CUST-1")).thenReturn(Optional.of(si));
        when(stockService.enrichSingleStockItem(si)).thenReturn(itemView);
        assertThat(service.resolveScan("CUST-1").matchedType()).isEqualTo("STOCK_ITEM");

        when(stockItemRepository.findByCustomBarcode("cust-1")).thenReturn(Optional.empty());
        when(stockItemRepository.findTop2ByCustomBarcodeIgnoreCase("cust-1")).thenReturn(List.of(si));
        assertThat(service.resolveScan("cust-1").matchedType()).isEqualTo("STOCK_ITEM");

        // Ambiguous case-insensitive custom barcode falls through instead of picking an arbitrary record
        when(stockItemRepository.findByCustomBarcode("ambig")).thenReturn(Optional.empty());
        when(stockItemRepository.findTop2ByCustomBarcodeIgnoreCase("ambig")).thenReturn(List.of(si, new StockItem()));
        when(catalogReadPort.findFirstPartByIpn("ambig")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.resolveScan("ambig"))
                .isInstanceOf(ResourceNotFoundException.class);

        // Exact IPN / legacy IPN fallback
        when(catalogReadPort.findFirstPartByIpn("ipn-001")).thenReturn(Optional.of(partSummary));
        assertThat(service.resolveScan("ipn-001").matchedType()).isEqualTo("PART");

        // Unknown throws 404
        when(catalogReadPort.findFirstPartByIpn("NOPE")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.resolveScan("NOPE"))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
