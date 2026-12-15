package com.ims.common.audit.snapshot;

import java.math.BigDecimal;
import java.util.UUID;

public final class PartnerSnapshots {

    private PartnerSnapshots() {
    }

    public record CompanySnapshot(
            UUID id,
            String name,
            String description,
            String website,
            String currency,
            boolean supplier,
            boolean customer,
            boolean manufacturer,
            String taxId,
            String defaultPaymentTerms,
            BigDecimal creditLimit,
            boolean creditHold,
            String creditHoldReason
    ) {}

    public record ContactSnapshot(
            UUID id,
            UUID companyId,
            String companyName,
            String name,
            String role,
            String email,
            String phone
    ) {}

    public record AddressSnapshot(
            UUID id,
            UUID companyId,
            String companyName,
            String title,
            String line1,
            String line2,
            String city,
            String state,
            String postalCode,
            String country,
            boolean primaryShipping,
            boolean primaryBilling
    ) {}

    public record ManufacturerPartSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            UUID manufacturerId,
            String manufacturerName,
            String mpn,
            String description
    ) {}

    public record SupplierPartSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            UUID supplierId,
            String supplierName,
            String sku,
            UUID manufacturerPartId,
            BigDecimal packQuantity,
            BigDecimal moq,
            BigDecimal multiple,
            Integer leadTimeDays,
            String description,
            String currency,
            String customBarcode,
            boolean active
    ) {}

    public record SupplierPriceBreakSnapshot(
            UUID id,
            UUID supplierPartId,
            String supplierSku,
            BigDecimal minQuantity,
            BigDecimal unitPrice,
            String currency
    ) {}

    public record ExchangeRateSnapshot(
            UUID id,
            String baseCurrency,
            String targetCurrency,
            BigDecimal rate
    ) {}
}
