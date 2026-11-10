package plagiarism;

import java.util.Locale;

// AI-generated (Claude Code): shared page shell, escaping and formatting helpers for the report.
/** Small helpers and the shared page shell for the HTML report. */
final class Html {

    private Html() {
    }

    // AI-generated (Claude Code): wraps a body in the report's HTML page and stylesheet.
    /** A complete page with the report's stylesheet. */
    static String page(String title, String body) {
        return """
                <!doctype html>
                <html lang="en">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>%s</title>
                <style>%s</style>
                </head>
                <body>
                %s
                </body>
                </html>
                """.formatted(escape(title), CSS, body);
    }

    // AI-generated (Claude Code): emits a back-link placeholder that the report server fills in.
    /*
     * A link back to the grader's Past gradings page, with "before" (e.g. a separator) shown only with
     * it. The report opens in the grader's own tab, so the browser's Back button lands on a pair page or
     * a fresh grader session. The report server fills in the grader's address as it serves the page
     * (the report's security policy blocks scripts) and removes the whole span when it does not know it.
     */
    static String backToGrader(String before) {
        return "<span data-back-to-grader>" + before + "<a href=\"#\">&larr; Back to grading results</a></span>";
    }

    // AI-generated (Claude Code): escapes HTML special characters in student text.
    static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    // AI-generated (Claude Code): formats with Locale.ROOT so numbers always use a decimal point.
    /** {@link String#format} that always writes {@code 12.5}, never {@code 12,5}. */
    static String format(String template, Object... args) {
        return String.format(Locale.ROOT, template, args);
    }

    static String percent(double value) {
        return format("%.0f%%", value);
    }

    // AI-generated (Claude Code): draws the similarity bar and percentage; refactored with Claude Opus 5.5 to
    // move the colour choice into level().
    /** A small bar and the percentage, coloured by how close it is to the threshold. */
    static String meter(double similarity, double threshold) {
        String level = level(similarity, threshold);
        return format("<span class=\"meter %s\"><span style=\"width:%.1f%%\"></span></span>"
                + "<span class=\"pct %s\">%s</span>", level, Math.min(100, similarity), level, percent(similarity));
    }

    // AI-generated (Claude Code): picks the high, mid or low colour; extracted from a nested ternary with
    // Claude Opus 5.5.
    /** "high" when flagged, "mid" from two thirds of the threshold, otherwise "low". */
    private static String level(double similarity, double threshold) {
        if (similarity >= threshold) {
            return "high";
        }
        return similarity >= threshold * 2 / 3 ? "mid" : "low";
    }

    // AI-generated (Claude Code): report stylesheet with light and dark themes.
    private static final String CSS = """
            :root{--bg:#fbfbfa;--surface:#fff;--text:#1d1d1f;--muted:#6b6b70;--border:#e3e3e0;--accent:#2f5fd0;
            --high:#c0392b;--mid:#b9770e;--low:#7a7a80;--track:#ececea;--warn:#fdf0d5;
            --r0:#fde7c2;--r1:#cfe6fb;--r2:#d6f0d4;--r3:#f6d4e6;--r4:#e2dafa;--r5:#d3f1ef}
            @media (prefers-color-scheme:dark){:root{--bg:#161618;--surface:#1f1f22;--text:#ececef;--muted:#9a9aa2;
            --border:#34343a;--accent:#8fb0ff;--high:#ff7b6b;--mid:#f0b45a;--low:#9a9aa2;--track:#2c2c31;--warn:#3d2f12;
            --r0:#4a3a1c;--r1:#1d3a55;--r2:#21422a;--r3:#4a2340;--r4:#342b55;--r5:#1d4643}}
            *{box-sizing:border-box}
            body{margin:0;background:var(--bg);color:var(--text);font:15px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif}
            header,main{max-width:1400px;margin:0 auto;padding:0 16px}
            header{padding-top:24px}
            h1{font-size:1.5rem;margin:0 0 4px}
            h2{font-size:1.05rem;margin:0 0 8px}
            h3{font-size:.85rem;margin:0;padding:6px 10px;border-bottom:1px solid var(--border);font-family:ui-monospace,Menlo,Consolas,monospace}
            a{color:var(--accent)}
            code{font-family:ui-monospace,Menlo,Consolas,monospace;font-size:.9em}
            .muted{color:var(--muted)}
            .note{font-size:.85rem;max-width:80ch}
            .cards{display:grid;grid-template-columns:repeat(3,1fr);gap:12px;margin:16px 0}
            .card{background:var(--surface);border:1px solid var(--border);border-radius:10px;padding:12px 14px}
            .card .value{font-size:1.6rem;font-weight:600;font-variant-numeric:tabular-nums}
            .card .label{color:var(--muted);font-size:.85rem}
            @media (max-width:640px){.cards{grid-template-columns:1fr}}
            .card .detail{margin-top:4px;color:var(--text)}
            .card.warn{background:var(--warn);box-shadow:inset 3px 0 var(--mid)}
            .info{position:relative;display:inline-flex;align-items:center;justify-content:center;width:15px;height:15px;
            margin-left:6px;border:1px solid var(--muted);border-radius:50%;font:italic 600 10px/1 Georgia,serif;
            vertical-align:1px;cursor:help}
            .info:focus{outline:2px solid var(--accent);outline-offset:2px}
            .info .tip{visibility:hidden;position:absolute;z-index:2;bottom:calc(100% + 8px);left:50%;transform:translateX(-50%);
            width:max-content;max-width:220px;padding:6px 9px;border-radius:6px;background:var(--text);color:var(--bg);
            font:400 .8rem/1.4 system-ui,-apple-system,"Segoe UI",sans-serif}
            .info:hover .tip,.info:focus .tip{visibility:visible}
            .info.wide{vertical-align:middle}
            .info.wide .tip{top:calc(100% + 8px);bottom:auto;left:0;transform:none;width:min(420px,calc(100vw - 48px));max-width:none}
            .by-question{margin:-4px 0 16px}
            .by-question summary{cursor:pointer;color:var(--accent);font-size:.9rem;width:max-content}
            .summary-wrap{display:inline-block;max-width:100%;overflow-x:auto;margin-top:8px;background:var(--surface);
            border:1px solid var(--border);border-radius:10px}
            .summary-wrap .summary{width:auto}
            .summary th{cursor:default}
            .summary .meter{width:48px}
            .meter.checked span{background:var(--accent)}
            .summary tr.warn td{background:var(--warn)}
            .summary tr.warn td:first-child{box-shadow:inset 3px 0 var(--mid)}
            .tag{margin-left:8px;padding:1px 6px;border:1px solid var(--mid);border-radius:4px;font-size:.75rem;font-weight:600}
            .filters{display:flex;flex-wrap:wrap;gap:16px;align-items:center;margin:16px 0 8px;font-size:.9rem}
            select{font:inherit;color:inherit;background:var(--surface);border:1px solid var(--border);border-radius:6px;padding:2px 6px}
            .table-wrap{overflow-x:auto;background:var(--surface);border:1px solid var(--border);border-radius:10px}
            table{border-collapse:collapse;width:100%;font-variant-numeric:tabular-nums}
            th,td{padding:8px 12px;text-align:left;border-bottom:1px solid var(--border);white-space:nowrap}
            tbody tr:last-child td{border-bottom:none}
            th{font-size:.8rem;color:var(--muted);font-weight:600;cursor:pointer;user-select:none}
            th:last-child{cursor:default}
            th[aria-sort=descending]::after{content:" \\2193"}
            th[aria-sort=ascending]::after{content:" \\2191"}
            .meter{display:inline-block;width:80px;height:6px;border-radius:3px;background:var(--track);vertical-align:middle;margin-right:8px;overflow:hidden}
            .meter span{display:block;height:100%}
            .meter.high span{background:var(--high)}.meter.mid span{background:var(--mid)}.meter.low span{background:var(--low)}
            .pct{font-weight:600}.pct.high{color:var(--high)}.pct.mid{color:var(--mid)}
            .empty{padding:24px;text-align:center;color:var(--muted)}
            .regions{display:flex;flex-wrap:wrap;gap:6px;list-style:none;padding:0;margin:8px 0 16px;font-size:.82rem}
            .regions li{padding:2px 8px;border-radius:6px}
            .regions a{color:inherit;text-decoration:none}.regions a:hover{text-decoration:underline}
            .side-by-side{display:grid;grid-template-columns:1fr 1fr;gap:16px;padding-bottom:32px}
            @media (max-width:800px){.side-by-side{grid-template-columns:1fr}}
            .side{min-width:0}
            .file{background:var(--surface);border:1px solid var(--border);border-radius:10px;margin-bottom:12px;overflow:hidden}
            .code{overflow-x:auto;font:12.5px/1.45 ui-monospace,Menlo,Consolas,monospace;padding:4px 0}
            .line{display:flex;white-space:pre;min-width:max-content;scroll-margin-top:40vh}
            .line .no{flex:none;width:3.5em;padding-right:10px;text-align:right;color:var(--muted);user-select:none;text-decoration:none}
            .line .src{padding-right:12px}
            .line:target .no{color:var(--text);font-weight:700}
            .r0{background:var(--r0)}.r1{background:var(--r1)}.r2{background:var(--r2)}
            .r3{background:var(--r3)}.r4{background:var(--r4)}.r5{background:var(--r5)}
            """;
}
