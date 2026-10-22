package ui.web;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import analytics.Statistics;
import grading.GradeStatus;
import grading.PartResult;
import grading.QuestionResult;
import grading.StudentResult;
import grading.TestCaseResult;
import grading.TestOutcome;
import report.diagnostics.DiagnosticEntry;

/** The hand-written JSON writer and parser, and the views that must not leak answer-key fields. */
public final class JsonTest {

    private static int checks;

    private JsonTest() {
    }

    public static void main(String[] args) {
        writerScalars();
        writerEscaping();
        writerStructures();
        writerRejects();
        parserAccepts();
        parserRejects();
        parserLimits();
        views();
        System.out.println("JsonTest: " + checks + " checks passed.");
    }

    private static void writerScalars() {
        check(Json.write(null).equals("null"), "null");
        check(Json.write(true).equals("true") && Json.write(false).equals("false"), "booleans");
        check(Json.write(42).equals("42") && Json.write(-7L).equals("-7"), "integers");
        check(Json.write(2.0).equals("2"), "whole doubles print without a fraction");
        check(Json.write(-0.0).equals("0"), "negative zero prints as 0");
        check(Json.write(1.5).equals("1.5") && Json.write(0.1).equals("0.1"), "fractions keep their digits");
        check(Json.write(Double.NaN).equals("null"), "NaN becomes null");
        check(Json.write(Double.POSITIVE_INFINITY).equals("null"), "+Infinity becomes null");
        check(Json.write(Double.NEGATIVE_INFINITY).equals("null"), "-Infinity becomes null");
        check(Json.write(Float.NaN).equals("null"), "float NaN becomes null");
        check(Json.write(1e20).equals("1.0E20"), "large doubles use exponent notation");
        check(Json.parse(Json.write(1e20)).equals(1e20), "exponent notation is valid JSON");
        check(Json.write(new java.math.BigDecimal("12.50")).equals("12.50"), "BigDecimal is written plainly");
        Integer missingInt = null;
        Long missingLong = null;
        Boolean missingFlag = null;
        check(Json.write(Json.obj().put("exitCode", missingInt).put("ms", missingLong).put("ok", missingFlag))
                .equals("{\"exitCode\":null,\"ms\":null,\"ok\":null}"), "null Integer/Long/Boolean stay null, never 0 or false");
        check(Json.write(GradeStatus.PARTIAL).equals("\"PARTIAL\""), "enums are written by name");
        check(Json.write(LocalDateTime.of(2026, 10, 15, 9, 30)).equals("\"2026-10-15T09:30\""), "LocalDateTime uses toString");
        check(Json.write(Instant.parse("2026-10-15T09:30:00Z")).equals("\"2026-10-15T09:30:00Z\""), "Instant uses toString");
        check(Json.write(Optional.empty()).equals("null") && Json.write(Optional.of("x")).equals("\"x\""), "Optional unwraps");
    }

    private static void writerEscaping() {
        check(Json.write("say \"hi\"\\").equals("\"say \\\"hi\\\"\\\\\""), "quotes and backslashes are escaped");
        check(Json.write("a\nb\rc\td\be\ff").equals("\"a\\nb\\rc\\td\\be\\ff\""), "short escapes for common controls");
        check(Json.write("\u0000\u0001\u001f\u007f").equals("\"\\u0000\\u0001\\u001f\\u007f\""),
                "other control characters use \\u escapes");
        String script = Json.write("</script><script>alert(1)</script>");
        check(!script.contains("<") && !script.contains(">"), "angle brackets never appear raw (script-safe)");
        check(script.startsWith("\"\\u003c/script\\u003e"), "angle brackets become \\u003c and \\u003e");
        check(Json.write("a&b").equals("\"a\\u0026b\""), "ampersands are escaped");
        check(Json.write("x\u2028y\u2029z").equals("\"x\\u2028y\\u2029z\""), "JavaScript line separators are escaped");
        check(Json.write("caf\u00e9 \ud83d\ude00").equals("\"caf\u00e9 \ud83d\ude00\""), "valid non-ASCII text passes through");
        check(Json.write("bad\ud800").equals("\"bad\\ud800\""), "a lone high surrogate is escaped");
        check(Json.write("\udc00x").equals("\"\\udc00x\""), "a lone low surrogate is escaped");
        String tricky = "\"</script>\u0000\u2028\ud83d\ude00\\";
        check(Json.parse(Json.write(tricky)).equals(tricky), "escaped text parses back to the original");
    }

    private static void writerStructures() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("b", 1);
        map.put("a", List.of(1, "two", Double.NaN));
        check(Json.write(map).equals("{\"b\":1,\"a\":[1,\"two\",null]}"), "maps keep insertion order; NaN in lists is null");
        check(Json.write(Json.obj().put("k\"<", "v")).equals("{\"k\\\"\\u003c\":\"v\"}"), "member names are escaped too");
        check(Json.write(new Object[] {1, "x"}).equals("[1,\"x\"]"), "arrays are written as lists");
        check(Json.write(List.of()).equals("[]") && Json.write(Json.obj()).equals("{}"), "empty containers");
        List<Object> nested = new ArrayList<>(List.of(Json.obj().put("x", List.of(Json.obj().put("y", null)))));
        check(Json.write(nested).equals("[{\"x\":[{\"y\":null}]}]"), "nested objects and lists");
    }

    private static void writerRejects() {
        check(throwsIllegal(() -> Json.write(Path.of("secret.txt"))), "paths are never serialised by accident");
        check(throwsIllegal(() -> Json.write(new Object())), "unknown types are rejected");
        check(throwsIllegal(() -> Json.write(Json.obj().put("p", Path.of("x")))), "a nested path is rejected too");
        List<Object> deep = new ArrayList<>();
        List<Object> cursor = deep;
        for (int i = 0; i < 100; i++) {
            List<Object> inner = new ArrayList<>();
            cursor.add(inner);
            cursor = inner;
        }
        check(throwsIllegal(() -> Json.write(deep)), "writing has a depth limit");
    }

    private static void parserAccepts() {
        Map<String, Object> object = Json.parseObject(" {\"a\": 1, \"b\": [true, false, null], \"c\": {\"d\": -2.5e1}, \"e\": \"x\"} ");
        check(object.get("a").equals(1L), "integers parse as Long");
        check(object.get("b").equals(Arrays.asList(true, false, null)), "literals parse");
        check(((Map<?, ?>) object.get("c")).get("d").equals(-25.0), "exponents parse as Double");
        check(List.copyOf(object.keySet()).equals(List.of("a", "b", "c", "e")), "member order is kept");
        check(Json.parse("\"\\u0041\\n\\/\\\\\\\"\"").equals("A\n/\\\""), "every escape decodes");
        check(Json.parse("\"\\ud83d\\ude00\"").equals("\ud83d\ude00"), "an escaped surrogate pair decodes");
        check(Json.parse("0").equals(0L) && Json.parse("-0").equals(0L), "zero and negative zero");
        check(Json.parse("12345678901234567890").equals(1.2345678901234567e19), "integers beyond Long become Double");
        check(Json.parse("[]").equals(List.of()) && Json.parseObject("{}").isEmpty(), "empty containers");
        check(Json.parse("\"caf\u00e9\"").equals("caf\u00e9"), "raw non-ASCII text is accepted");
        Map<String, String> flat = Json.parseFlatObject("{\"username\":\"ta.g1\",\"password\":\"p\u00e4ss\"}");
        check(flat.equals(Map.of("username", "ta.g1", "password", "p\u00e4ss")), "flat objects of strings");
    }

    private static void parserRejects() {
        String[] bad = {
            "", " ", "{", "}", "[1,]", "{\"a\":1,}", "{,}", "[,1]", "{\"a\" 1}", "{a:1}", "{'a':1}", "['x']",
            "01", "-", "1.", ".5", "1e", "+1", "0x10", "NaN", "Infinity", "-Infinity", "tru", "nul", "True",
            "\"unterminated", "\"bad \\x escape\"", "\"\\u12\"", "\"\\u12G4\"", "\"tab\there\"", "\"line\nbreak\"",
            "{\"a\":1}{\"b\":2}", "[1] 2", "/* c */ 1", "// c\n1", "{\"a\":1,\"a\":2}", "1e400", "-1e400",
            "\"\\ud800\"", "\"\\udc00x\"", "\"x\ud800\"", "\u00a01", "[1\u00a0]",
        };
        for (String text : bad) {
            check(throwsIllegal(() -> Json.parse(text)), "rejects " + printable(text));
        }
        check(throwsIllegal(() -> Json.parseObject("[1]")), "parseObject wants an object");
        check(throwsIllegal(() -> Json.parseObject("\"x\"")), "parseObject rejects a string");
        check(throwsIllegal(() -> Json.parseFlatObject("{\"a\":1}")), "flat objects reject numbers");
        check(throwsIllegal(() -> Json.parseFlatObject("{\"a\":null}")), "flat objects reject null");
        check(throwsIllegal(() -> Json.parse(null)), "null text is rejected");
        String message = "";
        try {
            Json.parse("{\"a\":}");
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        check(message.contains("character 6"), "errors give the position (was: " + message + ")");
    }

    private static void parserLimits() {
        check(Json.parse("[".repeat(Json.MAX_DEPTH) + "]".repeat(Json.MAX_DEPTH)) instanceof List, "maximum depth is accepted");
        check(throwsIllegal(() -> Json.parse("[".repeat(Json.MAX_DEPTH + 1) + "]".repeat(Json.MAX_DEPTH + 1))),
                "one level deeper is rejected");
        check(throwsIllegal(() -> Json.parse("{\"a\":".repeat(Json.MAX_DEPTH + 1) + "1" + "}".repeat(Json.MAX_DEPTH + 1))),
                "deep objects are rejected");
        check(throwsIllegal(() -> Json.parse("[" + "[".repeat(5000))), "very deep input fails cleanly, not with a stack overflow");
        String big = "\"" + "x".repeat(Json.MAX_CHARS) + "\"";
        check(throwsIllegal(() -> Json.parse(big)), "input over the size limit is rejected");
        check(throwsIllegal(() -> Json.parse("1" + "0".repeat(80))), "very long numbers are rejected");
        check(HttpIO.MAX_BODY == 16 * 1024, "request bodies are capped at 16 KiB");
    }

    private static void views() {
        TestCaseResult test = new TestCaseResult(1, "f(<b>)", "SECRET-EXPECTED", "student-actual", TestOutcome.FAILED, "why");
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 3, 1, GradeStatus.PARTIAL, List.of(test),
                List.of("1/3 tests passed"), "raw tester output");
        StudentResult student = new StudentResult("2023-2024-sam.lee.2025", "G1",
                List.of(new QuestionResult("Q1", 1, List.of(part))), 0, List.of(), List.of("Q1: review"));

        String hidden = Json.write(JsonViews.studentDetail(student, false));
        check(!hidden.contains("SECRET-EXPECTED") && !hidden.contains("student-actual"), "no expected/actual without test details");
        check(!hidden.contains("\"expected\"") && !hidden.contains("\"actual\"") && !hidden.contains("hasRawOutput"),
                "the fields are absent, not just empty");
        check(!hidden.contains("raw tester output"), "raw output is never in the detail view");
        check(hidden.contains("\"canViewTestDetails\":false"), "the view says details are hidden");
        check(hidden.contains("f(\\u003cb\\u003e)"), "test descriptions are escaped");

        String shown = Json.write(JsonViews.studentDetail(student, true));
        check(shown.contains("\"expected\":\"SECRET-EXPECTED\"") && shown.contains("\"actual\":\"student-actual\""),
                "expected/actual with test details");
        check(shown.contains("\"hasRawOutput\":true") && !shown.contains("raw tester output"),
                "only a raw-output marker, never the output itself");

        String row = Json.write(JsonViews.studentRow(student));
        check(row.contains("\"questions\":{\"Q1\":1}") && row.contains("\"flagCount\":1"), "class table row");

        Map<GradeStatus, Integer> counts = new LinkedHashMap<>();
        counts.put(GradeStatus.ZERO, 2);
        counts.put(GradeStatus.FULL_MARKS, 1);
        check(List.copyOf(JsonViews.statusCounts(counts).keySet())
                .equals(Arrays.stream(GradeStatus.values()).map(Enum::name).toList()), "status counts in GradeStatus order");
        check(JsonViews.statusCounts(counts).get("TIMEOUT").equals(0), "missing statuses count zero");

        String empty = Json.write(JsonViews.stats(Statistics.of()));
        check(empty.contains("\"mean\":null") && empty.contains("\"count\":0") && empty.contains("\"skewness\":null"),
                "statistics of nothing are null, not NaN");

        DiagnosticEntry entry = DiagnosticEntry.builder("TESTING", "RUNTIME_ERROR", DiagnosticEntry.Severity.ERROR)
                .student("2023-2024-sam.lee.2025").exitCode((Integer) null).evidence("stdout", "TOP-SECRET-OUTPUT")
                .evidence("stderr", "trace").build();
        String listed = Json.write(JsonViews.diagnosticEntry(1, entry));
        check(listed.contains("\"evidence\":[\"stderr\",\"stdout\"]"), "diagnostic lists name evidence channels");
        check(!listed.contains("TOP-SECRET-OUTPUT") && !listed.contains("trace"), "never their contents");
    }

    private static String printable(String text) {
        StringBuilder out = new StringBuilder();
        for (char c : text.toCharArray()) {
            out.append(c < 0x20 || c > 0x7e ? String.format("\\u%04x", (int) c) : String.valueOf(c));
        }
        return out.toString();
    }

    private static boolean throwsIllegal(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        checks++;
    }
}
