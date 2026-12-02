package com.ims.shared;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HtmlDocumentBuilderTest {

    @Test
    void escapeHandlesNullAndHtmlSpecialCharacters() {
        assertThat(HtmlDocumentBuilder.escape(null)).isEmpty();
        assertThat(HtmlDocumentBuilder.escape("<script>\"a&b\"</script>"))
                .isEqualTo("&lt;script&gt;&quot;a&amp;b&quot;&lt;/script&gt;");
    }

    @Test
    void cellHelpersWrapValuesWithExpectedAlignmentStyles() {
        assertThat(HtmlDocumentBuilder.tdLeft("Part")).contains("padding:8px").contains(">Part</td>");
        assertThat(HtmlDocumentBuilder.tdMono("SN-1")).contains("font-family:monospace").contains(">SN-1</td>");
        assertThat(HtmlDocumentBuilder.tdRight("10")).contains("text-align:right").contains(">10</td>");
        assertThat(HtmlDocumentBuilder.tdRightBold("99.00")).contains("font-weight:600").contains(">99.00</td>");
    }

    @Test
    void renderDocumentEscapesHeaderAndRendersColumnsRowsAndTotals() {
        String html = HtmlDocumentBuilder.renderDocument(new HtmlDocumentBuilder.DocumentSpec(
                new HtmlDocumentBuilder.DocumentHeader(
                        "RMA-1",
                        "RETURN <RMA-1>",
                        "Customer",
                        "Acme & Co",
                        "OPEN",
                        "REFUND",
                        "USD"
                ),
                List.of(
                        new HtmlDocumentBuilder.TableColumn("Item", false),
                        new HtmlDocumentBuilder.TableColumn("Qty", true)
                ),
                "<tr><td>Widget</td><td>2</td></tr>",
                "<div>Total: 20.00 USD</div>"
        ));

        assertThat(html)
                .contains("<title>RMA-1</title>")
                .contains("RETURN &lt;RMA-1&gt;")
                .contains("Customer: <strong>Acme &amp; Co</strong>")
                .contains("<th style=\"padding:8px;border-bottom:1px solid #e4e4e7\">Item</th>")
                .contains("<th style=\"padding:8px;border-bottom:1px solid #e4e4e7;text-align:right\">Qty</th>")
                .contains("<tr><td>Widget</td><td>2</td></tr>")
                .contains("<div>Total: 20.00 USD</div>");
    }
}
