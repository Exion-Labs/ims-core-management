package com.ims.fulfillment.application;

import com.ims.integration.spi.ReportDataProvider;
import com.ims.shared.HtmlDocumentBuilder;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class ReturnOrderReportDataProvider implements ReportDataProvider {

    private final ReturnOrderService returnOrderService;

    public ReturnOrderReportDataProvider(ReturnOrderService returnOrderService) {
        this.returnOrderService = returnOrderService;
    }

    @Override
    public String entityType() {
        return "RETURN_ORDER";
    }

    @Override
    public Map<String, Object> buildModel(UUID entityId) {
        var ro = returnOrderService.getReturnOrder(entityId);
        Map<String, Object> model = new HashMap<>();
        model.put("id", ro.id().toString());
        model.put("reference", ro.reference());
        model.put("customerName", ro.guestName() != null ? ro.guestName() : ro.customerName());
        model.put("status", ro.status());
        model.put("resolutionType", ro.resolutionType());
        model.put("currency", ro.currency());
        model.put("creditSubtotal", HtmlDocumentBuilder.scaleMoney(ro.creditSubtotal()));
        model.put("restockingFee", HtmlDocumentBuilder.scaleMoney(ro.restockingFee()));
        model.put("returnCreditTotal", HtmlDocumentBuilder.scaleMoney(ro.returnCreditTotal()));
        model.put("replacementOrderTotal", HtmlDocumentBuilder.scaleMoney(ro.replacementOrderTotal()));
        model.put("remainingBalance", HtmlDocumentBuilder.scaleMoney(ro.remainingBalance()));
        model.put("settlementStatus", ro.settlementStatus());
        return model;
    }
}
