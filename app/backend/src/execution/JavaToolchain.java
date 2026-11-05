package execution;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Locates Java tools in the running JDK, with PATH as a fallback. */
public final class JavaToolchain {
    private JavaToolchain() {
    }

    public static String executable(String tool) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path executable = Path.of(System.getProperty("java.home"), "bin", tool + (windows ? ".exe" : ""));
        return Files.isExecutable(executable) ? executable.toString() : tool;
    }
}
