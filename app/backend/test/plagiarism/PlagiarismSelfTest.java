package plagiarism;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import filesystem.FileTree;

/**
 * Self-checking tests for the plagiarism check. No external libraries:
 * run with tools/test.bat / tools/test.sh from the project root, or run this class's main method
 * from an IDE with the backend classes on the classpath.
 */
public final class PlagiarismSelfTest {

    private static int checks = 0;
    private static int failures = 0;

    private static final String ORIGINAL = """
            import java.util.ArrayList;
            import java.util.List;

            public class Q1a {
                // Returns the indexes of every even number, largest value first.
                public static List<Integer> evenIndexes(int[] values) {
                    List<Integer> result = new ArrayList<>();
                    for (int i = 0; i < values.length; i++) {
                        if (values[i] % 2 == 0) {
                            result.add(i);
                        }
                    }
                    result.sort((a, b) -> values[b] - values[a]);
                    return result;
                }

                public static int sumOfSquares(int[] values) {
                    int total = 0;
                    for (int value : values) {
                        total += value * value;
                    }
                    return total;
                }

                public static String describe(int[] values) {
                    StringBuilder sb = new StringBuilder("Values:");
                    for (int value : values) {
                        sb.append(' ').append(value);
                    }
                    return sb.toString();
                }
            }
            """;

    /** ORIGINAL with every name, comment, literal and the layout changed. */
    private static final String DISGUISED = """
            import java.util.*;

            /* my own work */
            public class Q1a
            {
                public static List<Integer> findEvens(int[] arr)
                {
                    List<Integer> out = new ArrayList<>();
                    for (int k = 0; k < arr.length; k++) { if (arr[k] % 7 == 1) { out.add(k); } }
                    out.sort((x, y) -> arr[y] - arr[x]);
                    return out;
                }

                public static int squares(int[] nums)
                {
                    int s = 1;
                    for (int n : nums) { s += n * n; }   // add up
                    return s;
                }

                public static String show(int[] nums)
                {
                    StringBuilder text = new StringBuilder("Numbers =");
                    for (int n : nums) { text.append(',').append(n); }
                    return text.toString();
                }
            }
            """;

    /** ORIGINAL's methods in a different order. */
    private static final String REORDERED = """
            public class Q1a {
                public static String describe(int[] values) {
                    StringBuilder sb = new StringBuilder("Values:");
                    for (int value : values) {
                        sb.append(' ').append(value);
                    }
                    return sb.toString();
                }

                public static int sumOfSquares(int[] values) {
                    int total = 0;
                    for (int value : values) {
                        total += value * value;
                    }
                    return total;
                }

                public static List<Integer> evenIndexes(int[] values) {
                    List<Integer> result = new ArrayList<>();
                    for (int i = 0; i < values.length; i++) {
                        if (values[i] % 2 == 0) {
                            result.add(i);
                        }
                    }
                    result.sort((a, b) -> values[b] - values[a]);
                    return result;
                }
            }
            """;

    /** A different solution to a different problem. */
    private static final String UNRELATED = """
            public class Q1a {
                private final java.util.Map<String, Integer> counts = new java.util.HashMap<>();

                public void record(String word) {
                    counts.merge(word.toLowerCase(), 1, Integer::sum);
                }

                public String mostCommon() {
                    String best = null;
                    int bestCount = -1;
                    for (var entry : counts.entrySet()) {
                        if (entry.getValue() > bestCount || (entry.getValue() == bestCount && entry.getKey().compareTo(best) < 0)) {
                            best = entry.getKey();
                            bestCount = entry.getValue();
                        }
                    }
                    return best;
                }

                public static void main(String[] args) throws Exception {
                    Q1a counter = new Q1a();
                    try (java.util.Scanner in = new java.util.Scanner(System.in)) {
                        while (in.hasNext()) { counter.record(in.next()); }
                    }
                    System.out.println(counter.mostCommon());
                }
            }
            """;

    private PlagiarismSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        tokenizer();
        fingerprinter();
        checker();
        starterCode();
        htmlReport();

        System.out.println();
        System.out.println(failures == 0
                ? "ALL " + checks + " CHECKS PASSED"
                : failures + " OF " + checks + " CHECK(S) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ tokenizer

    private static void tokenizer() {
        section("JavaTokenizer");
        JavaTokenizer tokenizer = new JavaTokenizer();
        List<Token> tokens = tokenizer.tokenize("""
                package a.b;
                import java.util.List;
                // comment
                int x = 10; /* block
                comment */ String s = "a // not a comment";
                char c = '\\''; x >>>= 2;
                """);
        check("package and import are dropped", tokens.get(0).kind().equals("int"));
        check("identifiers become ID", tokens.get(1).kind().equals("ID"));
        check("numbers become LIT", tokens.get(3).kind().equals("LIT"));
        check("lines are counted past block comments", tokens.get(5).line() == 5);
        check("a string containing // is one literal",
                tokens.stream().filter(t -> t.text().equals("\"a // not a comment\"")).count() == 1);
        check("escaped quote in char literal", tokens.stream().anyMatch(t -> t.text().equals("'\\''")));
        check("longest operator wins", tokens.stream().anyMatch(t -> t.kind().equals(">>>=")));
        check("comments produce no tokens", tokens.stream().noneMatch(t -> t.text().contains("comment") && !t.kind().equals("LIT")));

        List<String> a = tokenizer.tokenize("int total = count + 1;").stream().map(Token::kind).toList();
        List<String> b = tokenizer.tokenize("int   sum=n+ 42 ;").stream().map(Token::kind).toList();
        check("renaming and spacing give the same token kinds", a.equals(b));
    }

    // ------------------------------------------------------------------ fingerprinter

    private static void fingerprinter() {
        section("Fingerprinter");
        JavaTokenizer tokenizer = new JavaTokenizer();
        Fingerprinter fingerprinter = new Fingerprinter(5, 4);
        List<Token> tokens = tokenizer.tokenize(ORIGINAL);
        List<Fingerprint> prints = fingerprinter.winnow(tokens, 0);
        check("winnowing keeps a sample", !prints.isEmpty() && prints.size() < tokens.size());
        boolean everyWindowCovered = true;
        int kgrams = tokens.size() - 5 + 1;
        for (int start = 0; start + 4 <= kgrams; start++) {
            int from = start;
            everyWindowCovered &= prints.stream().anyMatch(p -> p.start() >= from && p.start() < from + 4);
        }
        check("every window has a fingerprint", everyWindowCovered);
        check("too few tokens give no fingerprints", fingerprinter.winnow(tokenizer.tokenize("int x;"), 0).isEmpty());
        check("same tokens give the same hashes",
                fingerprinter.allHashes(tokens).equals(fingerprinter.allHashes(tokenizer.tokenize(ORIGINAL))));
    }

    // ------------------------------------------------------------------ checker

    private static void checker() throws IOException {
        section("SimilarityChecker");
        Path root = Files.createTempDirectory("plagiarism-test");
        try {
            Path arranged = root.resolve("arranged");
            write(arranged, "alice.lee.2024", "Q1", "Q1a.java", ORIGINAL);
            write(arranged, "bob.tan.2024", "Q1", "Q1a.java", DISGUISED);
            write(arranged, "cara.ng.2024", "Q1", "Q1a.java", REORDERED);
            write(arranged, "dan.ong.2024", "Q1", "Q1a.java", UNRELATED);
            write(arranged, "eve.koh.2024", "Q1", "Q1a.java", "public class Q1a { }");
            write(arranged, "alice.lee.2024", "Q1", "Q1aTester.java", UNRELATED);
            Files.createDirectories(arranged.resolve("fay.lim.2024"));

            SimilarityReport report = new SimilarityChecker(settings(null), "Tester.java")
                    .check(arranged, List.of("Q1"));
            check("short and missing answers are skipped", report.compared().get("Q1") == 4
                    && report.skipped().get("Q1") == 2);
            check("pairs are sorted most similar first", isSorted(report.pairs()));

            PairMatch disguised = find(report, "alice.lee.2024", "bob.tan.2024").orElse(null);
            check("renamed copy is found", disguised != null);
            check("renamed copy scores about 100%", disguised != null && disguised.similarity() >= 90);
            check("renamed copy is flagged", disguised != null && report.flagged(disguised));
            check("matching blocks cover most of the file", disguised != null && disguised.matchedLinesA() >= 20);

            PairMatch reordered = find(report, "alice.lee.2024", "cara.ng.2024").orElse(null);
            check("reordered methods still score high", reordered != null && reordered.similarity() >= 80);
            check("reordered methods give several blocks", reordered != null && reordered.regions().size() >= 3);

            double unrelated = find(report, "alice.lee.2024", "dan.ong.2024").map(PairMatch::similarity).orElse(0.0);
            check("unrelated answers score below the threshold", unrelated < 60);
            check("tester files are not compared", report.pairs().stream()
                    .flatMap(p -> p.a().files().stream()).noneMatch(f -> f.name().endsWith("Tester.java")));
        } finally {
            FileTree.deleteRecursively(root);
        }
    }

    private static void starterCode() throws IOException {
        section("Starter code");
        Path root = Files.createTempDirectory("plagiarism-test");
        try {
            Path arranged = root.resolve("arranged");
            Path template = root.resolve("template");
            write(template, "", "Q1", "Q1a.java", ORIGINAL);
            write(arranged, "alice.lee.2024", "Q1", "Q1a.java", ORIGINAL + UNRELATED.replace("Q1a", "Extra"));
            write(arranged, "bob.tan.2024", "Q1", "Q1a.java", ORIGINAL);

            SimilarityReport without = new SimilarityChecker(settings(null), "Tester.java").check(arranged, List.of("Q1"));
            check("starter code alone looks identical without a template",
                    without.pairs().size() == 1 && without.pairs().get(0).similarity() >= 90);

            SimilarityReport with = new SimilarityChecker(settings(template), "Tester.java").check(arranged, List.of("Q1"));
            check("starter code is ignored with a template", with.pairs().isEmpty());

            // Starter code plus a one-line addition: far fewer than 50 tokens of the student's own.
            write(arranged, "cara.ng.2024", "Q1", "Q1a.java",
                    ORIGINAL.replace("public class Q1a {", "public class Q1a {\n    static int count = 0;"));
            SimilarityReport counted = new SimilarityChecker(settings(template), "Tester.java").check(arranged, List.of("Q1"));
            check("unattempted answers are skipped with a template",
                    counted.compared().get("Q1") == 1 && counted.skipped().get("Q1") == 2);
            SimilarityReport noTemplate = new SimilarityChecker(settings(null), "Tester.java").check(arranged, List.of("Q1"));
            check("every answer counts as written without a template", noTemplate.compared().get("Q1") == 3);
        } finally {
            FileTree.deleteRecursively(root);
        }
    }

    // ------------------------------------------------------------------ html

    private static void htmlReport() throws IOException {
        section("HtmlReportWriter");
        check("escapes HTML", Html.escape("a<b && c>\"d\"").equals("a&lt;b &amp;&amp; c&gt;&quot;d&quot;"));
        Path root = Files.createTempDirectory("plagiarism-test");
        try {
            Path arranged = root.resolve("arranged");
            String withMarkup = ORIGINAL.replace("Values:", "<script>alert(1)</script>");
            write(arranged, "alice.lee.2024", "Q1", "Q1a.java", withMarkup);
            write(arranged, "bob.tan.2024", "Q1", "Q1a.java", DISGUISED);
            SimilarityReport report = new SimilarityChecker(settings(null), "Tester.java").check(arranged, List.of("Q1"));
            Path out = root.resolve("reports");
            Path first = new HtmlReportWriter().write(report, out);
            Path second = new HtmlReportWriter().write(report, out);

            check("index is written", Files.isRegularFile(first.resolve("index.html")));
            check("one page per pair", Files.isRegularFile(first.resolve("pair-1.html")));
            String index = Files.readString(first.resolve("index.html"));
            check("index links to the pair", index.contains("href=\"pair-1.html\"") && index.contains("bob.tan.2024"));
            String page = Files.readString(first.resolve("pair-1.html"));
            check("student code is escaped", page.contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                    && !page.contains("<script>alert(1)"));
            check("blocks link across sides", page.contains("id=\"a-1\"") && page.contains("href=\"#b-1\""));
            check("a second report gets its own folder", !first.equals(second) && Files.isDirectory(second));
            try (var left = Files.list(out)) {
                check("no unfinished folders are left", left.noneMatch(p -> p.getFileName().toString().startsWith(".")));
            }
        } finally {
            FileTree.deleteRecursively(root);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static PlagiarismSettings settings(Path template) {
        return new PlagiarismSettings(Path.of("unused"), 12, 8, 60, 50, 20, template);
    }

    private static Optional<PairMatch> find(SimilarityReport report, String userA, String userB) {
        return report.pairs().stream().filter(p -> p.a().username().equals(userA) && p.b().username().equals(userB))
                .findFirst();
    }

    private static boolean isSorted(List<PairMatch> pairs) {
        for (int i = 1; i < pairs.size(); i++) {
            if (pairs.get(i).similarity() > pairs.get(i - 1).similarity()) { return false; }
        }
        return true;
    }

    private static void write(Path root, String user, String question, String file, String content) throws IOException {
        Path folder = root.resolve(user).resolve(question);
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(file), content, StandardCharsets.UTF_8);
    }

    private static void section(String name) {
        System.out.println();
        System.out.println("== " + name);
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) { failures++; }
        System.out.println((ok ? "  ok    " : "  FAIL  ") + name);
    }
}
