package com.ims.fulfillment.application;

import com.ims.integration.spi.ReportDataProvider;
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
        model.put("customerName", ro.customerName());
        model.put("status", ro.status());
        model.put("resolutionType", ro.resolutionType());
        model.put("currency", ro.currency());
        model.put("creditSubtotal", ro.creditSubtotal());
        model.put("restockingFee", ro.restockingFee());
        model.put("returnCreditTotal", ro.returnCreditTotal());
        model.put("replacementOrderTotal", ro.replacementOrderTotal());
        model.put("remainingBalance", ro.remainingBalance());
        model.put("settlementStatus", ro.settlementStatus());
        return model;
    }
}
