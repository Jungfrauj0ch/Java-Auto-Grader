package ui.javelit;

import csv.CsvCodec;
import java.util.*;

/** Renders saved score CSVs and decodes display identities without modifying source reports. */
public final class ScoreTable {
    private ScoreTable() {
    }

    /** Decodes display usernames from either the legacy or course CSV schema. */
    public static List<String> studentNames(String csv) {
        List<List<String>> rows = parseCsv(csv);
        if (rows.isEmpty()) {
            return List.of();
        }
        int legacy = rows.get(0).indexOf("username");
        int column = legacy >= 0 ? legacy : rows.get(0).indexOf("Username");
        if (column < 0) {
            return List.of();
        }
        return rows.stream().skip(1).filter(row -> row.size() > column)
                .map(row -> row.get(column))
                .map(value -> legacy < 0 && value.startsWith("#") ? value.substring(1) : value)
                .filter(value -> !value.isBlank()).distinct().sorted().toList();
    }

    /** Builds an escaped HTML marks table without changing the saved CSV. */
    public static String scoresTable(String csv) {
        return scoresTable(csv, false);
    }

    /** Expands the scrollable table to most of the viewport when requested. */
    public static String scoresTable(String csv, boolean expanded) {
        List<List<String>> rows = parseCsv(csv);
        if (rows.isEmpty()) {
            return "<p>No results available.</p>";
        }

        List<String> header = rows.get(0);
        List<Integer> columns = new ArrayList<>();
        int usernameColumn = columnIndex(header, "username", "Username");
        columns.add(usernameColumn);
        for (String identity : List.of("Last Name", "First Name", "Email")) {
            if (header.contains(identity)) {
                columns.add(header.indexOf(identity));
            }
        }

        for (int i = 0; i < header.size(); i++) {
            if (header.get(i).endsWith(" total")) {
                columns.add(i);
            }
        }

        columns.add(columnIndex(header, "total", "Calculated Final Grade Numerator"));
        columns.add(columnIndex(header, "max", "Calculated Final Grade Denominator"));
        if (header.contains("percent")) {
            columns.add(header.indexOf("percent"));
        }
        int flagsColumn = header.indexOf("flags");
        columns.add(flagsColumn);
        int statusColumn = header.indexOf("status");
        if (statusColumn < 0 || columns.stream().anyMatch(index -> index < 0)) {
            return "<p>Scores file is missing a required column.</p>";
        }

        StringBuilder html = new StringBuilder(
                "<div tabindex='0' role='region' aria-label='Marks overview' style='overflow:auto;max-height:"
                        + (expanded ? "80vh" : "320px") + "'><table "
                        + "style='border-collapse:collapse;width:100%'>");

        for (int i = 0; i < rows.size(); i++) {
            String tag = i == 0 ? "th" : "td";
            html.append("<tr>");

            List<String> cells = rows.get(i);
            boolean needsReview = i > 0 && statusColumn < cells.size()
                    && cells.get(statusColumn).equals("REVIEW");
            for (int column : columns) {
                String cell = column < cells.size() ? cells.get(column) : "";
                String style = "padding:8px;border:1px solid #ccc"
                        + (needsReview && column == flagsColumn
                                ? ";background-color:#fecaca;color:#991b1b"
                                : "");
                if (column == flagsColumn) {
                    cell = escapeHtml(cell).replace("\r\n", "<br>")
                            .replace("\n", "<br>").replace("\r", "<br>");
                } else if (i > 0 && column == usernameColumn) {
                    cell = escapeHtml(displayUsername(cell));
                } else {
                    cell = escapeHtml(cell);
                }
                html.append("<").append(tag)
                        .append(" style='").append(style).append("'>")
                        .append(cell)
                        .append("</").append(tag).append(">");
            }

            html.append("</tr>");
        }

        return html.append("</table></div>").toString();
    }

    private static int columnIndex(List<String> header, String current, String alternative) {
        int index = header.indexOf(current);
        return index >= 0 ? index : header.indexOf(alternative);
    }

    /** Parses display values and reverses spreadsheet formula guards for presentation only. */
    public static List<List<String>> parseCsv(String csv) {
        // Reverse spreadsheet guards only when displaying or selecting identities.
        return CsvCodec.parse(csv).stream()
                .map(row -> row.stream().map(ScoreTable::unescapeFormula).toList()).toList();
    }

    private static String unescapeFormula(String value) {
        return value.length() > 1 && value.charAt(0) == '\''
                && ("=+-@".indexOf(value.charAt(1)) >= 0 || value.charAt(1) == '\'')
                ? value.substring(1) : value;
    }

    /** Escapes text before inserting it into generated report markup. */
    /** Drops an academic-year prefix such as "2023-2024-" so usernames fit on one line; the CSV keeps it. */
    static String displayUsername(String username) {
        return username.replaceFirst("^\\d{4}-\\d{4}-", "");
    }

    public static String escapeHtml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
