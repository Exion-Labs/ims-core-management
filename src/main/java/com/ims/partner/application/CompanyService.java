package com.ims.partner.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.PartnerAuditEntry;
import com.ims.common.audit.snapshot.PartnerSnapshots.AddressSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.CompanySnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.ContactSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.ManufacturerPartSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.SupplierPartSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.SupplierPriceBreakSnapshot;
import com.ims.partner.domain.model.*;
import com.ims.partner.infrastructure.persistence.*;
import com.ims.partner.spi.SupplierPartUsagePort;
import com.ims.shared.Money;
import com.ims.shared.PaymentTermsUtils;
import com.ims.shared.exception.*;

import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.Objects;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiresFeature(Feature.COMPANIES)
public class CompanyService {

    public record SupplierSkuAvailabilityView(
            boolean available,
            UUID existingSupplierPartId,
            String existingSku,
            UUID existingPartId,
            String existingPartIpn,
            String existingPartName
    ) {}

    public record CompanyView(
            UUID id,
            String name,
            String code,
            String description,
            String website,
            String email,
            String phone,
            String taxId,
            String defaultCurrency,
            boolean supplier,
            boolean manufacturer,
            boolean customer,
            boolean internalCompany,
            boolean active,
            String defaultPaymentTerms,
            BigDecimal creditLimit,
            boolean creditHold,
            String creditHoldReason,
            Instant createdAt,
            Instant updatedAt,
            boolean walkIn
    ) {}

    public record ContactView(
            UUID id,
            UUID companyId,
            String name,
            String roleTitle,
            String email,
            String phone,
            boolean primaryContact
    ) {}

    public record AddressView(
            UUID id,
            UUID companyId,
            String label,
            String line1,
            String line2,
            String city,
            String stateRegion,
            String postalCode,
            String country,
            boolean primaryShipping,
            boolean primaryBilling
    ) {}

    public record ManufacturerPartView(
            UUID id,
            UUID partId,
            String partIpn,
            String partName,
            UUID manufacturerId,
            String manufacturerName,
            String mpn,
            String description,
            String datasheetUrl,
            Instant createdAt
    ) {}

    public record SupplierPriceBreakView(
            UUID id,
            UUID supplierPartId,
            BigDecimal minQuantity,
            BigDecimal unitPrice,
            String currency,
            String tenantBaseCurrency,
            BigDecimal convertedPackPriceInBase,
            BigDecimal convertedInternalUnitPriceInBase
    ) {}

    public record SupplierPartView(
            UUID id,
            UUID partId,
            String partIpn,
            String partName,
            String partUnit,
            UUID supplierId,
            String supplierName,
            UUID manufacturerPartId,
            String manufacturerMpn,
            String sku,
            String description,
            BigDecimal packQuantity,
            BigDecimal moq,
            BigDecimal multiple,
            Integer leadTimeDays,
            String currency,
            String customBarcode,
            boolean active,
            List<SupplierPriceBreakView> priceBreaks,
            Instant createdAt
    ) {}

    public record CreateCompanyCommand(
            @NotBlank(message = "name is required") @Size(max = 200) String name,
            @Size(max = 64) String code,
            @Size(max = 500) String description,
            @Size(max = 300) String website,
            @Email @Size(max = 255) String email,
            @Size(max = 80) String phone,
            @Size(max = 100) String taxId,
            @Size(min = 3, max = 3) String defaultCurrency,
            Boolean supplier,
            Boolean manufacturer,
            Boolean customer,
            Boolean internalCompany,
            Boolean active,
            @Size(max = 24) String defaultPaymentTerms,
            @PositiveOrZero(message = "creditLimit must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal creditLimit,
            Boolean creditHold,
            @Size(max = 250) String creditHoldReason,
            Boolean clearCreditLimit
    ) {}

    public record CreateContactCommand(
            @NotBlank(message = "name is required") @Size(max = 150) String name,
            @Size(max = 120) String roleTitle,
            @Email @Size(max = 255) String email,
            @Size(max = 80) String phone,
            Boolean primaryContact
    ) {}

    public record CreateAddressCommand(
            @NotBlank(message = "label is required") @Size(max = 100) String label,
            @NotBlank(message = "line1 is required") @Size(max = 250) String line1,
            @Size(max = 250) String line2,
            @Size(max = 120) String city,
            @Size(max = 120) String stateRegion,
            @Size(max = 40) String postalCode,
            @Size(max = 80) String country,
            Boolean primaryShipping,
            Boolean primaryBilling
    ) {}

    public record CreateManufacturerPartCommand(
            @NotNull(message = "partId is required") UUID partId,
            @NotNull(message = "manufacturerId is required") UUID manufacturerId,
            @NotBlank(message = "mpn is required") @Size(max = 120) String mpn,
            @Size(max = 500) String description,
            @Size(max = 500) String datasheetUrl
    ) {}

    public record CreateSupplierPartCommand(
            @NotNull(message = "partId is required") UUID partId,
            @NotNull(message = "supplierId is required") UUID supplierId,
            UUID manufacturerPartId,
            @NotBlank(message = "sku is required") @Size(max = 120) String sku,
            @Size(max = 500) String description,
            @Positive(message = "packQuantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal packQuantity,
            @Positive(message = "moq must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal moq,
            @Positive(message = "multiple must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal multiple,
            @PositiveOrZero(message = "leadTimeDays must be >= 0")
            Integer leadTimeDays,
            @Size(min = 3, max = 3) String currency,
            @Size(max = 128) String customBarcode
    ) {}

    public record UpdateSupplierPartCommand(
            @NotBlank(message = "sku is required") @Size(max = 120) String sku,
            @Size(max = 500) String description,
            @Positive(message = "packQuantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal packQuantity,
            @Positive(message = "moq must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal moq,
            @Positive(message = "multiple must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal multiple,
            @PositiveOrZero(message = "leadTimeDays must be >= 0")
            Integer leadTimeDays,
            @Size(min = 3, max = 3) String currency,
            @Size(max = 128) String customBarcode,
            Boolean active
    ) {}

    public record UpsertPriceBreakCommand(
            @NotNull(message = "minQuantity is required")
            @Positive(message = "minQuantity must be > 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal minQuantity,
            @NotNull(message = "unitPrice is required")
            @PositiveOrZero(message = "unitPrice must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitPrice,
            @Size(min = 3, max = 3) String currency
    ) {}

    private final CompanyRepository companyRepository;
    private final ContactRepository contactRepository;
    private final AddressRepository addressRepository;
    private final ManufacturerPartRepository manufacturerPartRepository;
    private final SupplierPartRepository supplierPartRepository;
    private final SupplierPriceBreakRepository priceBreakRepository;
    private final CatalogReadPort catalogReadPort;
    private final CurrencyService currencyService;
    private final EntitlementFacade EntitlementFacade;
    private final AuditRecorder auditRecorder;
    private final List<SupplierPartUsagePort> supplierPartUsagePorts;

    public CompanyService(
            CompanyRepository companyRepository,
            ContactRepository contactRepository,
            AddressRepository addressRepository,
            ManufacturerPartRepository manufacturerPartRepository,
            SupplierPartRepository supplierPartRepository,
            SupplierPriceBreakRepository priceBreakRepository,
            CatalogReadPort catalogReadPort,
            CurrencyService currencyService,
            EntitlementFacade EntitlementFacade,
            AuditRecorder auditRecorder,
            List<SupplierPartUsagePort> supplierPartUsagePorts
    ) {
        this.companyRepository = companyRepository;
        this.contactRepository = contactRepository;
        this.addressRepository = addressRepository;
        this.manufacturerPartRepository = manufacturerPartRepository;
        this.supplierPartRepository = supplierPartRepository;
        this.priceBreakRepository = priceBreakRepository;
        this.catalogReadPort = catalogReadPort;
        this.currencyService = currencyService;
        this.EntitlementFacade = EntitlementFacade;
        this.auditRecorder = auditRecorder;
        this.supplierPartUsagePorts = supplierPartUsagePorts != null ? supplierPartUsagePorts : List.of();
    }

    // =========================================================================
    // 3.1 Companies, Contacts & Addresses
    // =========================================================================

    @Transactional(readOnly = true)
    public Page<CompanyView> searchCompanies(
            String q,
            Boolean supplier,
            Boolean manufacturer,
            Boolean customer,
            Boolean active,
            Boolean walkIn,
            Pageable pageable
    ) {
        Specification<Company> spec = (root, query, cb) -> {
            List<Predicate> preds = new ArrayList<>();
            if (q != null && !q.isBlank()) {
                String pat = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                preds.add(cb.or(
                        cb.like(cb.lower(root.get("name")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("code"), "")), pat)
                ));
            }
            if (supplier != null) preds.add(cb.equal(root.get("supplier"), supplier));
            if (manufacturer != null) preds.add(cb.equal(root.get("manufacturer"), manufacturer));
            if (customer != null) preds.add(cb.equal(root.get("customer"), customer));
            if (active != null) preds.add(cb.equal(root.get("active"), active));
            if (walkIn != null) {
                Predicate shared = cb.or(cb.isTrue(root.get("walkIn")), cb.isTrue(root.get("walkInSupplier")));
                preds.add(walkIn ? shared : cb.not(shared));
            }
            return cb.and(preds.toArray(new Predicate[0]));
        };
        return companyRepository.findAll(spec, pageable).map(CompanyService::toCompanyView);
    }

    @Transactional(readOnly = true)
    public CompanyView getCompany(UUID id) {
        return toCompanyView(requireCompany(id));
    }

    @Transactional
    public CompanyView createCompany(CreateCompanyCommand cmd) {
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new ValidationException("Company name is required");
        }
        String name = cmd.name().trim();
        if (companyRepository.existsByNameIgnoreCase(name)) {
            throw new ConflictException("Company '" + name + "' already exists");
        }

        String currency = currencyService.requireTenantBaseCurrency(cmd.defaultCurrency());

        Company c = new Company();
        c.setName(name);
        c.setCode(cmd.code() != null && !cmd.code().isBlank() ? cmd.code().trim() : null);
        c.setDescription(cmd.description());
        c.setWebsite(cmd.website());
        c.setEmail(cmd.email());
        c.setPhone(cmd.phone());
        c.setTaxId(cmd.taxId());
        c.setDefaultCurrency(currency);
        c.setSupplier(Boolean.TRUE.equals(cmd.supplier()));
        c.setManufacturer(Boolean.TRUE.equals(cmd.manufacturer()));
        c.setCustomer(Boolean.TRUE.equals(cmd.customer()));
        c.setInternalCompany(Boolean.TRUE.equals(cmd.internalCompany()));
        c.setActive(cmd.active() == null || cmd.active());
        if (cmd.defaultPaymentTerms() != null && !cmd.defaultPaymentTerms().isBlank()) {
            c.setDefaultPaymentTerms(PaymentTermsUtils.normalizeCompanyDefaultTerms(cmd.defaultPaymentTerms()).name());
        }
        if (Boolean.TRUE.equals(cmd.clearCreditLimit())) {
            c.setCreditLimit(null);
        } else if (cmd.creditLimit() != null) {
            if (cmd.creditLimit().compareTo(BigDecimal.ZERO) < 0) {
                throw new ValidationException("creditLimit must be >= 0");
            }
            c.setCreditLimit(Money.round(cmd.creditLimit()));
        }
        c.setCreditHold(Boolean.TRUE.equals(cmd.creditHold()));
        c.setCreditHoldReason(cmd.creditHoldReason() != null && !cmd.creditHoldReason().isBlank() ? cmd.creditHoldReason().trim() : null);

        Company saved = companyRepository.saveAndFlush(c);
        auditRecorder.record(PartnerAuditEntry.createCompany(toCompanySnapshot(saved)));
        return toCompanyView(saved);
    }

    @Transactional
    public CompanyView updateCompany(UUID id, CreateCompanyCommand cmd) {
        Company c = requireEditableCompany(id);
        CompanySnapshot before = toCompanySnapshot(c);
        BigDecimal prevLimit = c.getCreditLimit();
        boolean prevHold = c.isCreditHold();
        if (cmd.name() != null && !cmd.name().isBlank()) {
            String newName = cmd.name().trim();
            if (!newName.equalsIgnoreCase(c.getName()) && companyRepository.existsByNameIgnoreCase(newName)) {
                throw new ConflictException("Company '" + newName + "' already exists");
            }
            c.setName(newName);
        }
        if (cmd.code() != null) c.setCode(cmd.code().isBlank() ? null : cmd.code().trim());
        if (cmd.description() != null) c.setDescription(cmd.description());
        if (cmd.website() != null) c.setWebsite(cmd.website());
        if (cmd.email() != null) c.setEmail(cmd.email());
        if (cmd.phone() != null) c.setPhone(cmd.phone());
        if (cmd.taxId() != null) c.setTaxId(cmd.taxId());
        if (cmd.defaultCurrency() != null && !cmd.defaultCurrency().isBlank()) {
            c.setDefaultCurrency(currencyService.requireTenantBaseCurrency(cmd.defaultCurrency()));
        }
        if (cmd.supplier() != null) c.setSupplier(cmd.supplier());
        if (cmd.manufacturer() != null) c.setManufacturer(cmd.manufacturer());
        if (cmd.customer() != null) c.setCustomer(cmd.customer());
        if (cmd.internalCompany() != null) c.setInternalCompany(cmd.internalCompany());
        if (cmd.active() != null) c.setActive(cmd.active());
        if (cmd.defaultPaymentTerms() != null) {
            c.setDefaultPaymentTerms(cmd.defaultPaymentTerms().isBlank()
                    ? null
                    : PaymentTermsUtils.normalizeCompanyDefaultTerms(cmd.defaultPaymentTerms()).name());
        }
        if (Boolean.TRUE.equals(cmd.clearCreditLimit())) {
            c.setCreditLimit(null);
        } else if (cmd.creditLimit() != null) {
            if (cmd.creditLimit().compareTo(BigDecimal.ZERO) < 0) {
                throw new ValidationException("creditLimit must be >= 0");
            }
            c.setCreditLimit(Money.round(cmd.creditLimit()));
        }
        if (cmd.creditHold() != null) {
            c.setCreditHold(cmd.creditHold());
            if (!cmd.creditHold()) {
                c.setCreditHoldReason(null);
            }
        }
        if (cmd.creditHoldReason() != null) {
            c.setCreditHoldReason(cmd.creditHoldReason().isBlank() ? null : cmd.creditHoldReason().trim());
        }

        Company saved = companyRepository.saveAndFlush(c);
        CompanySnapshot after = toCompanySnapshot(saved);
        boolean creditChanged = (prevLimit == null && saved.getCreditLimit() != null)
                || (prevLimit != null && (saved.getCreditLimit() == null || prevLimit.compareTo(saved.getCreditLimit()) != 0))
                || prevHold != saved.isCreditHold()
                || !Objects.equals(before.creditHoldReason(), after.creditHoldReason());
        boolean profileChanged = !Objects.equals(before.name(), after.name())
                || !Objects.equals(before.description(), after.description())
                || !Objects.equals(before.website(), after.website())
                || !Objects.equals(before.currency(), after.currency())
                || before.supplier() != after.supplier()
                || before.customer() != after.customer()
                || before.manufacturer() != after.manufacturer()
                || !Objects.equals(before.taxId(), after.taxId())
                || !Objects.equals(before.defaultPaymentTerms(), after.defaultPaymentTerms());
        auditRecorder.record(PartnerAuditEntry.editCompany(before, after, creditChanged && !profileChanged));
        return toCompanyView(saved);
    }

    @Transactional
    public CompanyView clearCreditLimit(UUID id) {
        Company c = requireEditableCompany(id);
        CompanySnapshot before = toCompanySnapshot(c);
        c.setCreditLimit(null);
        Company saved = companyRepository.saveAndFlush(c);
        auditRecorder.record(PartnerAuditEntry.editCompany(before, toCompanySnapshot(saved), true));
        return toCompanyView(saved);
    }

    @Transactional
    public void deleteCompany(UUID id) {
        Company c = requireEditableCompany(id);
        CompanySnapshot snap = toCompanySnapshot(c);
        companyRepository.delete(c);
        auditRecorder.record(PartnerAuditEntry.deleteCompany(snap));
    }

    @Transactional(readOnly = true)
    public List<ContactView> listContacts(UUID companyId) {
        requireCompany(companyId);
        return contactRepository.findByCompanyIdOrderByPrimaryContactDescNameAsc(companyId).stream()
                .map(this::toContactView)
                .toList();
    }

    @Transactional
    public ContactView createContact(UUID companyId, CreateContactCommand cmd) {
        Company company = requireEditableCompany(companyId);
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new ValidationException("Contact name is required");
        }
        Contact c = new Contact();
        c.setCompanyId(companyId);
        c.setName(cmd.name().trim());
        c.setRoleTitle(cmd.roleTitle());
        c.setEmail(cmd.email());
        c.setPhone(cmd.phone());
        c.setPrimaryContact(Boolean.TRUE.equals(cmd.primaryContact()));
        Contact saved = contactRepository.saveAndFlush(c);
        auditRecorder.record(PartnerAuditEntry.createContact(toContactSnapshot(saved, company.getName())));
        return toContactView(saved);
    }

    @Transactional
    public ContactView updateContact(UUID companyId, UUID contactId, CreateContactCommand cmd) {
        Company company = requireEditableCompany(companyId);
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new ValidationException("Contact name is required");
        }
        Contact c = contactRepository.findById(contactId)
                .filter(ct -> ct.getCompanyId().equals(companyId))
                .orElseThrow(() -> new ResourceNotFoundException("Contact not found"));
        ContactSnapshot before = toContactSnapshot(c, company.getName());
        c.setName(cmd.name().trim());
        c.setRoleTitle(cmd.roleTitle());
        c.setEmail(cmd.email());
        c.setPhone(cmd.phone());
        if (cmd.primaryContact() != null) {
            c.setPrimaryContact(cmd.primaryContact());
        }
        Contact saved = contactRepository.saveAndFlush(c);
        auditRecorder.record(PartnerAuditEntry.editContact(before, toContactSnapshot(saved, company.getName())));
        return toContactView(saved);
    }

    @Transactional
    public void deleteContact(UUID companyId, UUID contactId) {
        Company company = requireEditableCompany(companyId);
        Contact c = contactRepository.findById(contactId)
                .filter(ct -> ct.getCompanyId().equals(companyId))
                .orElseThrow(() -> new ResourceNotFoundException("Contact not found"));
        ContactSnapshot snap = toContactSnapshot(c, company.getName());
        contactRepository.delete(c);
        auditRecorder.record(PartnerAuditEntry.deleteContact(snap));
    }

    @Transactional(readOnly = true)
    public List<AddressView> listAddresses(UUID companyId) {
        requireCompany(companyId);
        return addressRepository.findByCompanyIdOrderByLabelAsc(companyId).stream()
                .map(this::toAddressView)
                .toList();
    }

    @Transactional
    public AddressView createAddress(UUID companyId, CreateAddressCommand cmd) {
        Company company = requireEditableCompany(companyId);
        if (cmd.label() == null || cmd.label().isBlank() || cmd.line1() == null || cmd.line1().isBlank()) {
            throw new ValidationException("Address label and line1 are required");
        }
        Address a = new Address();
        a.setCompanyId(companyId);
        a.setLabel(cmd.label().trim());
        a.setLine1(cmd.line1().trim());
        a.setLine2(cmd.line2());
        a.setCity(cmd.city());
        a.setStateRegion(cmd.stateRegion());
        a.setPostalCode(cmd.postalCode());
        a.setCountry(cmd.country() != null && !cmd.country().isBlank() ? cmd.country().trim() : "SL");
        a.setPrimaryShipping(Boolean.TRUE.equals(cmd.primaryShipping()));
        a.setPrimaryBilling(Boolean.TRUE.equals(cmd.primaryBilling()));
        Address saved = addressRepository.saveAndFlush(a);
        auditRecorder.record(PartnerAuditEntry.createAddress(toAddressSnapshot(saved, company.getName())));
        return toAddressView(saved);
    }

    @Transactional
    public AddressView updateAddress(UUID companyId, UUID addressId, CreateAddressCommand cmd) {
        Company company = requireEditableCompany(companyId);
        if (cmd.label() == null || cmd.label().isBlank() || cmd.line1() == null || cmd.line1().isBlank()) {
            throw new ValidationException("Address label and line1 are required");
        }
        Address a = addressRepository.findById(addressId)
                .filter(ad -> ad.getCompanyId().equals(companyId))
                .orElseThrow(() -> new ResourceNotFoundException("Address not found"));
        AddressSnapshot before = toAddressSnapshot(a, company.getName());
        a.setLabel(cmd.label().trim());
        a.setLine1(cmd.line1().trim());
        a.setLine2(cmd.line2());
        a.setCity(cmd.city());
        a.setStateRegion(cmd.stateRegion());
        a.setPostalCode(cmd.postalCode());
        a.setCountry(cmd.country() != null && !cmd.country().isBlank() ? cmd.country().trim() : "SL");
        if (cmd.primaryShipping() != null) {
            a.setPrimaryShipping(cmd.primaryShipping());
        }
        if (cmd.primaryBilling() != null) {
            a.setPrimaryBilling(cmd.primaryBilling());
        }
        Address saved = addressRepository.saveAndFlush(a);
        auditRecorder.record(PartnerAuditEntry.editAddress(before, toAddressSnapshot(saved, company.getName())));
        return toAddressView(saved);
    }

    @Transactional
    public void deleteAddress(UUID companyId, UUID addressId) {
        Company company = requireEditableCompany(companyId);
        Address a = addressRepository.findById(addressId)
                .filter(ad -> ad.getCompanyId().equals(companyId))
                .orElseThrow(() -> new ResourceNotFoundException("Address not found"));
        AddressSnapshot snap = toAddressSnapshot(a, company.getName());
        addressRepository.delete(a);
        auditRecorder.record(PartnerAuditEntry.deleteAddress(snap));
    }

    private ContactView toContactView(Contact c) {
        return new ContactView(
                c.getId(), c.getCompanyId(), c.getName(), c.getRoleTitle(),
                c.getEmail(), c.getPhone(), c.isPrimaryContact()
        );
    }

    private AddressView toAddressView(Address a) {
        return new AddressView(
                a.getId(), a.getCompanyId(), a.getLabel(), a.getLine1(), a.getLine2(),
                a.getCity(), a.getStateRegion(), a.getPostalCode(), a.getCountry(),
                a.isPrimaryShipping(), a.isPrimaryBilling()
        );
    }

    // =========================================================================
    // 3.2 ManufacturerPart, SupplierPart & SupplierPriceBreak
    // =========================================================================

    @Transactional(readOnly = true)
    public Page<ManufacturerPartView> listManufacturerPartsForPart(UUID partId, Pageable pageable) {
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(partId);
        Page<ManufacturerPart> page = manufacturerPartRepository.findByPartIdOrderByMpnAsc(partId, pageable);
        List<ManufacturerPart> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(mp -> new ManufacturerPartView(mp.getId(), part.id(), part.ipn(), part.name(),
                    mp.getManufacturerId(), "Unknown", mp.getMpn(), mp.getDescription(), mp.getDatasheetUrl(), mp.getCreatedAt()));
        }
        List<UUID> mfrIds = content.stream().map(ManufacturerPart::getManufacturerId).distinct().toList();
        Map<UUID, Company> mfrsById = new HashMap<>();
        for (Company c : companyRepository.findAllById(mfrIds)) {
            mfrsById.put(c.getId(), c);
        }
        return page.map(mp -> {
            Company mfr = mfrsById.get(mp.getManufacturerId());
            return new ManufacturerPartView(
                    mp.getId(),
                    part.id(),
                    part.ipn(),
                    part.name(),
                    mp.getManufacturerId(),
                    mfr != null ? mfr.getName() : "Unknown",
                    mp.getMpn(),
                    mp.getDescription(),
                    mp.getDatasheetUrl(),
                    mp.getCreatedAt()
            );
        });
    }

    @Transactional(readOnly = true)
    public Page<ManufacturerPartView> listManufacturerPartsForCompany(UUID manufacturerId, Pageable pageable) {
        Company mfr = requireCompany(manufacturerId);
        Page<ManufacturerPart> page = manufacturerPartRepository.findByManufacturerIdOrderByMpnAsc(manufacturerId, pageable);
        List<ManufacturerPart> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(mp -> new ManufacturerPartView(mp.getId(), mp.getPartId(), "", "",
                    mfr.getId(), mfr.getName(), mp.getMpn(), mp.getDescription(), mp.getDatasheetUrl(), mp.getCreatedAt()));
        }
        List<UUID> partIds = content.stream().map(ManufacturerPart::getPartId).distinct().toList();
        Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);
        return page.map(mp -> {
            CatalogReadPort.PartSummary part = partsById.get(mp.getPartId());
            return new ManufacturerPartView(
                    mp.getId(),
                    mp.getPartId(),
                    part != null ? part.ipn() : "",
                    part != null ? part.name() : "",
                    mfr.getId(),
                    mfr.getName(),
                    mp.getMpn(),
                    mp.getDescription(),
                    mp.getDatasheetUrl(),
                    mp.getCreatedAt()
            );
        });
    }

    @Transactional
    public ManufacturerPartView createManufacturerPart(CreateManufacturerPartCommand cmd) {
        if (cmd.partId() == null || cmd.manufacturerId() == null || cmd.mpn() == null || cmd.mpn().isBlank()) {
            throw new ValidationException("partId, manufacturerId, and mpn are required");
        }
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(cmd.partId());
        Company mfr = requireCompany(cmd.manufacturerId());
        if (!mfr.isManufacturer()) {
            throw new BusinessRuleException("COMPANY_NOT_A_MANUFACTURER: Company '" + mfr.getName() + "' does not have the manufacturer role flag enabled"
            );
        }
        String mpn = cmd.mpn().trim();
        if (manufacturerPartRepository.existsByManufacturerIdAndMpnIgnoreCase(mfr.getId(), mpn)) {
            throw new ConflictException("Manufacturer part '" + mpn + "' already exists for " + mfr.getName());
        }

        ManufacturerPart mp = new ManufacturerPart();
        mp.setPartId(part.id());
        mp.setManufacturerId(mfr.getId());
        mp.setMpn(mpn);
        mp.setDescription(cmd.description());
        mp.setDatasheetUrl(cmd.datasheetUrl());
        ManufacturerPart saved = manufacturerPartRepository.saveAndFlush(mp);
        auditRecorder.record(PartnerAuditEntry.createManufacturerPart(new ManufacturerPartSnapshot(
                saved.getId(), part.id(), part.ipn(), mfr.getId(), mfr.getName(), saved.getMpn(), saved.getDescription()
        )));

        return new ManufacturerPartView(
                saved.getId(),
                part.id(),
                part.ipn(),
                part.name(),
                mfr.getId(),
                mfr.getName(),
                saved.getMpn(),
                saved.getDescription(),
                saved.getDatasheetUrl(),
                saved.getCreatedAt()
        );
    }

    @Transactional(readOnly = true)
    public Page<SupplierPartView> listSupplierPartsForPart(UUID partId, Pageable pageable) {
        catalogReadPort.requirePartSummary(partId);
        return enrichSupplierPartPage(supplierPartRepository.findRegisteredByPartId(partId, pageable));
    }

    @Transactional(readOnly = true)
    public Page<SupplierPartView> listSupplierPartsForCompany(UUID supplierId, String q, Pageable pageable) {
        requireCompany(supplierId);
        String trimmedQ = (q != null && !q.isBlank()) ? q.trim() : null;
        return enrichSupplierPartPage(supplierPartRepository.findBySupplierIdWithQuery(supplierId, trimmedQ, pageable));
    }

    @Transactional(readOnly = true)
    public SupplierSkuAvailabilityView checkSupplierSkuAvailability(UUID supplierId, String sku) {
        requireCompany(supplierId);
        if (sku == null || sku.isBlank()) {
            return new SupplierSkuAvailabilityView(true, null, null, null, null, null);
        }
        String normalizedSku = sku.trim().toUpperCase(Locale.ROOT);
        return supplierPartRepository.findBySupplierIdAndSkuIgnoreCase(supplierId, normalizedSku)
                .map(sp -> {
                    CatalogReadPort.PartSummary part = catalogReadPort.findPartSummary(sp.getPartId()).orElse(null);
                    return new SupplierSkuAvailabilityView(
                            false,
                            sp.getId(),
                            sp.getSku(),
                            sp.getPartId(),
                            part != null ? part.ipn() : null,
                            part != null ? part.name() : null
                    );
                })
                .orElseGet(() -> new SupplierSkuAvailabilityView(true, null, null, null, null, null));
    }

    @Transactional(readOnly = true)
    public SupplierPartView getSupplierPart(UUID id) {
        SupplierPart sp = requireSupplierPart(id);
        return enrichSupplierPart(sp);
    }

    @Transactional(readOnly = true)
    public Optional<SupplierPartView> findByCustomBarcode(String barcode) {
        if (barcode == null || barcode.isBlank()) {
            return Optional.empty();
        }
        String trimmed = barcode.trim();
        Optional<SupplierPart> exact = supplierPartRepository.findByCustomBarcode(trimmed);
        if (exact.isPresent()) {
            return exact.map(this::enrichSupplierPart);
        }
        List<SupplierPart> ci = supplierPartRepository.findTop2ByCustomBarcodeIgnoreCase(trimmed);
        return ci.size() == 1 ? Optional.of(enrichSupplierPart(ci.getFirst())) : Optional.empty();
    }

    @Transactional(readOnly = true)
    public Optional<UUID> findSupplierPartIdByExactBarcode(String barcode) {
        if (barcode == null || barcode.isBlank()) {
            return Optional.empty();
        }
        return supplierPartRepository.findByCustomBarcode(barcode.trim()).map(SupplierPart::getId);
    }

    @Transactional(readOnly = true)
    public Optional<UUID> findSupplierPartIdByBarcodeIgnoreCaseUnambiguous(String barcode) {
        if (barcode == null || barcode.isBlank()) {
            return Optional.empty();
        }
        List<SupplierPart> ci = supplierPartRepository.findTop2ByCustomBarcodeIgnoreCase(barcode.trim());
        return ci.size() == 1 ? Optional.of(ci.getFirst().getId()) : Optional.empty();
    }

    @Transactional
    public SupplierPartView createSupplierPart(CreateSupplierPartCommand cmd) {
        if (cmd.partId() == null || cmd.supplierId() == null || cmd.sku() == null || cmd.sku().isBlank()) {
            throw new ValidationException("partId, supplierId, and sku are required");
        }
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(cmd.partId());
        if (part.isService()) {
            throw new BusinessRuleException("SERVICE_NOT_PURCHASEABLE: '" + part.ipn() + "' is a service and cannot have suppliers");
        }
        Company supplier = requireEditableCompany(cmd.supplierId());
        if (!supplier.isSupplier()) {
            throw new BusinessRuleException("COMPANY_NOT_A_SUPPLIER: Company '" + supplier.getName() + "' does not have the supplier role flag enabled"
            );
        }
        if (cmd.manufacturerPartId() != null) {
            ManufacturerPart mp = manufacturerPartRepository.findById(cmd.manufacturerPartId())
                    .orElseThrow(() -> new ResourceNotFoundException("Manufacturer part not found"));
            if (!mp.getPartId().equals(part.id())) {
                throw new BusinessRuleException("ManufacturerPart belongs to a different internal Part");
            }
        }

        String sku = cmd.sku().trim().toUpperCase(Locale.ROOT);
        if (sku.length() > 120) {
            throw new ValidationException("Vendor SKU must be at most 120 characters");
        }
        if (supplierPartRepository.existsBySupplierIdAndSkuIgnoreCase(supplier.getId(), sku)) {
            throw new ConflictException("Supplier SKU '" + sku + "' already exists for " + supplier.getName());
        }

        String currency = currencyService.requireTenantBaseCurrency(cmd.currency());

        BigDecimal packQty = cmd.packQuantity() != null ? cmd.packQuantity() : BigDecimal.ONE;
        if (packQty.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("packQuantity must be positive");
        }

        SupplierPart sp = new SupplierPart();
        sp.setPartId(part.id());
        sp.setSupplierId(supplier.getId());
        sp.setManufacturerPartId(cmd.manufacturerPartId());
        sp.setSku(sku);
        sp.setDescription(cmd.description());
        sp.setPackQuantity(packQty);
        sp.setMoq(cmd.moq() != null && cmd.moq().compareTo(BigDecimal.ZERO) > 0 ? cmd.moq() : BigDecimal.ONE);
        sp.setMultiple(cmd.multiple() != null && cmd.multiple().compareTo(BigDecimal.ZERO) > 0 ? cmd.multiple() : BigDecimal.ONE);
        sp.setLeadTimeDays(cmd.leadTimeDays());
        sp.setCurrency(currency);
        sp.setCustomBarcode(cmd.customBarcode() != null && !cmd.customBarcode().isBlank() ? cmd.customBarcode().trim() : null);
        sp.setActive(true);

        SupplierPart saved = supplierPartRepository.saveAndFlush(sp);
        auditRecorder.record(PartnerAuditEntry.createSupplierPart(
                toSupplierPartSnapshot(saved, part.ipn(), supplier.getName())
        ));
        return enrichSupplierPart(saved);
    }

    @Transactional
    public SupplierPartView updateSupplierPart(UUID supplierPartId, UpdateSupplierPartCommand cmd) {
        SupplierPart sp = requireSupplierPart(supplierPartId);
        if (cmd.sku() == null || cmd.sku().isBlank()) {
            throw new ValidationException("sku is required");
        }
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(sp.getPartId());
        Company supplier = requireEditableCompany(sp.getSupplierId());
        SupplierPartSnapshot before = toSupplierPartSnapshot(sp, part.ipn(), supplier.getName());

        String nextSku = cmd.sku().trim().toUpperCase(Locale.ROOT);
        if (nextSku.length() > 120) {
            throw new ValidationException("Vendor SKU must be at most 120 characters");
        }
        if (!nextSku.equalsIgnoreCase(sp.getSku())
                && supplierPartRepository.existsBySupplierIdAndSkuIgnoreCase(supplier.getId(), nextSku)) {
            throw new ConflictException("Supplier SKU '" + nextSku + "' already exists for " + supplier.getName());
        }

        String currency = currencyService.requireTenantBaseCurrency(cmd.currency());

        if (cmd.packQuantity() != null) {
            if (cmd.packQuantity().compareTo(BigDecimal.ZERO) <= 0) {
                throw new ValidationException("packQuantity must be positive");
            }
            if (cmd.packQuantity().compareTo(sp.getPackQuantity()) != 0) {
                sp.setPackQuantity(cmd.packQuantity().setScale(4, RoundingMode.HALF_UP));
            }
        }
        if (cmd.moq() != null) {
            if (cmd.moq().compareTo(BigDecimal.ZERO) <= 0) {
                throw new ValidationException("moq must be positive");
            }
            if (cmd.moq().compareTo(sp.getMoq()) != 0) {
                sp.setMoq(cmd.moq().setScale(4, RoundingMode.HALF_UP));
            }
        }
        if (cmd.multiple() != null) {
            if (cmd.multiple().compareTo(BigDecimal.ZERO) <= 0) {
                throw new ValidationException("multiple must be positive");
            }
            if (cmd.multiple().compareTo(sp.getMultiple()) != 0) {
                sp.setMultiple(cmd.multiple().setScale(4, RoundingMode.HALF_UP));
            }
        }

        sp.setSku(nextSku);
        if (cmd.description() != null) {
            sp.setDescription(cmd.description().isBlank() ? null : cmd.description().trim());
        }
        if (cmd.leadTimeDays() != null) {
            sp.setLeadTimeDays(cmd.leadTimeDays());
        }
        sp.setCurrency(currency);
        if (cmd.customBarcode() != null) {
            sp.setCustomBarcode(cmd.customBarcode().isBlank() ? null : cmd.customBarcode().trim());
        }
        if (cmd.active() != null) {
            sp.setActive(cmd.active());
        }

        SupplierPart saved = supplierPartRepository.saveAndFlush(sp);
        auditRecorder.record(PartnerAuditEntry.editSupplierPart(
                before,
                toSupplierPartSnapshot(saved, part.ipn(), supplier.getName())
        ));
        return enrichSupplierPart(saved);
    }

    @Transactional
    public void deleteSupplierPart(UUID supplierPartId) {
        SupplierPart sp = requireSupplierPart(supplierPartId);
        requireEditableCompany(sp.getSupplierId());
        boolean inUse = supplierPartUsagePorts.stream()
                .anyMatch(port -> port.isSupplierPartInUse(supplierPartId));
        if (inUse) {
            throw new ConflictException(
                    "Cannot remove supplier SKU '" + sp.getSku() + "' because it is used on existing purchase orders"
            );
        }
        CatalogReadPort.PartSummary part = catalogReadPort.findPartSummary(sp.getPartId()).orElse(null);
        Company supplier = companyRepository.findById(sp.getSupplierId()).orElse(null);
        SupplierPartSnapshot before = toSupplierPartSnapshot(
                sp,
                part != null ? part.ipn() : "",
                supplier != null ? supplier.getName() : "Unknown"
        );
        supplierPartRepository.delete(sp);
        supplierPartRepository.flush();
        auditRecorder.record(PartnerAuditEntry.deleteSupplierPart(before));
    }

    private SupplierPartSnapshot toSupplierPartSnapshot(SupplierPart sp, String partIpn, String supplierName) {
        return new SupplierPartSnapshot(
                sp.getId(), sp.getPartId(), partIpn, sp.getSupplierId(), supplierName,
                sp.getSku(), sp.getManufacturerPartId(), sp.getPackQuantity(),
                sp.getMoq(), sp.getMultiple(), sp.getLeadTimeDays(), sp.getDescription(),
                sp.getCurrency(), sp.getCustomBarcode(), sp.isActive()
        );
    }

    @Transactional
    public SupplierPriceBreakView upsertPriceBreak(UUID supplierPartId, UpsertPriceBreakCommand cmd) {
        SupplierPart sp = requireSupplierPart(supplierPartId);
        requireEditableCompany(sp.getSupplierId());
        if (cmd.minQuantity() == null || cmd.minQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("minQuantity must be positive");
        }
        if (cmd.unitPrice() == null || cmd.unitPrice().compareTo(BigDecimal.ZERO) < 0) {
            throw new ValidationException("unitPrice cannot be negative");
        }

        String currency = currencyService.requireTenantBaseCurrency(cmd.currency());

        List<SupplierPriceBreak> existingList = priceBreakRepository.findBySupplierPartIdOrderByMinQuantityAsc(supplierPartId);
        SupplierPriceBreak existingPb = existingList.stream()
                .filter(b -> b.getMinQuantity().compareTo(cmd.minQuantity()) == 0)
                .findFirst()
                .orElse(null);
        SupplierPriceBreakSnapshot beforePb = existingPb != null ? toPriceBreakSnapshot(existingPb, sp.getSku()) : null;
        SupplierPriceBreak pb = existingPb != null ? existingPb : new SupplierPriceBreak();
        if (existingPb == null) {
            pb.setSupplierPartId(supplierPartId);
            pb.setMinQuantity(cmd.minQuantity());
        }

        pb.setUnitPrice(cmd.unitPrice());
        pb.setCurrency(currency);
        SupplierPriceBreak saved = priceBreakRepository.saveAndFlush(pb);
        auditRecorder.record(PartnerAuditEntry.upsertPriceBreak(beforePb, toPriceBreakSnapshot(saved, sp.getSku())));
        return toPriceBreakView(saved, sp.getPackQuantity(), currency);
    }

    @Transactional
    public void deletePriceBreak(UUID supplierPartId, UUID priceBreakId) {
        SupplierPart sp = requireSupplierPart(supplierPartId);
        SupplierPriceBreak pb = priceBreakRepository.findById(priceBreakId)
                .filter(b -> b.getSupplierPartId().equals(supplierPartId))
                .orElseThrow(() -> new ResourceNotFoundException("Price break not found"));
        SupplierPriceBreakSnapshot snap = toPriceBreakSnapshot(pb, sp.getSku());
        priceBreakRepository.delete(pb);
        auditRecorder.record(PartnerAuditEntry.deletePriceBreak(snap));
    }

    private CompanySnapshot toCompanySnapshot(Company c) {
        return new CompanySnapshot(
                c.getId(), c.getName(), c.getDescription(), c.getWebsite(), c.getDefaultCurrency(),
                c.isSupplier(), c.isCustomer(), c.isManufacturer(), c.getTaxId(),
                c.getDefaultPaymentTerms(), c.getCreditLimit(), c.isCreditHold(), c.getCreditHoldReason()
        );
    }

    private ContactSnapshot toContactSnapshot(Contact c, String companyName) {
        return new ContactSnapshot(c.getId(), c.getCompanyId(), companyName, c.getName(), c.getRoleTitle(), c.getEmail(), c.getPhone());
    }

    private AddressSnapshot toAddressSnapshot(Address a, String companyName) {
        return new AddressSnapshot(
                a.getId(), a.getCompanyId(), companyName, a.getLabel(), a.getLine1(), a.getLine2(),
                a.getCity(), a.getStateRegion(), a.getPostalCode(), a.getCountry(),
                a.isPrimaryShipping(), a.isPrimaryBilling()
        );
    }

    private SupplierPriceBreakSnapshot toPriceBreakSnapshot(SupplierPriceBreak pb, String sku) {
        return new SupplierPriceBreakSnapshot(pb.getId(), pb.getSupplierPartId(), sku, pb.getMinQuantity(), pb.getUnitPrice(), pb.getCurrency());
    }

    /**
     * Resolves the best applicable SupplierPriceBreak for an ordered pack quantity.
     */
    @Transactional(readOnly = true)
    public Optional<SupplierPriceBreakView> resolveBestPriceBreak(UUID supplierPartId, BigDecimal orderQuantityPacks) {
        SupplierPart sp = requireSupplierPart(supplierPartId);
        String baseCurrency = currencyService.getTenantBaseCurrency();
        List<SupplierPriceBreak> breaks = priceBreakRepository.findBySupplierPartIdOrderByMinQuantityAsc(supplierPartId);
        if (breaks.isEmpty()) {
            return Optional.empty();
        }
        SupplierPriceBreak best = breaks.getFirst();
        for (SupplierPriceBreak b : breaks) {
            if (b.getMinQuantity().compareTo(orderQuantityPacks) <= 0) {
                best = b;
            }
        }
        return Optional.of(toPriceBreakView(best, sp.getPackQuantity(), baseCurrency));
    }

    // =========================================================================
    // 3.4 Supplier Part CSV / XLSX Importer
    // =========================================================================

    @Transactional
    public boolean commitImportedSupplierPartRow(Map<String, String> mappedRow) {
        String ipn = mappedRow.getOrDefault("ipn", "").trim();
        String supplierName = mappedRow.getOrDefault("supplierName", "").trim();
        String sku = mappedRow.getOrDefault("sku", "").trim().toUpperCase(Locale.ROOT);
        if (ipn.isEmpty() || supplierName.isEmpty() || sku.isEmpty()) {
            return false;
        }
        if (sku.length() > 120) {
            throw new ValidationException("Vendor SKU must be at most 120 characters");
        }
        CatalogReadPort.PartSummary part = catalogReadPort.findFirstPartByIpn(ipn)
                .orElseThrow(() -> new ResourceNotFoundException("Part not found for IPN: " + ipn));

        Company supplier = companyRepository.findByNameIgnoreCase(supplierName)
                .orElseGet(() -> {
                    Company c = new Company();
                    c.setName(supplierName);
                    c.setSupplier(true);
                    c.setDefaultCurrency(currencyService.getTenantBaseCurrency());
                    return companyRepository.saveAndFlush(c);
                });

        BigDecimal parsedPackQty = BigDecimal.ONE;
        String packStr = mappedRow.getOrDefault("packQuantity", "1").trim();
        if (!packStr.isEmpty()) {
            try {
                parsedPackQty = new BigDecimal(packStr);
            } catch (NumberFormatException ignored) {
            }
        }
        final BigDecimal packQty = parsedPackQty;
        final String currency = currencyService.requireTenantBaseCurrency(mappedRow.get("currency"));

        SupplierPartView spView = supplierPartRepository.findBySupplierIdAndSkuIgnoreCase(supplier.getId(), sku)
                .map(this::enrichSupplierPart)
                .orElseGet(() -> createSupplierPart(new CreateSupplierPartCommand(
                        part.id(), supplier.getId(), null, sku,
                        mappedRow.getOrDefault("description", "").trim(),
                        packQty, BigDecimal.ONE, BigDecimal.ONE, null, currency, null
                )));

        String priceStr = mappedRow.getOrDefault("unitPrice", "").trim();
        if (!priceStr.isEmpty()) {
            try {
                BigDecimal unitPrice = new BigDecimal(priceStr);
                upsertPriceBreak(spView.id(), new UpsertPriceBreakCommand(BigDecimal.ONE, unitPrice, currency));
            } catch (NumberFormatException ignored) {
            }
        }
        return true;
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /** The shared walk-in record holds the orders of unrelated people, so it is not a profile that users maintain. */
    private Company requireEditableCompany(UUID id) {
        Company c = requireCompany(id);
        if (c.isSharedWalkInRecord()) {
            throw new BusinessRuleException("WALK_IN_RECORD_PROTECTED",
                    "'" + c.getName() + "' is a system record for walk-in orders and cannot be changed or deleted.");
        }
        return c;
    }

    @Transactional(readOnly = true)
    public Company requireCompany(UUID id) {
        return companyRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Company not found: " + id));
    }

    @Transactional(readOnly = true)
    public SupplierPart requireSupplierPart(UUID id) {
        return supplierPartRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier part not found: " + id));
    }

    private Page<SupplierPartView> enrichSupplierPartPage(Page<SupplierPart> page) {
        List<SupplierPart> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(sp -> toSupplierPartView(sp, null, null, null, List.of()));
        }
        List<UUID> partIds = content.stream().map(SupplierPart::getPartId).distinct().toList();
        List<UUID> supplierIds = content.stream().map(SupplierPart::getSupplierId).distinct().toList();
        List<UUID> mpIds = content.stream()
                .map(SupplierPart::getManufacturerPartId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        List<UUID> spIds = content.stream().map(SupplierPart::getId).toList();

        Map<UUID, CatalogReadPort.PartSummary> partsById = catalogReadPort.getPartSummaries(partIds);
        Map<UUID, Company> suppliersById = new HashMap<>();
        for (Company c : companyRepository.findAllById(supplierIds)) {
            suppliersById.put(c.getId(), c);
        }
        Map<UUID, ManufacturerPart> mpsById = new HashMap<>();
        if (!mpIds.isEmpty()) {
            for (ManufacturerPart mp : manufacturerPartRepository.findAllById(mpIds)) {
                mpsById.put(mp.getId(), mp);
            }
        }
        String baseCurrency = currencyService.getTenantBaseCurrency();
        Map<UUID, List<SupplierPriceBreakView>> breaksBySp = new HashMap<>();
        Map<UUID, BigDecimal> packBySp = new HashMap<>();
        for (SupplierPart sp : content) {
            packBySp.put(sp.getId(), sp.getPackQuantity());
        }
        for (SupplierPriceBreak pb : priceBreakRepository.findBySupplierPartIdInOrderByMinQuantityAsc(spIds)) {
            breaksBySp.computeIfAbsent(pb.getSupplierPartId(), k -> new ArrayList<>())
                    .add(toPriceBreakView(pb, packBySp.get(pb.getSupplierPartId()), baseCurrency));
        }

        return page.map(sp -> toSupplierPartView(
                sp,
                partsById.get(sp.getPartId()),
                suppliersById.get(sp.getSupplierId()),
                sp.getManufacturerPartId() != null ? mpsById.get(sp.getManufacturerPartId()) : null,
                breaksBySp.getOrDefault(sp.getId(), List.of())
        ));
    }

    private SupplierPartView enrichSupplierPart(SupplierPart sp) {
        CatalogReadPort.PartSummary part = catalogReadPort.requirePartSummary(sp.getPartId());
        Company supplier = companyRepository.findById(sp.getSupplierId()).orElse(null);
        ManufacturerPart mp = sp.getManufacturerPartId() != null
                ? manufacturerPartRepository.findById(sp.getManufacturerPartId()).orElse(null)
                : null;
        String baseCurrency = currencyService.getTenantBaseCurrency();
        List<SupplierPriceBreakView> breaks = priceBreakRepository.findBySupplierPartIdOrderByMinQuantityAsc(sp.getId()).stream()
                .map(pb -> toPriceBreakView(pb, sp.getPackQuantity(), baseCurrency))
                .toList();
        return toSupplierPartView(sp, part, supplier, mp, breaks);
    }

    private SupplierPartView toSupplierPartView(
            SupplierPart sp,
            CatalogReadPort.PartSummary part,
            Company supplier,
            ManufacturerPart mp,
            List<SupplierPriceBreakView> breaks
    ) {
        return new SupplierPartView(
                sp.getId(),
                sp.getPartId(),
                part != null ? part.ipn() : "",
                part != null ? part.name() : "",
                part != null ? part.unit() : "pcs",
                sp.getSupplierId(),
                supplier != null ? supplier.getName() : "Unknown",
                sp.getManufacturerPartId(),
                mp != null ? mp.getMpn() : null,
                sp.getSku(),
                sp.getDescription(),
                sp.getPackQuantity(),
                sp.getMoq(),
                sp.getMultiple(),
                sp.getLeadTimeDays(),
                sp.getCurrency(),
                sp.getCustomBarcode(),
                sp.isActive(),
                breaks,
                sp.getCreatedAt()
        );
    }

    private SupplierPriceBreakView toPriceBreakView(SupplierPriceBreak pb, BigDecimal packQuantity, String baseCurrency) {
        BigDecimal convertedPack = currencyService.convert(pb.getUnitPrice(), pb.getCurrency(), baseCurrency);
        BigDecimal safePack = (packQuantity != null && packQuantity.compareTo(BigDecimal.ZERO) > 0) ? packQuantity : BigDecimal.ONE;
        BigDecimal convertedInternalUnit = convertedPack.divide(safePack, 4, RoundingMode.HALF_UP);
        return new SupplierPriceBreakView(
                pb.getId(),
                pb.getSupplierPartId(),
                pb.getMinQuantity(),
                pb.getUnitPrice(),
                pb.getCurrency(),
                baseCurrency,
                convertedPack,
                convertedInternalUnit
        );
    }

    private static CompanyView toCompanyView(Company c) {
        return new CompanyView(
                c.getId(),
                c.getName(),
                c.getCode(),
                c.getDescription(),
                c.getWebsite(),
                c.getEmail(),
                c.getPhone(),
                c.getTaxId(),
                c.getDefaultCurrency(),
                c.isSupplier(),
                c.isManufacturer(),
                c.isCustomer(),
                c.isInternalCompany(),
                c.isActive(),
                c.getDefaultPaymentTerms(),
                c.getCreditLimit(),
                c.isCreditHold(),
                c.getCreditHoldReason(),
                c.getCreatedAt(),
                c.getUpdatedAt(),
                c.isSharedWalkInRecord()
        );
    }
}
