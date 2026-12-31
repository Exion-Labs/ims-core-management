package com.ims.fulfillment.api;

import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.fulfillment.application.ReturnOrderService;
import com.ims.fulfillment.application.SalesOrderService;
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

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/return-orders")
@RequiresFeature(Feature.RETURNS)
public class ReturnOrderController {

    private final ReturnOrderService returnOrderService;

    public ReturnOrderController(ReturnOrderService returnOrderService) {
        this.returnOrderService = returnOrderService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public Page<ReturnOrderService.ReturnOrderView> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort
    ) {
        return returnOrderService.searchReturnOrders(
                q, status,
                PaginationUtils.pageable(page, size, 200, sort,
                        Map.of("reference", "reference", "status", "status", "targetDate", "targetDate", "createdAt", "createdAt"),
                        Sort.by(Sort.Direction.DESC, "createdAt"))
        );
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ReturnOrderService.ReturnOrderView get(@PathVariable UUID id) {
        return returnOrderService.getReturnOrder(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:CREATE')")
    public ReturnOrderService.ReturnOrderView create(@Valid @RequestBody ReturnOrderService.CreateReturnOrderCommand cmd) {
        return returnOrderService.createReturnOrder(cmd);
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public ReturnOrderService.ReturnOrderView update(
            @PathVariable UUID id,
            @Valid @RequestBody ReturnOrderService.UpdateReturnOrderCommand cmd
    ) {
        return returnOrderService.updateReturnOrder(id, cmd);
    }

    @PostMapping("/{id}/lines")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public ReturnOrderService.ReturnOrderView addLine(
            @PathVariable UUID id,
            @Valid @RequestBody ReturnOrderService.AddReturnLineCommand cmd
    ) {
        return returnOrderService.addLineItem(id, cmd);
    }

    @PutMapping("/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public ReturnOrderService.ReturnOrderView updateLine(
            @PathVariable UUID id,
            @PathVariable UUID lineId,
            @Valid @RequestBody ReturnOrderService.UpdateReturnLineCommand cmd
    ) {
        return returnOrderService.updateLineItem(id, lineId, cmd);
    }

    @DeleteMapping("/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public ReturnOrderService.ReturnOrderView deleteLine(
            @PathVariable UUID id,
            @PathVariable UUID lineId
    ) {
        return returnOrderService.deleteLineItem(id, lineId);
    }

    @PostMapping("/{id}/lines/{lineId}/receive")
    @PreAuthorize("hasAuthority('ORDER:UPDATE') and (#cmd.unitCost() == null or hasAuthority('STOCK:COST'))")
    public ReturnOrderService.ReturnOrderView receiveLine(
            @PathVariable UUID id,
            @PathVariable UUID lineId,
            @Valid @RequestBody ReturnOrderService.ReceiveReturnLineCommand cmd
    ) {
        return returnOrderService.receiveLineItem(id, lineId, cmd);
    }

    @PostMapping("/{id}/replacement-order")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public ReturnOrderService.ReturnOrderView createOrLinkReplacementOrder(
            @PathVariable UUID id,
            @RequestBody(required = false) ReturnOrderService.CreateOrLinkReplacementOrderCommand cmd
    ) {
        return returnOrderService.createOrLinkReplacementOrder(id, cmd);
    }

    @PostMapping("/{id}/settlements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public ReturnOrderService.ReturnOrderView recordSettlement(
            @PathVariable UUID id,
            @Valid @RequestBody ReturnOrderService.RecordReturnSettlementCommand cmd
    ) {
        return returnOrderService.recordSettlement(id, cmd);
    }

    @PostMapping("/{id}/settlements/{settlementId}/void")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public ReturnOrderService.ReturnOrderView voidSettlement(
            @PathVariable UUID id,
            @PathVariable UUID settlementId,
            @RequestBody(required = false) SalesOrderService.VoidPaymentCommand cmd
    ) {
        return returnOrderService.voidSettlement(id, settlementId, cmd);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('ORDER:UPDATE')")
    public ReturnOrderService.ReturnOrderView cancel(@PathVariable UUID id) {
        return returnOrderService.cancelReturnOrder(id);
    }

    @GetMapping(value = "/{id}/document", produces = MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<String> document(@PathVariable UUID id) {
        return ResponseEntity.ok(returnOrderService.renderBasicDocumentHtml(id));
    }

    @GetMapping(value = "/{id}/document.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('ORDER:VIEW')")
    public ResponseEntity<byte[]> documentPdf(@PathVariable UUID id) {
        byte[] pdf = HtmlDocumentBuilder.renderPdf(returnOrderService.renderBasicDocumentHtml(id));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename("RMA-" + id + ".pdf").build().toString())
                .body(pdf);
    }
}
