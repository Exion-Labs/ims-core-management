package com.ims.purchasing.api;

import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.purchasing.application.PurchaseOrderService;
import com.ims.purchasing.application.PurchaseReturnOrderService;
import com.ims.shared.HtmlDocumentBuilder;
import com.ims.shared.PaginationUtils;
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
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/purchase-return-orders")
@RequiresFeature(Feature.PURCHASING)
public class PurchaseReturnOrderController {

    public record ReceiveReplacementsPayload(
            @Valid List<PurchaseReturnOrderService.ReceiveReplacementLineRequest> lines
    ) {}

    private final PurchaseReturnOrderService service;

    public PurchaseReturnOrderController(PurchaseReturnOrderService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public Page<PurchaseReturnOrderService.PurchaseReturnOrderView> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID supplierId,
            @RequestParam(required = false) UUID purchaseOrderId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort
    ) {
        return service.searchPurchaseReturnOrders(
                q, status, supplierId, purchaseOrderId,
                PaginationUtils.pageable(page, size, 200, sort,
                        Map.of("reference", "reference", "status", "status", "targetDate", "targetDate", "createdAt", "createdAt"),
                        Sort.by(Sort.Direction.DESC, "createdAt"))
        );
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView get(@PathVariable UUID id) {
        return service.getPurchaseReturnOrder(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:CREATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView create(
            @Valid @RequestBody PurchaseReturnOrderService.CreatePurchaseReturnCommand cmd
    ) {
        return service.createPurchaseReturnOrder(cmd);
    }

    @PostMapping("/{id}/lines")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView addLine(
            @PathVariable UUID id,
            @Valid @RequestBody PurchaseReturnOrderService.AddReturnLineRequest cmd
    ) {
        return service.addLineItem(id, cmd);
    }

    @PutMapping("/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView updateLine(
            @PathVariable UUID id,
            @PathVariable UUID lineId,
            @Valid @RequestBody PurchaseReturnOrderService.UpdateReturnLineRequest cmd
    ) {
        return service.updateLineItem(id, lineId, cmd);
    }

    @DeleteMapping("/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView deleteLine(
            @PathVariable UUID id,
            @PathVariable UUID lineId
    ) {
        return service.deleteLineItem(id, lineId);
    }

    @PostMapping("/{id}/ship")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView ship(
            @PathVariable UUID id,
            @RequestBody(required = false) PurchaseReturnOrderService.ShipPurchaseReturnCommand cmd
    ) {
        return service.shipToSupplier(id, cmd);
    }

    @PostMapping("/{id}/receive-replacements")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView receiveReplacements(
            @PathVariable UUID id,
            @Valid @RequestBody ReceiveReplacementsPayload payload
    ) {
        return service.receiveReplacements(id, payload.lines());
    }

    @PatchMapping("/{id}/lines/{lineId}/replacement-expectation")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView updateReplacementExpectation(
            @PathVariable UUID id,
            @PathVariable UUID lineId,
            @Valid @RequestBody PurchaseReturnOrderService.UpdateReplacementExpectationCommand cmd
    ) {
        return service.updateReplacementExpectation(id, lineId, cmd);
    }

    @PostMapping("/{id}/settlements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView recordSettlement(
            @PathVariable UUID id,
            @Valid @RequestBody PurchaseReturnOrderService.RecordPurchaseReturnSettlementCommand cmd
    ) {
        return service.recordSettlement(id, cmd);
    }

    @PostMapping("/{id}/settlements/{settlementId}/void")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView voidSettlement(
            @PathVariable UUID id,
            @PathVariable UUID settlementId,
            @Valid @RequestBody(required = false) PurchaseOrderService.VoidPurchaseOrderPaymentCommand cmd
    ) {
        return service.voidSettlement(id, settlementId, cmd);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public PurchaseReturnOrderService.PurchaseReturnOrderView cancel(@PathVariable UUID id) {
        return service.cancelOrder(id);
    }

    @GetMapping(value = "/{id}/document", produces = MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<String> document(@PathVariable UUID id) {
        return ResponseEntity.ok(service.renderBasicDocumentHtml(id));
    }

    @GetMapping(value = "/{id}/document.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<byte[]> documentPdf(@PathVariable UUID id) {
        byte[] pdf = HtmlDocumentBuilder.renderPdf(service.renderBasicDocumentHtml(id));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename("RTV-" + id + ".pdf").build().toString())
                .body(pdf);
    }
}
