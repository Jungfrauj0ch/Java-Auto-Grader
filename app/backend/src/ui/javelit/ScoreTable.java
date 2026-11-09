package ui.javelit;

import csv.CsvCodec;
import java.util.*;
import marking.GradeStatus;
import model.AnomalyType;

/**
 * Renders saved score CSVs and decodes display identities without modifying
 * source reports.
 */
public final class ScoreTable {
    private ScoreTable() {
    }

    public enum SortOrder {
        ORIGINAL("Default"),
        SCORE_DESCENDING("High to low score"),
        SCORE_ASCENDING("Low to high score"),
        FLAGS_FIRST("Flags: most serious first");

        private final String label;

        SortOrder(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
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

    /**
     * Builds an escaped marks table, optionally expanded to most of the viewport.
     */
    public static String scoresTable(String csv, boolean expanded) {
        return scoresTable(csv, expanded, SortOrder.ORIGINAL);
    }

    /**
     * Sorts display rows only; saved reports and their download order stay
     * unchanged.
     */
    public static String scoresTable(String csv, boolean expanded, SortOrder sortOrder) {
        List<List<String>> rows = parseCsv(csv);
        if (rows.isEmpty()) {
            return "<p>No results available.</p>";
        }

        List<String> header = rows.get(0);
        List<Integer> columns = new ArrayList<>();
        int usernameColumn = columnIndex(header, "username", "Username");
        boolean courseFormat = header.indexOf("username") < 0;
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

        List<List<String>> sortedRows = new ArrayList<>(rows.subList(1, rows.size()));
        int totalColumn = columnIndex(header, "total", "Calculated Final Grade Numerator");
        Comparator<List<String>> byScore = Comparator.comparingDouble(row -> number(row, totalColumn));
        switch (sortOrder) {
            case SCORE_DESCENDING -> sortedRows.sort(byScore.reversed());
            case SCORE_ASCENDING -> sortedRows.sort(byScore);
            case FLAGS_FIRST -> sortedRows.sort(Comparator
                    .comparing((List<String> row) -> flagsColumn < row.size()
                            ? worstSeverity(row.get(flagsColumn))
                            : Severity.NONE)
                    .reversed());
            case ORIGINAL -> {
            }
        }
        List<List<String>> displayRows = new ArrayList<>();
        displayRows.add(header);
        displayRows.addAll(sortedRows);

        StringBuilder html = new StringBuilder(
                "<div tabindex='0' role='region' aria-label='Marks overview' style='overflow:auto;max-height:"
                        + (expanded ? "80vh" : "320px") + "'><table "
                        + "style='border-collapse:collapse;width:100%'>");

        for (int i = 0; i < displayRows.size(); i++) {
            String tag = i == 0 ? "th" : "td";
            html.append("<tr>");

            List<String> cells = displayRows.get(i);
            boolean needsReview = i > 0 && statusColumn < cells.size()
                    && cells.get(statusColumn).equals("REVIEW");
            Severity severity = needsReview && flagsColumn < cells.size()
                    ? worstSeverity(cells.get(flagsColumn))
                    : Severity.NONE;
            for (int column : columns) {
                String cell = column < cells.size() ? cells.get(column) : "";
                String style = "padding:8px;border:1px solid #ccc"
                        + (column == flagsColumn ? severity.style : "");
                if (column == flagsColumn) {
                    cell = escapeHtml(cell).replace("\r\n", "<br>")
                            .replace("\n", "<br>").replace("\r", "<br>");
                } else if (i > 0 && column == usernameColumn) {
                    cell = escapeHtml(displayUsername(cell, courseFormat));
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

    /**
     * How urgently a flagged row needs a teacher. Ordered from least to most
     * urgent.
     */
    enum Severity {
        NONE(""),
        CHECK(";background-color:#fef3c7;color:#92400e"),
        PROBLEM(";background-color:#fecaca;color:#991b1b");

        private final String style;

        Severity(String style) {
            this.style = style;
        }
    }

    /**
     * Submission problems that can cost marks; the other anomalies are naming or
     * paperwork issues.
     */
    private static final Set<AnomalyType> SERIOUS_ANOMALIES = EnumSet.of(
            AnomalyType.UNSUPPORTED_ARCHIVE, AnomalyType.INVALID_ZIP, AnomalyType.DUPLICATE_USERNAME,
            AnomalyType.NO_QUESTION_FOLDERS, AnomalyType.MISSING_QUESTION_FOLDER,
            AnomalyType.EMPTY_QUESTION_FOLDER, AnomalyType.MISSING_FILE, AnomalyType.PROCESSING_ERROR);

    /** The most urgent of a row's flag lines; blank flags are NONE. */
    static Severity worstSeverity(String flags) {
        Severity worst = Severity.NONE;
        for (String line : flags.split("\\R")) {
            if (!line.isBlank()) {
                Severity severity = severityOf(line.trim());
                if (severity.compareTo(worst) > 0)
                    worst = severity;
            }
        }
        return worst;
    }

    /*
     * Flag lines come from GradingEngine as
     * "Submission: <anomaly description> (detail)",
     * "<part>: <problem status label> - detail", or "<part>: <review note>". A line
     * that fits none of
     * these is treated as a problem, so an unfamiliar flag is never shown as less
     * urgent than it may be.
     */
    private static Severity severityOf(String line) {
        int colon = line.indexOf(": ");
        if (colon < 0) {
            return Severity.PROBLEM;
        }
        String source = line.substring(0, colon);
        String message = line.substring(colon + 2);
        if (source.equals("Submission")) {
            for (AnomalyType type : AnomalyType.values()) {
                if (message.startsWith(type.description())) {
                    return SERIOUS_ANOMALIES.contains(type) ? Severity.PROBLEM : Severity.CHECK;
                }
            }
            return Severity.PROBLEM;
        }
        for (GradeStatus status : GradeStatus.values()) {
            if (status.isProblem() && message.startsWith(status.label())) {
                return Severity.PROBLEM;
            }
        }
        return Severity.CHECK;
    }

    /**
     * One-line class overview, e.g. "7 students · average 10.6 / 20 (53%) · 2 with
     * errors · 3 to check".
     */
    public static String summary(String csv) {
        List<List<String>> rows = parseCsv(csv);
        if (rows.size() < 2) {
            return "";
        }
        List<String> header = rows.get(0);
        int totalColumn = columnIndex(header, "total", "Calculated Final Grade Numerator");
        int maxColumn = columnIndex(header, "max", "Calculated Final Grade Denominator");
        int statusColumn = header.indexOf("status");
        int flagsColumn = header.indexOf("flags");
        int students = 0, problems = 0, checks = 0;
        double total = 0, max = 0;
        for (List<String> row : rows.subList(1, rows.size())) {
            students++;
            total += number(row, totalColumn);
            max += number(row, maxColumn);
            boolean review = statusColumn >= 0 && statusColumn < row.size() && row.get(statusColumn).equals("REVIEW");
            Severity severity = review && flagsColumn >= 0 && flagsColumn < row.size()
                    ? worstSeverity(row.get(flagsColumn))
                    : Severity.NONE;
            if (severity == Severity.PROBLEM)
                problems++;
            if (severity == Severity.CHECK)
                checks++;
        }
        StringBuilder line = new StringBuilder(students + (students == 1 ? " student" : " students"));
        if (max > 0) {
            line.append(String.format(Locale.ROOT, " · average %.1f / %s (%.0f%%)", total / students,
                    formatMarks(max / students), 100 * total / max));
        }
        line.append(" · ").append(problems).append(" with errors · ").append(checks).append(" to check");
        return line.toString();
    }

    private static double number(List<String> row, int column) {
        try {
            return column >= 0 && column < row.size() ? Double.parseDouble(row.get(column)) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String formatMarks(double marks) {
        return marks == Math.rint(marks) ? Long.toString(Math.round(marks)) : String.format(Locale.ROOT, "%.1f", marks);
    }

    private static int columnIndex(List<String> header, String current, String alternative) {
        int index = header.indexOf(current);
        return index >= 0 ? index : header.indexOf(alternative);
    }

    /**
     * Parses display values and reverses spreadsheet formula guards for
     * presentation only.
     */
    public static List<List<String>> parseCsv(String csv) {
        // Reverse spreadsheet guards only when displaying or selecting identities.
        return CsvCodec.parse(csv).stream()
                .map(row -> row.stream().map(ScoreTable::unescapeFormula).toList()).toList();
    }

    private static String unescapeFormula(String value) {
        return value.length() > 1 && value.charAt(0) == '\''
                && ("=+-@".indexOf(value.charAt(1)) >= 0 || value.charAt(1) == '\'')
                        ? value.substring(1)
                        : value;
    }

    /*
     * Drops an academic-year prefix such as "2023-2024-" so usernames fit on one
     * line, and the course
     * export's leading "#" (as studentNames does). Legacy CSVs keep "#", which can
     * be part of a real
     * username there. Display only: the CSV keeps both.
     */
    static String displayUsername(String username, boolean courseFormat) {
        String shown = courseFormat && username.startsWith("#") ? username.substring(1) : username;
        return shown.replaceFirst("^\\d{4}-\\d{4}-", "");
    }

    /** Escapes text before inserting it into generated report markup. */
    public static String escapeHtml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
