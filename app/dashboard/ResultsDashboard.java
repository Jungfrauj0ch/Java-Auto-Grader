///usr/bin/env jbang "$0" "$@" ; exit $?
//DEPS io.javelit:javelit:0.86.0

import io.javelit.core.Jt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ResultsDashboard {
    private static final Path RESULTS = Path.of("output", "grading-results.csv");

    public static void main(String[] args) {
        Jt.title("Java Auto-Grader Results").use();
        Jt.markdown("Compilation and tester results from the latest grader run.").use();
        if (!Files.isRegularFile(RESULTS)) {
            Jt.info("No results yet. Run `run.bat` (Windows) or `./run.sh` first.").use();
            return;
        }
        try {
            List<Map<String, String>> all = readRows(RESULTS);
            long compiled = all.stream().filter(row -> !row.get("status").startsWith("COMPILE")).count();
            long failed = all.stream().filter(row -> row.get("status").equals("COMPILE FAILED")
                    || row.get("status").equals("COMPILE TIMEOUT")).count();
            Jt.markdown("**Testers:** " + all.size() + "　　**Compiled:** " + compiled
                    + "　　**Compilation failures:** " + failed).use();
            String filter = Jt.selectbox("Show", List.of("All", "Compilation failures", "Passed", "Other issues")).use();
            List<Map<String, String>> filtered = all.stream().filter(row -> switch (filter) {
                case "Compilation failures" -> row.get("status").startsWith("COMPILE");
                case "Passed" -> row.get("status").equals("PASS");
                case "Other issues" -> !row.get("status").equals("PASS") && !row.get("status").startsWith("COMPILE");
                default -> true;
            }).toList();
            List<Map<String, Object>> display = new ArrayList<>();
            for (Map<String, String> row : filtered) {
                Map<String, Object> item = new LinkedHashMap<>();
                for (String key : List.of("tester", "status", "exitCode", "durationMs", "score")) item.put(key, row.get(key));
                display.add(item);
            }
            Jt.table(display).use();
            for (Map<String, String> row : filtered) {
                if (!row.get("stdout").isBlank() || !row.get("stderr").isBlank()) {
                    var details = Jt.expander(row.get("tester") + " — " + row.get("status")).use();
                    if (!row.get("stdout").isBlank()) Jt.code("stdout\n" + row.get("stdout")).use(details);
                    if (!row.get("stderr").isBlank()) Jt.code("stderr\n" + row.get("stderr")).use(details);
                }
            }
            Jt.markdown("Results file: `" + RESULTS.toAbsolutePath() + "`").use();
        } catch (IOException e) {
            Jt.error("Could not read results: " + e.getMessage()).use();
        }
    }

    private static List<Map<String, String>> readRows(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file);
        if (lines.isEmpty()) return List.of();
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            List<String> cells = parseCsv(lines.get(i));
            if (cells.size() != 7) continue;
            Map<String, String> row = new LinkedHashMap<>();
            for (int j = 0; j < 7; j++) row.put(List.of("tester", "status", "exitCode", "durationMs", "score", "stdout", "stderr").get(j), cells.get(j));
            row.put("stdout", row.get("stdout").replace("\\n", "\n"));
            row.put("stderr", row.get("stderr").replace("\\n", "\n"));
            rows.add(row);
        }
        return rows;
    }

    private static List<String> parseCsv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"' && quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') { cell.append('"'); i++; }
            else if (c == '"') quoted = !quoted;
            else if (c == ',' && !quoted) { cells.add(cell.toString()); cell.setLength(0); }
            else cell.append(c);
        }
        cells.add(cell.toString());
        return cells;
    }
}
