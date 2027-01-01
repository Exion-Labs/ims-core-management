package com.ims.catalog.application;

import com.ims.catalog.domain.model.*;
import com.ims.catalog.infrastructure.persistence.*;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.catalog.spi.PartCostPricePort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.CatalogAuditEntry;
import com.ims.partner.spi.CurrencyConversionPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Separate from PartService, which depends on the stock module that calls this service. */
@Service
public class PartCostPriceService implements PartCostPricePort {

    private final PartRepository partRepository;
    private final PartCategoryRepository categoryRepository;
    private final CatalogReadPort catalogReadPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final AuditRecorder auditRecorder;

    public PartCostPriceService(
            PartRepository partRepository,
            PartCategoryRepository categoryRepository,
            CatalogReadPort catalogReadPort,
            CurrencyConversionPort currencyConversionPort,
            AuditRecorder auditRecorder
    ) {
        this.partRepository = partRepository;
        this.categoryRepository = categoryRepository;
        this.catalogReadPort = catalogReadPort;
        this.currencyConversionPort = currencyConversionPort;
        this.auditRecorder = auditRecorder;
    }

    @Override
    @Transactional
    public boolean fillMissingCostPrice(UUID partId, BigDecimal costPrice) {
        Part part = partRepository.findById(partId).orElse(null);
        if (part == null || part.isLocked()) {
            return false;
        }
        CatalogReadPort.PartPrices prices = catalogReadPort.getPartPrices(List.of(partId)).get(partId);
        if (prices.costPrice() != null
                || prices.currency() != null && !prices.currency().equalsIgnoreCase(currencyConversionPort.getTenantBaseCurrency())) {
            return false;
        }
        Map<String, Object> metadata = new HashMap<>(part.getMetadata());
        metadata.put("costPrice", costPrice);
        part.setMetadata(metadata);
        Part saved = partRepository.saveAndFlush(part);
        String category = saved.getCategoryId() == null ? null
                : categoryRepository.findById(saved.getCategoryId()).map(PartCategory::getPathString).orElse(null);
        auditRecorder.record(CatalogAuditEntry.fillCostPrice(PartService.toPartSnapshot(saved, category), costPrice));
        return true;
    }
}
