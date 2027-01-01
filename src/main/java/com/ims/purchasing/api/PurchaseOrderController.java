package com.ims.purchasing.api;

import com.ims.purchasing.application.*;

import com.ims.shared.HtmlDocumentBuilder;
import com.ims.shared.PaginationUtils;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/purchase-orders")
@RequiresFeature(Feature.PURCHASING)
public class PurchaseOrderController {

    public record ReceiveBatchPayload(List<PurchaseOrderService.ReceiveLineRequest> lines, LocalDate receivedDate) {}

    private final PurchaseOrderService purchaseOrderService;

    public PurchaseOrderController(PurchaseOrderService purchaseOrderService) {
        this.purchaseOrderService = purchaseOrderService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public Page<PurchaseOrderService.PurchaseOrderView> searchPurchaseOrders(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID supplierId,
            @RequestParam(required = false) String paymentStatus,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort
    ) {
        return purchaseOrderService.searchPurchaseOrders(
                q, status, supplierId, paymentStatus, overdue,
                PaginationUtils.pageable(page, size, 200, sort,
                        Map.of(
                                "reference", "reference",
                                "status", "status",
                                "paymentStatus", "paymentStatus",
                                "dueDate", "dueDate",
                                "targetDate", "targetDate",
                                "createdAt", "createdAt"
                        ),
                        Sort.by(Sort.Direction.DESC, "createdAt"))
        );
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public PurchaseOrderService.PurchaseOrderView getPurchaseOrder(@PathVariable UUID id) {
        return purchaseOrderService.getPurchaseOrder(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:CREATE') and (!#command.saveAsSupplier() or hasAuthority('COMPANY:CREATE'))")
    public PurchaseOrderService.PurchaseOrderView createPurchaseOrder(
            @Valid @RequestBody PurchaseOrderService.CreatePurchaseOrderCommand command
    ) {
        return purchaseOrderService.createPurchaseOrder(command);
    }

    @PostMapping("/{id}/lines")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView addLineItem(
            @PathVariable UUID id,
            @Valid @RequestBody PurchaseOrderService.AddLineItemCommand command
    ) {
        return purchaseOrderService.addLineItem(id, command);
    }

    @PutMapping("/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView updateLineItem(
            @PathVariable UUID id,
            @PathVariable UUID lineId,
            @Valid @RequestBody PurchaseOrderService.UpdateLineItemCommand command
    ) {
        return purchaseOrderService.updateLineItem(id, lineId, command);
    }

    @PatchMapping("/{id}/discount")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView updateOrderDiscount(
            @PathVariable UUID id,
            @Valid @RequestBody PurchaseOrderService.UpdateOrderDiscountCommand command
    ) {
        return purchaseOrderService.updateOrderDiscount(id, command);
    }

    @DeleteMapping("/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView removeLineItem(
            @PathVariable UUID id,
            @PathVariable UUID lineId
    ) {
        return purchaseOrderService.removeLineItem(id, lineId);
    }

    @PostMapping("/{id}/extra-lines")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView addExtraLine(
            @PathVariable UUID id,
            @Valid @RequestBody PurchaseOrderService.AddExtraLineCommand command
    ) {
        return purchaseOrderService.addExtraLine(id, command);
    }

    @PostMapping("/{id}/place")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView placeOrder(@PathVariable UUID id) {
        return purchaseOrderService.placeOrder(id);
    }

    @PostMapping("/{id}/hold")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView holdOrder(@PathVariable UUID id) {
        return purchaseOrderService.holdOrder(id);
    }

    @PostMapping("/{id}/close-remaining")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView closeRemaining(@PathVariable UUID id) {
        return purchaseOrderService.closeRemaining(id);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView cancelOrder(@PathVariable UUID id) {
        return purchaseOrderService.cancelOrder(id);
    }

    @PostMapping("/{id}/receive")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.ReceiveLineResult receiveLineItems(
            @PathVariable UUID id,
            @Valid @RequestBody ReceiveBatchPayload payload
    ) {
        return purchaseOrderService.receiveLineItems(id, payload != null ? payload.lines() : List.of(),
                payload != null ? payload.receivedDate() : null);
    }

    @GetMapping(value = "/{id}/document", produces = MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<String> getDocumentHtml(@PathVariable UUID id) {
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .body(purchaseOrderService.renderBasicDocumentHtml(id));
    }

    @GetMapping(value = "/{id}/document.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<byte[]> getDocumentPdf(@PathVariable UUID id) {
        byte[] pdf = HtmlDocumentBuilder.renderPdf(purchaseOrderService.renderBasicDocumentHtml(id));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename("PO-" + id + ".pdf").build().toString())
                .body(pdf);
    }

    @PatchMapping("/{id}/payment-terms")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView updatePaymentTerms(
            @PathVariable UUID id,
            @Valid @RequestBody PurchaseOrderService.UpdatePurchaseOrderPaymentTermsCommand cmd
    ) {
        return purchaseOrderService.updatePaymentTerms(id, cmd);
    }

    @PostMapping("/{id}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView recordPayment(
            @PathVariable UUID id,
            @Valid @RequestBody PurchaseOrderService.RecordPurchaseOrderPaymentCommand cmd
    ) {
        return purchaseOrderService.recordPayment(id, cmd);
    }

    @PostMapping("/{id}/payments/{paymentId}/void")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseOrderService.PurchaseOrderView voidPayment(
            @PathVariable UUID id,
            @PathVariable UUID paymentId,
            @Valid @RequestBody(required = false) PurchaseOrderService.VoidPurchaseOrderPaymentCommand cmd
    ) {
        return purchaseOrderService.voidPayment(id, paymentId, cmd);
    }

    @GetMapping("/supplier-summary/{supplierId}")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public PurchaseOrderService.SupplierFinancialSummaryView supplierSummary(@PathVariable UUID supplierId) {
        return purchaseOrderService.getSupplierFinancialSummary(supplierId);
    }
}
