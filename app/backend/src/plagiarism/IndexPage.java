package plagiarism;

import static plagiarism.Html.escape;
import static plagiarism.Html.format;
import static plagiarism.Html.percent;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

// AI-generated (Claude Code): renders the report's summary page.
/** {@code index.html}: summary cards and a sortable, filterable table of every reported pair. */
final class IndexPage {

    private static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm");

    private IndexPage() {
    }

    // AI-generated (Claude Code): assembles the header, cards, explanation, pairs table and script.
    static String render(SimilarityReport report, LocalDateTime generated) {
        String body = header(report, generated)
                + "<main>\n"
                + cards(report)
                + explanation(report.settings())
                + (report.pairs().isEmpty() ? "<p class=\"empty\">No similar pairs were found.</p>\n" : table(report))
                + settingsNote(report.settings())
                + "</main>\n"
                + SCRIPT;
        return Html.page("Similarity report", body);
    }

    private static String header(SimilarityReport report, LocalDateTime generated) {
        return format("<header><p>%s</p><h1>Code similarity report</h1><p class=\"muted\">%s &middot; %s</p></header>\n",
                Html.backToGrader(""), escape(report.source().toAbsolutePath().normalize().toString()),
                escape(generated.format(SHOWN)));
    }

    // AI-generated (Claude Code): shows the flagged, listed and per-question compared counts.
    private static String cards(SimilarityReport report) {
        StringBuilder cards = new StringBuilder("<section class=\"cards\">");
        cards.append(card(report.flaggedCount(), "pairs at or above " + percent(report.settings().threshold())));
        cards.append(card(report.pairs().size(), "pairs listed"));
        for (String question : report.questions()) {
            int skipped = report.skipped().get(question);
            String label = question + " answers compared"
                    + (skipped > 0 ? " (" + skipped + " missing or too short)" : "");
            cards.append(card(report.compared().get(question), label));
        }
        return cards.append("</section>\n").toString();
    }

    private static String card(long value, String label) {
        return format("<div class=\"card\"><div class=\"value\">%d</div><div class=\"label\">%s</div></div>",
                value, escape(label));
    }

    // AI-generated (Claude Code): explains how similarity is measured and what it does not prove.
    private static String explanation(PlagiarismSettings settings) {
        String starter = settings.templateDir() == null ? ""
                : ", and so is starter code from <code>" + escape(settings.templateDir().toString()) + "</code>";
        return "<p class=\"muted note\">Similarity is the share of the smaller answer's fingerprints found in the other. "
                + "Identifiers, literals, comments and layout are ignored" + starter
                + ". A high score is a reason to look, not proof of copying.</p>\n";
    }

    // AI-generated (Claude Code): builds the sortable pairs table.
    private static String table(SimilarityReport report) {
        StringBuilder table = new StringBuilder(filters(report.questions()));
        table.append("""
                <div class="table-wrap"><table id="pairs"><thead><tr>
                <th data-type="num" aria-sort="descending">Similarity</th><th>Question</th><th>Student A</th>
                <th>Student B</th><th data-type="num">Matched lines</th><th data-type="num">Overlap</th><th></th>
                </tr></thead><tbody>
                """);
        List<PairMatch> pairs = report.pairs();
        for (int i = 0; i < pairs.size(); i++) {
            table.append(row(report, pairs.get(i), HtmlReportWriter.pageName(i)));
        }
        return table.append("</tbody></table></div>\n").toString();
    }

    // AI-generated (Claude Code): builds the question and flagged-only filters.
    private static String filters(List<String> questions) {
        StringBuilder options = new StringBuilder();
        for (String question : questions) {
            options.append("<option>").append(escape(question)).append("</option>");
        }
        return """
                <div class="filters">
                <label>Question <select id="question"><option value="">All</option>%s</select></label>
                <label><input type="checkbox" id="flaggedOnly"> Flagged only</label>
                </div>
                """.formatted(options);
    }

    // AI-generated (Claude Code): renders one pair, with data-value attributes for numeric sorting.
    /** One pair. {@code data-value} holds the number each column sorts by. */
    private static String row(SimilarityReport report, PairMatch pair, String page) {
        int linesA = pair.matchedLinesA();
        int linesB = pair.matchedLinesB();
        return format("""
                <tr data-question="%s" data-flagged="%s">\
                <td data-value="%.1f">%s</td>\
                <td>%s</td><td>%s</td><td>%s</td>\
                <td data-value="%d">%d / %d</td>\
                <td data-value="%.1f">%s</td>\
                <td><a href="%s">Compare</a></td></tr>
                """,
                escape(pair.question()), report.flagged(pair),
                pair.similarity(), Html.meter(pair.similarity(), report.settings().threshold()),
                escape(pair.question()), escape(pair.a().username()), escape(pair.b().username()),
                linesA + linesB, linesA, linesB,
                pair.jaccard(), percent(pair.jaccard()),
                page);
    }

    private static String settingsNote(PlagiarismSettings settings) {
        return format("<p class=\"muted note\">Settings: k-gram %d, window %d, minimum %d tokens, top %d per question.</p>\n",
                settings.kgram(), settings.window(), settings.minTokens(), settings.top());
    }

    // AI-generated (Claude Code): client-side sorting and filtering for the pairs table.
    /*
     * Sorting and the question / flagged-only filters: the text between the page's <script> tags. The
     * report server's security policy runs only a script with exactly this text (see HtmlReportWriter.SCRIPT_SOURCE),
     * so any change here changes the hash automatically, and nothing else on the page can run.
     */
    static final String SCRIPT_BODY = "\n" + """
            (function () {
              var table = document.getElementById('pairs');
              if (!table) return;
              var body = table.tBodies[0];
              var headers = table.tHead.rows[0].cells;

              Array.prototype.forEach.call(headers, function (th, column) {
                if (column === headers.length - 1) return;
                th.addEventListener('click', function () {
                  var ascending = th.getAttribute('aria-sort') === 'descending';
                  Array.prototype.forEach.call(headers, function (h) { h.removeAttribute('aria-sort'); });
                  th.setAttribute('aria-sort', ascending ? 'ascending' : 'descending');
                  var numeric = th.dataset.type === 'num';
                  var rows = Array.prototype.slice.call(body.rows);
                  rows.sort(function (a, b) {
                    var x = a.cells[column], y = b.cells[column];
                    var order = numeric
                      ? parseFloat(x.dataset.value) - parseFloat(y.dataset.value)
                      : x.textContent.localeCompare(y.textContent);
                    return ascending ? order : -order;
                  });
                  rows.forEach(function (row) { body.appendChild(row); });
                });
              });

              var question = document.getElementById('question');
              var flaggedOnly = document.getElementById('flaggedOnly');
              function filter() {
                Array.prototype.forEach.call(body.rows, function (row) {
                  var show = (!question.value || row.dataset.question === question.value)
                    && (!flaggedOnly.checked || row.dataset.flagged === 'true');
                  row.style.display = show ? '' : 'none';
                });
              }
              question.addEventListener('change', filter);
              flaggedOnly.addEventListener('change', filter);
            })();
            """;

    private static final String SCRIPT = "<script>" + SCRIPT_BODY + "</script>\n";
}
