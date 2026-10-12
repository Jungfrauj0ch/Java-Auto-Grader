package csv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** AI assistance: OpenAI Codex assisted with these standalone raw CSV checks. */
public final class CsvCodecTest {

    private static int checks;

    private CsvCodecTest() {
    }

    // AI-assisted with Codex: raw-value, strict-syntax and UTF-8 file regression checks.
    public static void main(String[] args) throws Exception {
        rawValues();
        records();
        malformedInput();
        files();
        System.out.println("ALL " + checks + " CSV CODEC CHECKS PASSED");
    }

    private static void rawValues() {
        List<String> values = List.of("plain", "comma,inside", "quote \"inside\"", "line\nbreak",
                "windows\r\nline", "old\rline", "", "  spaces  ", "Zo\u00eb \u674e",
                "=SUM(A1)", "+cmd", "@cmd", "-1.5", "'leading", "'=SUM(A1)", "''two");
        String encoded = CsvCodec.row(values);
        check(CsvCodec.parse(encoded).equals(List.of(values)), "raw cell round trip");
        check(CsvCodec.escape("=SUM(A1)").equals("=SUM(A1)"), "formulas are not guarded");
        check(CsvCodec.escape("'=SUM(A1)").equals("'=SUM(A1)"), "apostrophes are preserved");
        check(CsvCodec.escape("a\"b,c").equals("\"a\"\"b,c\""), "quote and comma encoding");
        check(CsvCodec.row(Arrays.asList(null, "x", null)).equals(",x,"), "null cells become empty");
        check(CsvCodec.parse("'=SUM(A1),''two").equals(List.of(List.of("'=SUM(A1)", "''two"))),
                "raw parsing does not remove leading apostrophes");
    }

    private static void records() {
        check(CsvCodec.parse("").isEmpty(), "empty input has no records");
        check(CsvCodec.parse("\uFEFF").isEmpty(), "BOM-only input has no records");
        check(CsvCodec.parse("\uFEFF\"name\",value\r\nA,1\nB,2\rC,3")
                .equals(List.of(List.of("name", "value"), List.of("A", "1"),
                        List.of("B", "2"), List.of("C", "3"))), "BOM and mixed record endings");
        check(CsvCodec.parse("a,b,\r\n\r\n\"\",\"x\r\ny\"\r\n")
                .equals(List.of(List.of("a", "b", ""), List.of(""), List.of("", "x\r\ny"))),
                "trailing empty cells, blank records and quoted CRLF");
        check(CsvCodec.parse(",").equals(List.of(List.of("", ""))), "two empty cells without newline");
        check(CsvCodec.parse("\"\"").equals(List.of(List.of(""))), "quoted empty final cell");
        check(CsvCodec.parse("\"\"\"\"").equals(List.of(List.of("\""))), "one literal double quote");
        check(CsvCodec.parse("a,\uFEFFb").equals(List.of(List.of("a", "\uFEFFb"))),
                "only an initial BOM is skipped");
        check(CsvCodec.parse("a\n").equals(List.of(List.of("a"))), "terminal newline adds no extra record");
    }

    private static void malformedInput() {
        for (String text : List.of("\"unfinished", "un\"quoted", "\"closed\"tail", "\"closed\" ",
                "\"\"\"", "ok,\"unterminated\nnext")) {
            boolean rejected = false;
            try {
                CsvCodec.parse(text);
            } catch (IllegalArgumentException e) {
                rejected = e.getMessage().contains("Malformed CSV at character");
            }
            check(rejected, "malformed quote rejected: " + text.replace("\n", "\\n"));
        }
    }

    private static void files() throws IOException {
        Path file = Files.createTempFile("csv-codec-", ".csv");
        try {
            Files.writeString(file, "\uFEFFname,value\r\nZo\u00eb,'=SUM(A1)\r\n", StandardCharsets.UTF_8);
            check(CsvCodec.read(file).equals(List.of(List.of("name", "value"), List.of("Zo\u00eb", "'=SUM(A1)"))),
                    "UTF-8 file input preserves raw values");
            Files.writeString(file, "\"broken", StandardCharsets.UTF_8);
            boolean rejected = false;
            try {
                CsvCodec.read(file);
            } catch (IOException e) {
                rejected = e.getMessage().contains(file.toString()) && e.getCause() instanceof IllegalArgumentException;
            }
            check(rejected, "malformed file reports IOException and source path");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
