package com.ims.shared;

import java.util.List;

/**
 * Shared HTML escaping and printable return document layout builder.
 */
public final class HtmlDocumentBuilder {

    private static final String CELL_BASE = "padding:8px;border-bottom:1px solid #e4e4e7";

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

    public static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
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
                <!DOCTYPE html>
                <html><head><meta charset="utf-8"><title>%s</title></head>
                <body style="font-family:Inter,system-ui,sans-serif;color:#18181B;padding:32px;max-width:860px;margin:auto">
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
                leftHeaderHtml,
                rightHeaderHtml,
                headCells.toString(),
                rowsHtml,
                totalsHtml
        );
    }
}
