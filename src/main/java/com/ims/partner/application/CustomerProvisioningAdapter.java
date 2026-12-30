package com.ims.partner.application;

import com.ims.partner.domain.model.Company;
import com.ims.partner.infrastructure.persistence.CompanyRepository;
import com.ims.partner.spi.CustomerProvisioningPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class CustomerProvisioningAdapter implements CustomerProvisioningPort {

    private static final String WALK_IN_NAME = "Walk-in Customer";

    private final CompanyRepository companyRepository;
    private final CompanyService companyService;

    public CustomerProvisioningAdapter(CompanyRepository companyRepository, CompanyService companyService) {
        this.companyRepository = companyRepository;
        this.companyService = companyService;
    }

    @Override
    @Transactional
    public UUID ensureWalkInCustomer() {
        return companyRepository.findByWalkInTrue().map(Company::getId).orElseGet(() -> {
            // An ordinary customer may already use the name, and names are unique within a tenant.
            String name = companyRepository.existsByNameIgnoreCase(WALK_IN_NAME)
                    ? WALK_IN_NAME + " (Shared)" : WALK_IN_NAME;
            UUID id = create(name, null, "Shared record for bills of unregistered guests");
            Company company = companyRepository.findById(id).orElseThrow();
            company.setWalkIn(true);
            return companyRepository.saveAndFlush(company).getId();
        });
    }

    @Override
    @Transactional
    public UUID createCustomer(String name, String phone) {
        return create(name, phone, null);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isWalkInCustomer(UUID customerId) {
        return companyRepository.findByWalkInTrue().filter(c -> c.getId().equals(customerId)).isPresent();
    }

    private UUID create(String name, String phone, String description) {
        return companyService.createCompany(new CompanyService.CreateCompanyCommand(
                name, null, description, null, null, phone, null, null,
                false, false, true, false, true, null, null, false, null, false
        )).id();
    }
}
