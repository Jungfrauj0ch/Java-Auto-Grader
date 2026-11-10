package plagiarism;

import plagiarism.PairMatch.MatchRegion;

import static plagiarism.Html.escape;
import static plagiarism.Html.format;
import static plagiarism.Html.percent;

import java.util.*;

// AI-generated (Claude Code): renders the side-by-side comparison page for one pair.
/**
 * {@code pair-<n>.html}: both answers side by side. Each matching block has its own colour,
 * and its line numbers link to the same block on the other side.
 */
final class PairPage {

    private static final int COLOURS = 6;

    // AI-generated (Claude Code): maps side A or B to the matching region fields and element ids.
    /** Which student's half of the page is being drawn. Element ids are {@code a-<id>} or {@code b-<id>}. */
    private enum Side {
        A, B;

        String id() {
            return this == A ? "a" : "b";
        }

        Side other() {
            return this == A ? B : A;
        }

        String file(MatchRegion region) {
            return this == A ? region.fileA() : region.fileB();
        }

        int start(MatchRegion region) {
            return this == A ? region.startA() : region.startB();
        }

        int end(MatchRegion region) {
            return this == A ? region.endA() : region.endB();
        }
    }

    private PairPage() {
    }

    // AI-generated (Claude Code): assembles the header, block list and both answers.
    static String render(SimilarityReport report, PairMatch pair) {
        String title = pair.question() + ": " + pair.a().username() + " vs " + pair.b().username();
        String body = header(title, pair, report.settings().threshold())
                + "<main>\n"
                + regionList(pair)
                + "<div class=\"side-by-side\">\n"
                + side(pair.a(), pair, Side.A)
                + side(pair.b(), pair, Side.B)
                + "</div>\n</main>\n";
        return Html.page(title, body);
    }

    private static String header(String title, PairMatch pair, double threshold) {
        return format("""
                <header><p><a href="index.html">&larr; All pairs</a>%s</p><h1>%s</h1>
                <p>%s <span class="muted">%d matching block(s), %s overlap</span></p></header>
                """, Html.backToGrader(" &middot; "), escape(title), Html.meter(pair.similarity(), threshold), pair.regions().size(),
                percent(pair.jaccard()));
    }

    // AI-generated (Claude Code): lists each matching block as a coloured link to both sides.
    /** A coloured chip per block, linking to it on each side. */
    private static String regionList(PairMatch pair) {
        if (pair.regions().isEmpty()) {
            return "";
        }
        StringBuilder list = new StringBuilder("<ol class=\"regions\">");
        for (MatchRegion region : pair.regions()) {
            list.append(format("<li class=\"%s\"><a href=\"#a-%d\">%s %s</a> &harr; <a href=\"#b-%d\">%s %s</a></li>",
                    colour(region),
                    region.id(), escape(region.fileA()), lineRange(region.startA(), region.endA()),
                    region.id(), escape(region.fileB()), lineRange(region.startB(), region.endB())));
        }
        return list.append("</ol>\n").toString();
    }

    // AI-generated (Claude Code): renders one student's files.
    private static String side(SourceDocument document, PairMatch pair, Side side) {
        StringBuilder html = new StringBuilder("<section class=\"side\"><h2>")
                .append(escape(document.username())).append("</h2>\n");
        for (SourceDocument.SourceFile file : document.files()) {
            html.append(file(file, regionsByLine(file, pair, side), side));
        }
        return html.append("</section>\n").toString();
    }

    // AI-generated (Claude Code): maps each line to the first block that covers it.
    /** For each line of the file, the first matching block that covers it. */
    private static Map<Integer, MatchRegion> regionsByLine(SourceDocument.SourceFile file, PairMatch pair, Side side) {
        Map<Integer, MatchRegion> byLine = new HashMap<>();
        for (MatchRegion region : pair.regions()) {
            if (side.file(region).equals(file.name())) {
                for (int line = side.start(region); line <= side.end(region); line++) {
                    byLine.putIfAbsent(line, region);
                }
            }
        }
        return byLine;
    }

    // AI-generated (Claude Code): renders a file's lines and marks where each block starts.
    private static String file(SourceDocument.SourceFile file, Map<Integer, MatchRegion> regionsByLine, Side side) {
        StringBuilder html = new StringBuilder("<div class=\"file\"><h3>")
                .append(escape(file.name())).append("</h3><div class=\"code\">");
        MatchRegion previous = null;
        for (int i = 0; i < file.lines().size(); i++) {
            int lineNumber = i + 1;
            MatchRegion region = regionsByLine.get(lineNumber);
            boolean startsBlock = region != null && region != previous;
            html.append(line(lineNumber, file.lines().get(i), region, startsBlock, side));
            previous = region;
        }
        return html.append("</div></div>\n").toString();
    }

    // AI-generated (Claude Code): renders one line, coloured and linked to the other side when matched.
    /** One code line. Lines in a block are coloured; the first line of a block is its link target. */
    private static String line(int number, String text, MatchRegion region, boolean startsBlock, Side side) {
        String code = "<span class=\"src\">" + escape(text.replace("\t", "    ")) + "</span>";
        if (region == null) {
            return format("<div class=\"line\"><span class=\"no\">%d</span>%s</div>%n", number, code);
        }
        String anchor = startsBlock ? format(" id=\"%s-%d\"", side.id(), region.id()) : "";
        return format("<div class=\"line %s\"%s><a class=\"no\" href=\"#%s-%d\" title=\"Jump to the matching block\">%d</a>%s</div>%n",
                colour(region), anchor, side.other().id(), region.id(), number, code);
    }

    private static String colour(MatchRegion region) {
        return "r" + ((region.id() - 1) % COLOURS);
    }

    private static String lineRange(int from, int to) {
        return from == to ? "line " + from : "lines " + from + "&ndash;" + to;
    }
}
