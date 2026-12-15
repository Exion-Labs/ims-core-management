package com.ims.shared;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.List;
import java.util.Locale;

/**
 * Shared HTML/XHTML escaping, 2-decimal money formatting, and printable document / PDF layout builder.
 */
public final class HtmlDocumentBuilder {

    private static final String CELL_BASE = "padding:8px;border-bottom:1px solid #e4e4e7";
    private static final String FONT_STACK = "'Noto Sans','Noto Sans Sinhala','Noto Sans Tamil',sans-serif";
    private static final byte[] NOTO_SANS_REGULAR = loadFontBytes("/fonts/NotoSans-Regular.ttf");
    private static final byte[] NOTO_SANS_BOLD = loadFontBytes("/fonts/NotoSans-Bold.ttf");
    private static final byte[] NOTO_SINHALA_REGULAR = loadFontBytes("/fonts/NotoSansSinhala-Regular.ttf");
    private static final byte[] NOTO_TAMIL_REGULAR = loadFontBytes("/fonts/NotoSansTamil-Regular.ttf");

    private static byte[] loadFontBytes(String resourcePath) {
        try (InputStream in = HtmlDocumentBuilder.class.getResourceAsStream(resourcePath)) {
            return in != null ? in.readAllBytes() : null;
        } catch (IOException ex) {
            return null;
        }
    }

    private static void registerFont(
            PdfRendererBuilder builder,
            byte[] fontBytes,
            String family,
            int weight
    ) {
        if (fontBytes == null) {
            return;
        }
        builder.useFont(() -> new ByteArrayInputStream(fontBytes), family, weight, BaseRendererBuilder.FontStyle.NORMAL, true);
    }

    public record TableColumn(String label, boolean alignRight) {}

    public record DocumentHeader(
            String title,
            String heading,
            String partnerLabel,
            String partnerName,
            String status,
            String resolutionType,
            String currency
    ) {}

    public record DocumentSpec(
            DocumentHeader header,
            List<TableColumn> columns,
            String rowsHtml,
            String totalsHtml
    ) {}

    private HtmlDocumentBuilder() {
    }

    public static String formatMoney(BigDecimal value) {
        BigDecimal scaled = scaleMoney(value);
        DecimalFormat df = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
        return df.format(scaled);
    }

    public static BigDecimal scaleMoney(BigDecimal value) {
        return value == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : value.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Strips characters forbidden by XML 1.0 (control chars other than tab/LF/CR, U+FFFE/U+FFFF,
     * and unpaired UTF-16 surrogates) while preserving all valid Unicode.
     */
    public static String sanitizeXml(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        StringBuilder out = new StringBuilder(value.length());
        int len = value.length();
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < len && Character.isLowSurrogate(value.charAt(i + 1))) {
                    out.append(c).append(value.charAt(++i));
                }
                continue;
            }
            if (Character.isLowSurrogate(c)) {
                continue;
            }
            if (c == '\t' || c == '\n' || c == '\r'
                    || (c >= 0x20 && c <= 0xD7FF)
                    || (c >= 0xE000 && c <= 0xFFFD)) {
                out.append(c);
            }
        }
        return out.toString();
    }

    public static byte[] renderPdf(String xhtml) {
        String sanitizedXhtml = sanitizeXml(xhtml);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            registerFont(builder, NOTO_SANS_REGULAR, "Noto Sans", 400);
            registerFont(builder, NOTO_SANS_BOLD, "Noto Sans", 700);
            registerFont(builder, NOTO_SINHALA_REGULAR, "Noto Sans Sinhala", 400);
            registerFont(builder, NOTO_TAMIL_REGULAR, "Noto Sans Tamil", 400);
            builder.withHtmlContent(sanitizedXhtml, null);
            builder.toStream(out);
            builder.run();
            return out.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to render PDF document: " + ex.getMessage(), ex);
        }
    }

    public static String escape(String value) {
        if (value == null) {
            return "";
        }
        return sanitizeXml(value)
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    public static String tdLeft(String escapedHtml) {
        return "<td style='" + CELL_BASE + "'>" + escapedHtml + "</td>";
    }

    public static String tdMono(String escapedHtml) {
        return "<td style='" + CELL_BASE + ";font-family:monospace'>" + escapedHtml + "</td>";
    }

    public static String tdRight(String escapedHtml) {
        return "<td style='" + CELL_BASE + ";text-align:right'>" + escapedHtml + "</td>";
    }

    public static String tdRightBold(String escapedHtml) {
        return "<td style='" + CELL_BASE + ";text-align:right;font-weight:600'>" + escapedHtml + "</td>";
    }

    public static String renderDocument(DocumentSpec spec) {
        DocumentHeader header = spec.header();
        String leftHeaderHtml = """
                <h1 style="margin:0;font-size:22px">%s</h1>
                <p style="margin:4px 0;color:#52525B">%s: <strong>%s</strong></p>
                """.formatted(
                escape(header.heading()),
                escape(header.partnerLabel()),
                escape(header.partnerName())
        );
        String rightHeaderHtml = """
                <div>Status: <strong>%s</strong></div>
                <div>Resolution: <strong>%s</strong></div>
                <div>Currency: <strong>%s</strong></div>
                """.formatted(
                escape(header.status()),
                escape(header.resolutionType()),
                escape(header.currency())
        );
        return renderDocument(
                header.title(),
                leftHeaderHtml,
                rightHeaderHtml,
                spec.columns(),
                spec.rowsHtml(),
                spec.totalsHtml()
        );
    }

    public static String renderDocument(
            String title,
            String leftHeaderHtml,
            String rightHeaderHtml,
            List<TableColumn> columns,
            String rowsHtml,
            String totalsHtml
    ) {
        StringBuilder headCells = new StringBuilder();
        for (TableColumn col : columns) {
            String align = col.alignRight() ? ";text-align:right" : "";
            headCells.append("<th style=\"")
                    .append(CELL_BASE)
                    .append(align)
                    .append("\">")
                    .append(escape(col.label()))
                    .append("</th>");
        }

        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Strict//EN" "http://www.w3.org/TR/xhtml1/DTD/xhtml1-strict.dtd">
                <html xmlns="http://www.w3.org/1999/xhtml"><head><meta charset="utf-8" /><title>%s</title><style>@page { size: A4; margin: 16mm; }</style></head>
                <body style="font-family:%s;color:#18181B;padding:24px;max-width:860px;margin:auto">
                  <div style="display:flex;justify-content:space-between;border-bottom:2px solid #18181B;padding-bottom:16px">
                    <div>
                      %s
                    </div>
                    <div style="text-align:right;font-size:13px">
                      %s
                    </div>
                  </div>
                  <table style="width:100%%;border-collapse:collapse;margin-top:24px;font-size:13px">
                    <thead>
                      <tr style="background:#f7f7f8;text-align:left">%s</tr>
                    </thead>
                    <tbody>%s</tbody>
                  </table>
                  <div style="margin-top:24px;text-align:right;font-size:14px;line-height:1.7">
                    %s
                  </div>
                </body></html>
                """.formatted(
                escape(title),
                FONT_STACK,
                leftHeaderHtml,
                rightHeaderHtml,
                headCells.toString(),
                rowsHtml,
                totalsHtml
        );
    }
}
