package com.ims.partner.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.partner.domain.model.Company;
import com.ims.partner.infrastructure.persistence.AddressRepository;
import com.ims.partner.infrastructure.persistence.CompanyRepository;
import com.ims.partner.infrastructure.persistence.ContactRepository;
import com.ims.partner.infrastructure.persistence.ManufacturerPartRepository;
import com.ims.partner.infrastructure.persistence.SupplierPartRepository;
import com.ims.partner.infrastructure.persistence.SupplierPriceBreakRepository;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CompanyServiceTest {

    @Mock private CompanyRepository companyRepository;
    @Mock private ContactRepository contactRepository;
    @Mock private AddressRepository addressRepository;
    @Mock private ManufacturerPartRepository manufacturerPartRepository;
    @Mock private SupplierPartRepository supplierPartRepository;
    @Mock private SupplierPriceBreakRepository priceBreakRepository;
    @Mock private CatalogReadPort catalogReadPort;
    @Mock private CurrencyService currencyService;
    @Mock private EntitlementFacade entitlementFacade;
    @Mock private AuditRecorder auditRecorder;

    @InjectMocks
    private CompanyService service;

    @Test
    void createAndUpdateCompanyEnforcesDuplicatesTenantCurrencyAndCreditLimit() {
        when(currencyService.getTenantBaseCurrency()).thenReturn("USD");
        when(currencyService.requireTenantBaseCurrency(any())).thenCallRealMethod();
        when(companyRepository.existsByNameIgnoreCase("Acme")).thenReturn(true);

        assertThatThrownBy(() -> service.createCompany(
                new CompanyService.CreateCompanyCommand("Acme", null, null, null, null, null, null, "USD", true, false, false, false, true, null, null, false, null, false)))
                .isInstanceOf(ConflictException.class);

        when(companyRepository.existsByNameIgnoreCase("Beta")).thenReturn(false);
        assertThatThrownBy(() -> service.createCompany(
                new CompanyService.CreateCompanyCommand("Beta", null, null, null, null, null, null, "EUR", false, false, true, false, true, "NET_30", new BigDecimal("10"), false, null, false)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("tenant base currency");

        assertThatThrownBy(() -> service.createCompany(
                new CompanyService.CreateCompanyCommand("Beta", null, null, null, null, null, null, "USD", false, false, true, false, true, "NET_30", new BigDecimal("-5"), false, null, false)))
                .isInstanceOf(ValidationException.class);

        UUID id = UUID.randomUUID();
        when(companyRepository.saveAndFlush(any(Company.class))).thenAnswer(inv -> {
            Company c = inv.getArgument(0);
            c.setId(id);
            return c;
        });

        CompanyService.CompanyView created = service.createCompany(
                new CompanyService.CreateCompanyCommand("Beta", "BETA", null, null, "b@b.com", null, null, "USD", true, false, true, false, true, "NET_30", new BigDecimal("5000"), false, null, false)
        );
        assertThat(created.name()).isEqualTo("Beta");
        assertThat(created.creditLimit()).isEqualByComparingTo("5000.0000");
        verify(auditRecorder).record(any());

        Company existing = new Company();
        existing.setId(id);
        existing.setName("Beta");
        existing.setDefaultCurrency("USD");
        when(companyRepository.findById(id)).thenReturn(Optional.of(existing));
        CompanyService.CompanyView updated = service.updateCompany(
                id, new CompanyService.CreateCompanyCommand("Beta", "B2", null, null, null, null, null, "USD", true, false, true, false, true, "NET_15", null, false, null, true)
        );
        assertThat(updated.code()).isEqualTo("B2");
        assertThat(updated.creditLimit()).isNull();

        // Rejects supplier SKU exceeding 120 characters after trim + uppercase
        UUID partId = UUID.randomUUID();
        existing.setSupplier(true);
        when(catalogReadPort.requirePartSummary(partId)).thenReturn(
                new CatalogReadPort.PartSummary(partId, "EL-001", "Sensor", "", "pcs", "A", true, false, true, false, true, false, false)
        );
        String tooLongSku = "a".repeat(121);
        assertThatThrownBy(() -> service.createSupplierPart(new CompanyService.CreateSupplierPartCommand(
                partId, id, null, tooLongSku, null, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, null, "USD", null
        ))).isInstanceOf(ValidationException.class);
    }
}
