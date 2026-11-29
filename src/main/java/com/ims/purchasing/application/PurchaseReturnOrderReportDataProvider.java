package com.ims.purchasing.application;

import com.ims.integration.spi.ReportDataProvider;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class PurchaseReturnOrderReportDataProvider implements ReportDataProvider {

    private final PurchaseReturnOrderService service;

    public PurchaseReturnOrderReportDataProvider(PurchaseReturnOrderService service) {
        this.service = service;
    }

    @Override
    public String entityType() {
        return "PURCHASE_RETURN_ORDER";
    }

    @Override
    public Map<String, Object> buildModel(UUID entityId) {
        var rtv = service.getPurchaseReturnOrder(entityId);
        Map<String, Object> model = new HashMap<>();
        model.put("id", rtv.id().toString());
        model.put("reference", rtv.reference());
        model.put("supplierName", rtv.supplierName());
        model.put("status", rtv.status());
        model.put("resolutionType", rtv.resolutionType());
        model.put("currency", rtv.currency());
        model.put("totalReturnValue", rtv.totalReturnValue());
        model.put("expectedReplacementValue", rtv.expectedReplacementValue());
        model.put("expectedFinancialDebitTotal", rtv.expectedFinancialDebitTotal());
        model.put("settledFinancialTotal", rtv.settledFinancialTotal());
        model.put("remainingDebitBalance", rtv.remainingDebitBalance());
        model.put("settlementStatus", rtv.settlementStatus());
        return model;
    }
}
