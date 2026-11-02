package ui.javelit;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/* The launchers' RealPath helper prints a folder's spelling on disk. */
public final class RealPathTest {
    private static int checks;

    private RealPathTest() {
    }

    public static void main(String[] args) throws Exception {
        Path folder = Files.createTempDirectory("RealPath-Case-");
        try {
            String real = folder.toRealPath().toString();
            check(print(real).equals(real), "a folder already spelled as on disk is printed unchanged");
            Path lowercase = Path.of(real.toLowerCase(Locale.ROOT));
            // Only file systems that ignore letter case (Windows, macOS by default) accept this spelling.
            if (!lowercase.toString().equals(real) && Files.isDirectory(lowercase)) {
                check(print(lowercase.toString()).equals(real),
                        "a differently cased spelling such as c:\\ is printed as it is on disk");
            }
            check(print(null).equals(Path.of("").toRealPath().toString()),
                    "without an argument the current folder is printed");
            System.out.println("RealPathTest: " + checks + " checks passed.");
        } finally {
            Files.deleteIfExists(folder);
        }
    }

    private static String print(String folder) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            RealPath.main(folder == null ? new String[0] : new String[] {folder});
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8).trim();
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError(description);
        }
        checks++;
    }
}
