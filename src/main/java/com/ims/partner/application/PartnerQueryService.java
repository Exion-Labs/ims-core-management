package com.ims.partner.application;

import com.ims.partner.domain.model.Address;
import com.ims.partner.domain.model.Company;
import com.ims.partner.domain.model.SupplierPart;
import com.ims.partner.infrastructure.persistence.AddressRepository;
import com.ims.partner.infrastructure.persistence.CompanyRepository;
import com.ims.partner.infrastructure.persistence.SupplierPartRepository;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class PartnerQueryService implements PartnerReadPort {

    private final CompanyRepository companyRepository;
    private final SupplierPartRepository supplierPartRepository;
    private final CompanyService companyService;
    private final AddressRepository addressRepository;

    public PartnerQueryService(
            CompanyRepository companyRepository,
            SupplierPartRepository supplierPartRepository,
            CompanyService companyService,
            AddressRepository addressRepository
    ) {
        this.companyRepository = companyRepository;
        this.supplierPartRepository = supplierPartRepository;
        this.companyService = companyService;
        this.addressRepository = addressRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public CompanySummary requireCompanySummary(UUID companyId) {
        Company c = companyRepository.findById(companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Company not found: " + companyId));
        return toCompanySummary(c);
    }

    @Override
    @Transactional
    public void lockForCreditCheck(UUID companyId) {
        companyRepository.lockById(companyId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> getBillingAddressLines(UUID companyId) {
        List<Address> addresses = addressRepository.findByCompanyIdOrderByLabelAsc(companyId);
        return addresses.stream().filter(Address::isPrimaryBilling).findFirst()
                .or(() -> addresses.stream().filter(Address::isPrimaryShipping).findFirst())
                .or(() -> addresses.stream().findFirst())
                .map(a -> Stream.of(a.getLine1(), a.getLine2(),
                                Stream.of(a.getCity(), a.getStateRegion(), a.getPostalCode())
                                        .filter(v -> v != null && !v.isBlank()).collect(Collectors.joining(", ")),
                                a.getCountry())
                        .filter(v -> v != null && !v.isBlank()).toList())
                .orElse(List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, CompanySummary> getCompanySummaries(Collection<UUID> companyIds) {
        Map<UUID, CompanySummary> result = new HashMap<>();
        if (companyIds == null || companyIds.isEmpty()) {
            return result;
        }
        for (Company c : companyRepository.findAllById(companyIds)) {
            result.put(c.getId(), toCompanySummary(c));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public SupplierPartSummary getSupplierPart(UUID supplierPartId) {
        return toSupplierPartSummary(companyService.getSupplierPart(supplierPartId));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, SupplierPartSummary> getSupplierPartSummaries(Collection<UUID> supplierPartIds) {
        Map<UUID, SupplierPartSummary> result = new HashMap<>();
        if (supplierPartIds == null || supplierPartIds.isEmpty()) {
            return result;
        }
        for (SupplierPart sp : supplierPartRepository.findAllById(supplierPartIds)) {
            result.put(sp.getId(), new SupplierPartSummary(
                    sp.getId(), sp.getPartId(), sp.getSupplierId(), sp.getSku(),
                    sp.getPackQuantity(), sp.getCurrency(), List.of()
            ));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SupplierPartSummary> listSupplierPartsForPart(UUID partId) {
        return companyService.listSupplierPartsForPart(partId, org.springframework.data.domain.Pageable.unpaged())
                .getContent()
                .stream()
                .map(this::toSupplierPartSummary)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<SupplierPartDetailSummary> listSupplierPartDetailsForPart(UUID partId) {
        return companyService.listSupplierPartsForPart(partId, org.springframework.data.domain.Pageable.unpaged())
                .getContent()
                .stream()
                .map(v -> new SupplierPartDetailSummary(
                        v.id(),
                        v.partId(),
                        v.supplierId(),
                        v.supplierName(),
                        v.sku(),
                        v.packQuantity(),
                        v.moq(),
                        v.multiple(),
                        v.leadTimeDays(),
                        v.currency(),
                        v.active(),
                        v.priceBreaks() == null ? List.of()
                                : v.priceBreaks().stream().map(this::toPriceBreakSummary).toList()
                ))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SupplierPriceBreakSummary> resolveBestPriceBreak(UUID supplierPartId, BigDecimal quantity) {
        return companyService.resolveBestPriceBreak(supplierPartId, quantity)
                .map(this::toPriceBreakSummary);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> findSupplierPartIdByBarcode(String barcode) {
        return companyService.findByCustomBarcode(barcode)
                .map(CompanyService.SupplierPartView::id);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> findSupplierPartIdByExactBarcode(String barcode) {
        return companyService.findSupplierPartIdByExactBarcode(barcode);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> findSupplierPartIdByBarcodeIgnoreCaseUnambiguous(String barcode) {
        return companyService.findSupplierPartIdByBarcodeIgnoreCaseUnambiguous(barcode);
    }

    private CompanySummary toCompanySummary(Company c) {
        return new CompanySummary(
                c.getId(), c.getName(), c.getCode(), c.getDefaultCurrency(),
                c.isSupplier(), c.isManufacturer(), c.isCustomer(),
                c.isInternalCompany(), c.isActive(),
                c.getDefaultPaymentTerms(), c.getCreditLimit(),
                c.isCreditHold(), c.getCreditHoldReason(), c.isSharedWalkInRecord()
        );
    }

    private SupplierPartSummary toSupplierPartSummary(CompanyService.SupplierPartView v) {
        List<SupplierPriceBreakSummary> breaks = v.priceBreaks() == null ? List.of()
                : v.priceBreaks().stream().map(this::toPriceBreakSummary).toList();
        return new SupplierPartSummary(
                v.id(), v.partId(), v.supplierId(), v.sku(),
                v.packQuantity(), v.currency(), breaks
        );
    }

    private SupplierPriceBreakSummary toPriceBreakSummary(CompanyService.SupplierPriceBreakView pb) {
        return new SupplierPriceBreakSummary(
                pb.id(), pb.minQuantity(), pb.unitPrice(), pb.currency(), pb.convertedInternalUnitPriceInBase()
        );
    }
}
