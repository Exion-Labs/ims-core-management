package com.ims.partner.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.partner.domain.model.Company;
import com.ims.partner.domain.model.SupplierPart;
import com.ims.partner.infrastructure.persistence.CompanyRepository;
import com.ims.partner.infrastructure.persistence.SupplierPartRepository;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.SupplierProvisioningPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.UUID;

@Service
public class SupplierProvisioningAdapter implements SupplierProvisioningPort {

    private static final String WALK_IN_NAME = "Walk-in Supplier";

    private final CompanyRepository companyRepository;
    private final SupplierPartRepository supplierPartRepository;
    private final CompanyService companyService;
    private final CatalogReadPort catalogReadPort;
    private final CurrencyConversionPort currencyConversionPort;

    public SupplierProvisioningAdapter(
            CompanyRepository companyRepository,
            SupplierPartRepository supplierPartRepository,
            CompanyService companyService,
            CatalogReadPort catalogReadPort,
            CurrencyConversionPort currencyConversionPort
    ) {
        this.companyRepository = companyRepository;
        this.supplierPartRepository = supplierPartRepository;
        this.companyService = companyService;
        this.catalogReadPort = catalogReadPort;
        this.currencyConversionPort = currencyConversionPort;
    }

    @Override
    @Transactional
    public UUID ensureWalkInSupplier() {
        return companyRepository.findByWalkInSupplierTrue().map(Company::getId).orElseGet(() -> {
            // An ordinary supplier may already use the name, and names are unique within a tenant.
            String name = companyRepository.existsByNameIgnoreCase(WALK_IN_NAME)
                    ? WALK_IN_NAME + " (Shared)" : WALK_IN_NAME;
            Company company = companyRepository.findById(
                    create(name, null, "Shared record for purchases from unregistered sellers")).orElseThrow();
            company.setWalkInSupplier(true);
            return companyRepository.saveAndFlush(company).getId();
        });
    }

    @Override
    @Transactional
    public UUID createSupplier(String name, String phone) {
        return create(name, phone, null);
    }

    @Override
    @Transactional
    public UUID ensureWalkInSupplierPart(UUID partId) {
        // The lock keeps two orders from creating the same link at the same time.
        UUID supplierId = companyRepository.lockById(ensureWalkInSupplier()).orElseThrow().getId();
        return supplierPartRepository.findFirstBySupplierIdAndPartId(supplierId, partId).map(SupplierPart::getId).orElseGet(() -> {
            String sku = catalogReadPort.requirePartSummary(partId).ipn().toUpperCase(Locale.ROOT);
            if (supplierPartRepository.existsBySupplierIdAndSkuIgnoreCase(supplierId, sku)) {
                // Another item used this item number before, or it is another revision of the same item.
                sku += "-" + partId.toString().substring(0, 8).toUpperCase(Locale.ROOT);
            }
            SupplierPart link = new SupplierPart();
            link.setPartId(partId);
            link.setSupplierId(supplierId);
            link.setSku(sku);
            link.setCurrency(currencyConversionPort.getTenantBaseCurrency());
            return supplierPartRepository.saveAndFlush(link).getId();
        });
    }

    private UUID create(String name, String phone, String description) {
        return companyService.createCompany(new CompanyService.CreateCompanyCommand(
                name, null, description, null, null, phone, null, null,
                true, false, false, false, true, null, null, false, null, false
        )).id();
    }
}
