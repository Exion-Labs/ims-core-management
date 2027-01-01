package com.ims.fulfillment.application;

import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.fulfillment.application.SalesOrderService.SalesOrderLineView;
import com.ims.fulfillment.application.SalesOrderService.SalesOrderShipmentView;
import com.ims.fulfillment.application.SalesOrderService.SalesOrderView;
import com.ims.identity.spi.TenantReadPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.shared.AmountInWords;
import com.ims.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.ims.shared.HtmlDocumentBuilder.FONT_STACK;
import static com.ims.shared.HtmlDocumentBuilder.escape;
import static com.ims.shared.HtmlDocumentBuilder.formatMoney;

/** Renders the customer bill in the style chosen by the tenant. The portal prints the same layouts. */
@Service
@RequiresFeature(Feature.SALES)
public class SalesBillService {

    private static final DateTimeFormatter BILL_DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private final SalesOrderService salesOrderService;
    private final TenantReadPort tenantReadPort;
    private final PartnerReadPort partnerReadPort;

    public SalesBillService(
            SalesOrderService salesOrderService,
            TenantReadPort tenantReadPort,
            PartnerReadPort partnerReadPort
    ) {
        this.salesOrderService = salesOrderService;
        this.tenantReadPort = tenantReadPort;
        this.partnerReadPort = partnerReadPort;
    }

    @Transactional(readOnly = true)
    public String renderHtml(UUID salesOrderId) {
        TenantReadPort.BillProfile shop = tenantReadPort.findBillProfile(TenantContext.require())
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));
        if (!shop.cashCreditMemo()) {
            return salesOrderService.renderBasicDocumentHtml(salesOrderId, sellerHtml(shop));
        }
        SalesOrderView order = salesOrderService.getSalesOrder(salesOrderId);
        List<String> address = order.guestName() != null
                ? List.of()
                : partnerReadPort.getBillingAddressLines(order.customerId());
        return renderMemo(order, shop, address);
    }

    private static String sellerHtml(TenantReadPort.BillProfile shop) {
        return "<div style=\"font-size:16px;font-weight:700\">" + escape(shop.name()) + "</div>"
                + (hasText(shop.address()) ? "<div style=\"font-size:12px\">" + lines(shop.address()) + "</div>" : "")
                + (hasText(shop.phone()) ? "<div style=\"font-size:12px\">Tel: " + escape(shop.phone()) + "</div>" : "");
    }

    static String renderMemo(SalesOrderView order, TenantReadPort.BillProfile shop, List<String> customerAddress) {
        SalesOrderShipmentView shipment = order.shipments().stream()
                .filter(s -> s.shipped() && hasText(s.invoiceNumber())).findFirst()
                .or(() -> order.shipments().stream().filter(SalesOrderShipmentView::shipped).findFirst())
                .or(() -> order.shipments().stream().findFirst())
                .orElse(null);
        String number = shipment != null && hasText(shipment.invoiceNumber()) ? shipment.invoiceNumber() : order.reference();
        LocalDate date = shipment != null && shipment.shipmentDate() != null ? shipment.shipmentDate()
                : order.shipmentDate() != null ? order.shipmentDate() : order.orderDate();

        StringBuilder rows = new StringBuilder();
        BigDecimal totalQuantity = BigDecimal.ZERO;
        int serial = 1;
        for (SalesOrderLineView line : order.lines()) {
            totalQuantity = totalQuantity.add(line.quantity());
            boolean discounted = line.discountPercent() != null && line.discountPercent().signum() > 0;
            rows.append("<tr><td class=\"r\">").append(serial++).append("</td><td>").append(escape(line.partIpn()))
                    .append("</td><td>").append(escape(line.partName()))
                    .append(discounted ? " (Less " + plain(line.discountPercent()) + "%)" : "")
                    .append("</td><td class=\"r\">").append(quantity(line.quantity())).append(' ').append(escape(line.partUnit()))
                    .append("</td><td class=\"r\">").append(line.salePrice() != null ? formatMoney(line.salePrice()) : "—")
                    .append("</td><td class=\"r\">").append(line.salePrice() != null ? formatMoney(line.lineTotal()) : "—")
                    .append("</td></tr>");
        }

        boolean discounted = positive(order.orderDiscountAmount());
        StringBuilder totals = new StringBuilder();
        if (discounted) {
            totals.append(totalRow("", "", "", formatMoney(order.subtotal())))
                    .append(totalRow("<i>Less : Discount</i>", "",
                            "PERCENT".equals(order.discountType()) ? "@ " + plain(order.discountValue()) + " %" : "",
                            formatMoney(order.orderDiscountAmount())));
        }
        List<String> units = order.lines().stream().map(l -> l.partUnit() == null ? "" : l.partUnit()).distinct().toList();
        totals.append(totalRow("<b>Grand Total</b>",
                // A sum of different units has no meaning.
                units.size() == 1 ? "<b>" + quantity(totalQuantity) + " " + escape(units.getFirst()) + "</b>" : "",
                "", "<b>" + formatMoney(order.totalAmount()) + "</b>"));
        if (positive(order.paidAmount())) {
            totals.append(totalRow("Amount Paid", "", "", formatMoney(order.paidAmount())));
        }
        if (positive(order.appliedRmaOffsetAmount())) {
            totals.append(totalRow("Return Offsets", "", "", formatMoney(order.appliedRmaOffsetAmount())));
        }
        if (positive(order.paidAmount()) || positive(order.appliedRmaOffsetAmount())) {
            totals.append(totalRow("<b>Balance Due</b>", "", "", "<b>" + formatMoney(order.balanceDue()) + "</b>"));
        }

        String party = "<div>" + escape(order.billedTo()) + "</div>"
                + customerAddress.stream().map(l -> "<div>" + escape(l) + "</div>").collect(Collectors.joining())
                + (hasText(order.guestPhone()) ? "<div>" + escape(order.guestPhone()) + "</div>" : "");
        String details = detail("Invoice No.", number)
                + detail("Dated", date != null ? BILL_DATE.format(date) : "")
                + (hasText(order.salespersonName()) ? detail("Salesman", order.salespersonName()) : "");

        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Strict//EN" "http://www.w3.org/TR/xhtml1/DTD/xhtml1-strict.dtd">
                <html xmlns="http://www.w3.org/1999/xhtml"><head><meta charset="utf-8" /><title>%s</title><style>
                @page { size: A4; margin: 12mm; }
                body { font-family: %s; font-size: 12px; color: #111827; margin: 0; }
                table { width: 100%%; border-collapse: collapse; }
                td, th { padding: 1px 4px; text-align: left; vertical-align: top; }
                .r { text-align: right; white-space: nowrap; }
                .items { margin-top: 16px; -fs-table-paginate: paginate; }
                .items th { padding-bottom: 6px; }
                .items tr, .keep { page-break-inside: avoid; }
                </style></head><body>
                <div style="text-align:center">
                  <div style="font-weight:700;text-decoration:underline">Cash/Credit Memo</div>
                  <div style="font-size:20px;font-weight:700">%s</div>
                  %s%s
                </div>
                <table style="margin-top:12px"><tr>
                  <td style="width:55%%"><b>Party Details :</b>%s</td>
                  <td><table>%s</table></td>
                </tr></table>
                <table class="items">
                  <thead><tr><th class="r" style="width:5%%">S.N</th><th style="width:13%%">Code</th><th>Description of Goods</th>
                  <th class="r" style="width:15%%">Qty. Unit</th><th class="r" style="width:13%%">Price</th>
                  <th class="r" style="width:16%%">Amount(%s)</th></tr></thead>
                  <tbody>%s</tbody>
                </table>
                <div class="keep">
                <table style="margin-top:32px">%s</table>
                <div style="margin-top:8px;font-weight:700">%s %s</div>
                <table style="margin-top:12px"><tr>
                  <td style="width:45%%;font-size:10px">%s</td>
                  <td style="width:25%%"><b>Receiver's Signature :</b><div style="margin-top:48px;border-bottom:1px dotted #111827"></div></td>
                  <td class="r" style="white-space:normal"><b>for %s</b><div style="margin-top:40px"><b>Authorised Signatory</b></div></td>
                </tr></table>
                </div>
                </body></html>
                """.formatted(
                escape(number),
                FONT_STACK,
                escape(shop.name()),
                hasText(shop.address()) ? "<div>" + lines(shop.address()) + "</div>" : "",
                hasText(shop.phone()) ? "<div><b>Tel. : " + escape(shop.phone()) + "</b></div>" : "",
                party,
                details,
                "LKR".equals(order.currency()) ? "Rs." : escape(order.currency()),
                rows,
                totals,
                escape(order.currency()),
                AmountInWords.of(order.totalAmount()),
                hasText(shop.billTerms())
                        ? "<b style=\"text-decoration:underline\">Terms &amp; Conditions</b><div>" + lines(shop.billTerms()) + "</div>"
                        : "",
                escape(shop.name())
        );
    }

    private static String detail(String label, String value) {
        return "<tr><td style=\"width:35%\">" + label + "</td><td>: " + escape(value) + "</td></tr>";
    }

    private static String totalRow(String label, String quantity, String rate, String amount) {
        return "<tr><td class=\"r\" style=\"width:45%\">" + label + "</td><td class=\"r\" style=\"width:20%\">" + quantity
                + "</td><td class=\"r\" style=\"width:17%\">" + rate + "</td><td class=\"r\">" + amount + "</td></tr>";
    }

    private static String lines(String text) {
        return text.strip().lines().map(l -> escape(l)).collect(Collectors.joining("<br />"));
    }

    /** At least two decimals, and more only when the quantity has them. */
    private static String quantity(BigDecimal value) {
        return new java.text.DecimalFormat("#,##0.00####", java.text.DecimalFormatSymbols.getInstance(java.util.Locale.US))
                .format(value);
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
