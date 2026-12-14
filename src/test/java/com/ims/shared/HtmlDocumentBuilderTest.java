package com.ims.shared;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HtmlDocumentBuilderTest {

    @Test
    void formatMoneyAlwaysUsesTwoDecimalPlaces() {
        assertThat(HtmlDocumentBuilder.formatMoney(null)).isEqualTo("0.00");
        assertThat(HtmlDocumentBuilder.formatMoney(new BigDecimal("1250"))).isEqualTo("1,250.00");
        assertThat(HtmlDocumentBuilder.formatMoney(new BigDecimal("49.9999"))).isEqualTo("50.00");
        assertThat(HtmlDocumentBuilder.formatMoney(new BigDecimal("12.3450"))).isEqualTo("12.35");
    }

    @Test
    void renderPdfProducesValidPdfFromRenderedDocument() {
        String html = HtmlDocumentBuilder.renderDocument(new HtmlDocumentBuilder.DocumentSpec(
                new HtmlDocumentBuilder.DocumentHeader(
                        "PO-001",
                        "PURCHASE ORDER PO-001",
                        "Supplier",
                        "Acme & Sons",
                        "PLACED",
                        "STANDARD",
                        "LKR"
                ),
                List.of(
                        new HtmlDocumentBuilder.TableColumn("Item", false),
                        new HtmlDocumentBuilder.TableColumn("Total", true)
                ),
                "<tr>" + HtmlDocumentBuilder.tdLeft("Resistor") + HtmlDocumentBuilder.tdRightBold("1,250.00 LKR") + "</tr>",
                "<div>Total: <strong>1,250.00 LKR</strong></div>"
        ));

        byte[] pdf = HtmlDocumentBuilder.renderPdf(html);
        assertThat(pdf.length).isGreaterThan(500);
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }
}
