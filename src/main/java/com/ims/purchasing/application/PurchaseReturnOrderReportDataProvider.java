package com.ims.purchasing.application;

import com.ims.integration.spi.ReportDataProvider;
import com.ims.shared.HtmlDocumentBuilder;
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
        model.put("supplierName", rtv.guestName() != null ? rtv.guestName() : rtv.supplierName());
        model.put("status", rtv.status());
        model.put("resolutionType", rtv.resolutionType());
        model.put("currency", rtv.currency());
        model.put("totalReturnValue", HtmlDocumentBuilder.scaleMoney(rtv.totalReturnValue()));
        model.put("expectedReplacementValue", HtmlDocumentBuilder.scaleMoney(rtv.expectedReplacementValue()));
        model.put("expectedFinancialDebitTotal", HtmlDocumentBuilder.scaleMoney(rtv.expectedFinancialDebitTotal()));
        model.put("settledFinancialTotal", HtmlDocumentBuilder.scaleMoney(rtv.settledFinancialTotal()));
        model.put("remainingDebitBalance", HtmlDocumentBuilder.scaleMoney(rtv.remainingDebitBalance()));
        model.put("settlementStatus", rtv.settlementStatus());
        return model;
    }
}
