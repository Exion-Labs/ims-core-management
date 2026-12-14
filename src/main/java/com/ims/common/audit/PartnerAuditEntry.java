package com.ims.common.audit;

import com.ims.common.audit.snapshot.PartnerSnapshots.AddressSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.CompanySnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.ContactSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.ExchangeRateSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.ManufacturerPartSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.SupplierPartSnapshot;
import com.ims.common.audit.snapshot.PartnerSnapshots.SupplierPriceBreakSnapshot;

import java.util.Map;

public final class PartnerAuditEntry {

    private PartnerAuditEntry() {
    }

    public static AuditEntry createCompany(CompanySnapshot after) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY, after.id(), after.name(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editCompany(CompanySnapshot before, CompanySnapshot after, boolean creditControlsChangedOnly) {
        AuditAction action = creditControlsChangedOnly ? AuditAction.UPDATE_CREDIT_CONTROLS : AuditAction.EDIT;
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY, after.id(), after.name(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deleteCompany(CompanySnapshot before) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY, before.id(), before.name(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createContact(ContactSnapshot after) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY_CONTACT, after.id(),
                after.companyName() + " \u00b7 " + after.name(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editContact(ContactSnapshot before, ContactSnapshot after) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY_CONTACT, after.id(),
                after.companyName() + " \u00b7 " + after.name(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deleteContact(ContactSnapshot before) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY_CONTACT, before.id(),
                before.companyName() + " \u00b7 " + before.name(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createAddress(AddressSnapshot after) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY_ADDRESS, after.id(),
                after.companyName() + " \u00b7 " + after.title(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editAddress(AddressSnapshot before, AddressSnapshot after) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY_ADDRESS, after.id(),
                after.companyName() + " \u00b7 " + after.title(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deleteAddress(AddressSnapshot before) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.COMPANY_ADDRESS, before.id(),
                before.companyName() + " \u00b7 " + before.title(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createManufacturerPart(ManufacturerPartSnapshot after) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.MANUFACTURER_PART, after.id(),
                after.manufacturerName() + " \u00b7 " + after.mpn(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry createSupplierPart(SupplierPartSnapshot after) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.SUPPLIER_PART, after.id(),
                after.supplierName() + " \u00b7 " + after.sku(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editSupplierPart(SupplierPartSnapshot before, SupplierPartSnapshot after) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.SUPPLIER_PART, after.id(),
                after.supplierName() + " \u00b7 " + after.sku(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deleteSupplierPart(SupplierPartSnapshot before) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.SUPPLIER_PART, before.id(),
                before.supplierName() + " \u00b7 " + before.sku(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry upsertPriceBreak(SupplierPriceBreakSnapshot before, SupplierPriceBreakSnapshot after) {
        AuditAction action = before == null ? AuditAction.CREATE : AuditAction.EDIT;
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.SUPPLIER_PRICE_BREAK, after.id(),
                after.supplierSku() + " @ qty " + after.minQuantity(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deletePriceBreak(SupplierPriceBreakSnapshot before) {
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.SUPPLIER_PRICE_BREAK, before.id(),
                before.supplierSku() + " @ qty " + before.minQuantity(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry upsertExchangeRate(ExchangeRateSnapshot before, ExchangeRateSnapshot after) {
        AuditAction action = before == null ? AuditAction.CREATE : AuditAction.EDIT;
        return new AuditEntry(
                AuditCategory.PARTNERS_FX, AuditEntityType.EXCHANGE_RATE, after.id(),
                after.baseCurrency() + " -> " + after.targetCurrency(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }
}
