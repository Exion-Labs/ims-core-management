package com.ims.fulfillment.api;

import com.ims.fulfillment.application.*;

import com.ims.shared.HtmlDocumentBuilder;
import com.ims.shared.PaginationUtils;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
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

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/sales-orders")
@RequiresFeature(Feature.SALES)
public class SalesOrderController {

    private final SalesOrderService salesOrderService;
    private final SalesBillService salesBillService;

    public SalesOrderController(SalesOrderService salesOrderService, SalesBillService salesBillService) {
        this.salesOrderService = salesOrderService;
        this.salesBillService = salesBillService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public Page<SalesOrderService.SalesOrderView> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String paymentStatus,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort
    ) {
        return salesOrderService.searchSalesOrders(
                q, status, customerId, paymentStatus, overdue,
                PaginationUtils.pageable(page, size, 200, sort,
                        java.util.Map.of(
                                "reference", "reference",
                                "status", "status",
                                "paymentStatus", "paymentStatus",
                                "dueDate", "dueDate",
                                "targetDate", "targetDate",
                                "orderDate", "orderDate",
                                "createdAt", "createdAt"
                        ),
                        Sort.by(Sort.Direction.DESC, "createdAt"))
        );
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public SalesOrderService.SalesOrderView get(@PathVariable UUID id) {
        return salesOrderService.getSalesOrder(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:CREATE') and (!#cmd.saveAsCustomer() or hasAuthority('COMPANY:CREATE'))")
    public SalesOrderService.SalesOrderView create(@Valid @RequestBody SalesOrderService.CreateSalesOrderCommand cmd) {
        return salesOrderService.createSalesOrder(cmd);
    }

    @PostMapping("/{id}/lines")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView addLine(
            @PathVariable UUID id,
            @Valid @RequestBody SalesOrderService.AddSalesOrderLineCommand cmd
    ) {
        return salesOrderService.addLineItem(id, cmd);
    }

    @PutMapping("/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView updateLine(
            @PathVariable UUID id,
            @PathVariable UUID lineId,
            @Valid @RequestBody SalesOrderService.UpdateSalesOrderLineCommand cmd
    ) {
        return salesOrderService.updateLineItem(id, lineId, cmd);
    }

    @PatchMapping("/{id}/discount")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView updateOrderDiscount(
            @PathVariable UUID id,
            @Valid @RequestBody SalesOrderService.UpdateSalesOrderDiscountCommand cmd
    ) {
        return salesOrderService.updateOrderDiscount(id, cmd);
    }

    @DeleteMapping("/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView deleteLine(
            @PathVariable UUID id,
            @PathVariable UUID lineId
    ) {
        return salesOrderService.deleteLineItem(id, lineId);
    }

    @PostMapping("/{id}/issue")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView issue(@PathVariable UUID id) {
        return salesOrderService.issueSalesOrder(id);
    }

    @PostMapping("/{id}/credit-approval")
    @PreAuthorize("hasAuthority('ORDER:CREDIT_APPROVE')")
    public SalesOrderService.SalesOrderView approveCredit(
            @PathVariable UUID id,
            @Valid @RequestBody SalesOrderService.ApproveCreditCommand cmd
    ) {
        return salesOrderService.approveCredit(id, cmd);
    }

    @PostMapping("/{id}/shipments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderShipmentView createShipment(
            @PathVariable UUID id,
            @RequestBody(required = false) SalesOrderService.CreateShipmentCommand cmd
    ) {
        return salesOrderService.createShipment(id, cmd);
    }

    @PostMapping("/{id}/allocate")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderAllocationView allocate(
            @PathVariable UUID id,
            @Valid @RequestBody SalesOrderService.AllocateSalesStockCommand cmd
    ) {
        return salesOrderService.allocateStock(id, cmd);
    }

    @DeleteMapping("/{id}/allocations/{allocationId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView deallocate(
            @PathVariable UUID id,
            @PathVariable UUID allocationId
    ) {
        return salesOrderService.deallocateAllocation(id, allocationId);
    }

    @PostMapping("/{id}/shipments/{shipmentId}/complete")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView completeShipment(
            @PathVariable UUID id,
            @PathVariable UUID shipmentId,
            @RequestBody(required = false) SalesOrderService.CompleteShipmentCommand cmd
    ) {
        return salesOrderService.completeShipment(id, shipmentId, cmd);
    }

    @PostMapping("/{id}/deliver-services")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView deliverServices(@PathVariable UUID id) {
        return salesOrderService.deliverServices(id);
    }

    @PostMapping("/{id}/undo-service-delivery")
    @PreAuthorize("hasAuthority('ADMIN:UPDATE')")
    public SalesOrderService.SalesOrderView undoServiceDelivery(
            @PathVariable UUID id,
            @Valid @RequestBody SalesOrderService.UndoServiceDeliveryCommand cmd
    ) {
        return salesOrderService.undoServiceDelivery(id, cmd);
    }

    @PostMapping("/{id}/close-remaining")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView closeRemaining(@PathVariable UUID id) {
        return salesOrderService.closeRemaining(id);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView cancel(@PathVariable UUID id) {
        return salesOrderService.cancelSalesOrder(id);
    }

    @PatchMapping("/{id}/payment-terms")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView updatePaymentTerms(
            @PathVariable UUID id,
            @Valid @RequestBody SalesOrderService.UpdateSalesOrderPaymentTermsCommand cmd
    ) {
        return salesOrderService.updatePaymentTerms(id, cmd);
    }

    @PostMapping("/{id}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView recordPayment(
            @PathVariable UUID id,
            @Valid @RequestBody SalesOrderService.RecordSalesOrderPaymentCommand cmd
    ) {
        return salesOrderService.recordPayment(id, cmd);
    }

    @PostMapping("/{id}/payments/{paymentId}/void")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.SalesOrderView voidPayment(
            @PathVariable UUID id,
            @PathVariable UUID paymentId,
            @Valid @RequestBody(required = false) SalesOrderService.VoidPaymentCommand cmd
    ) {
        return salesOrderService.voidPayment(id, paymentId, cmd);
    }

    @PostMapping("/customer-receipts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.CustomerPaymentReceiptView createCustomerReceipt(
            @Valid @RequestBody SalesOrderService.CreateCustomerPaymentReceiptCommand cmd
    ) {
        return salesOrderService.createCustomerPaymentReceipt(cmd);
    }

    @GetMapping("/customer-receipts")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public Page<SalesOrderService.CustomerPaymentReceiptView> listCustomerReceipts(
            @RequestParam(required = false) UUID customerId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort
    ) {
        return salesOrderService.listCustomerPaymentReceipts(
                customerId,
                PaginationUtils.pageable(page, size, 200, sort,
                        java.util.Map.of(
                                "receivedAt", "receivedAt",
                                "receiptNumber", "receiptNumber",
                                "amount", "amount",
                                "createdAt", "createdAt"
                        ),
                        Sort.by(Sort.Direction.DESC, "receivedAt"))
        );
    }

    /** Pays unused credit back to the customer. */
    @PostMapping("/customer-receipts/{receiptId}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.CustomerPaymentReceiptView refundCustomerReceipt(
            @PathVariable UUID receiptId,
            @Valid @RequestBody SalesOrderService.RefundReceiptCommand cmd
    ) {
        return salesOrderService.refundReceipt(receiptId, cmd);
    }

    @PostMapping("/customer-receipts/{receiptId}/refunds/{refundId}/void")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.CustomerPaymentReceiptView voidCustomerReceiptRefund(
            @PathVariable UUID receiptId,
            @PathVariable UUID refundId,
            @Valid @RequestBody(required = false) SalesOrderService.VoidPaymentCommand cmd
    ) {
        return salesOrderService.voidReceiptRefund(receiptId, refundId, cmd);
    }

    /** Only the business owner approves a price reduction, so an administrator permission is needed. */
    @PostMapping("/{id}/credit-notes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public SalesOrderService.CustomerPaymentReceiptView issueCreditNote(
            @PathVariable UUID id,
            @Valid @RequestBody SalesOrderService.IssueCreditNoteCommand cmd
    ) {
        return salesOrderService.issueCreditNote(id, cmd);
    }

    @PostMapping("/credit-notes/{creditNoteId}/void")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public SalesOrderService.CustomerPaymentReceiptView voidCreditNote(
            @PathVariable UUID creditNoteId,
            @Valid @RequestBody(required = false) SalesOrderService.VoidPaymentCommand cmd
    ) {
        return salesOrderService.voidCreditNote(creditNoteId, cmd);
    }

    @PostMapping("/customer-receipts/{receiptId}/void")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public SalesOrderService.CustomerPaymentReceiptView voidCustomerReceipt(
            @PathVariable UUID receiptId,
            @Valid @RequestBody(required = false) SalesOrderService.VoidPaymentCommand cmd
    ) {
        return salesOrderService.voidCustomerPaymentReceipt(receiptId, cmd);
    }

    @GetMapping("/customer-summary/{customerId}")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public SalesOrderService.CustomerFinancialSummaryView customerSummary(@PathVariable UUID customerId) {
        return salesOrderService.getCustomerFinancialSummary(customerId);
    }

    @GetMapping("/receivables-aging")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public SalesOrderService.ReceivablesOverviewResponse receivablesAging(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean overdueOnly,
            @RequestParam(required = false) Boolean creditAlertOnly
    ) {
        return salesOrderService.getReceivablesAging(q, overdueOnly, creditAlertOnly);
    }

    @GetMapping("/customer-statement/{customerId}")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public SalesOrderService.CustomerStatementView customerStatement(@PathVariable UUID customerId) {
        return salesOrderService.getCustomerStatement(customerId);
    }

    @GetMapping(value = "/{id}/document", produces = MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<String> document(@PathVariable UUID id) {
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .body(salesBillService.renderHtml(id));
    }

    @GetMapping(value = "/{id}/document.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<byte[]> documentPdf(@PathVariable UUID id) {
        byte[] pdf = HtmlDocumentBuilder.renderPdf(salesBillService.renderHtml(id));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename("SO-" + id + ".pdf").build().toString())
                .body(pdf);
    }

    @GetMapping(value = "/customer-statement/{customerId}/document", produces = MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<String> customerStatementDocument(@PathVariable UUID customerId) {
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .body(salesOrderService.renderCustomerStatementHtml(customerId));
    }

    @GetMapping(value = "/customer-statement/{customerId}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<byte[]> customerStatementPdf(@PathVariable UUID customerId) {
        byte[] pdf = HtmlDocumentBuilder.renderPdf(salesOrderService.renderCustomerStatementHtml(customerId));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename("Statement-" + customerId + ".pdf").build().toString())
                .body(pdf);
    }
}
