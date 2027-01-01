package com.ims.partner.spi;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Public read port for Companies, Supplier Parts, and Price Breaks.
 * Never exposes JPA @Entity instances outside com.ims.partner.
 */
public interface PartnerReadPort {

    record CompanySummary(
            UUID id,
            String name,
            String code,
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
            boolean walkIn
    ) {}

    record SupplierPriceBreakSummary(
            UUID id,
            BigDecimal minQuantity,
            BigDecimal unitPrice,
            String currency,
            BigDecimal convertedInternalUnitPriceInBase
    ) {}

    record SupplierPartSummary(
            UUID id,
            UUID partId,
            UUID supplierId,
            String sku,
            BigDecimal packQuantity,
            String currency,
            List<SupplierPriceBreakSummary> priceBreaks
    ) {}

    record SupplierPartDetailSummary(
            UUID id,
            UUID partId,
            UUID supplierId,
            String supplierName,
            String sku,
            BigDecimal packQuantity,
            BigDecimal moq,
            BigDecimal multiple,
            Integer leadTimeDays,
            String currency,
            boolean active,
            List<SupplierPriceBreakSummary> priceBreaks
    ) {}

    CompanySummary requireCompanySummary(UUID companyId);

    /** Locks the company until the transaction ends, so that two orders cannot use the same remaining credit. */
    void lockForCreditCheck(UUID companyId);

    /** The billing address, or the first address on record. Empty when the company has none. */
    List<String> getBillingAddressLines(UUID companyId);

    Map<UUID, CompanySummary> getCompanySummaries(Collection<UUID> companyIds);

    SupplierPartSummary getSupplierPart(UUID supplierPartId);

    Map<UUID, SupplierPartSummary> getSupplierPartSummaries(Collection<UUID> supplierPartIds);

    List<SupplierPartSummary> listSupplierPartsForPart(UUID partId);

    default List<SupplierPartDetailSummary> listSupplierPartDetailsForPart(UUID partId) {
        return List.of();
    }

    Optional<SupplierPriceBreakSummary> resolveBestPriceBreak(UUID supplierPartId, BigDecimal quantity);

    Optional<UUID> findSupplierPartIdByBarcode(String barcode);

    default Optional<UUID> findSupplierPartIdByExactBarcode(String barcode) {
        return findSupplierPartIdByBarcode(barcode);
    }

    default Optional<UUID> findSupplierPartIdByBarcodeIgnoreCaseUnambiguous(String barcode) {
        return Optional.empty();
    }
}
