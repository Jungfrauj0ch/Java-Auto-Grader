package testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * Tiny assertion and file helpers shared by the standalone test suites.
 * Each *Test class has a main method; tools/test.sh runs them one JVM at a time.
 */
public final class Check {
    private static int passed;
    private static final List<String> failures = new ArrayList<>();

    private Check() {
    }

    public static void that(boolean ok, String message) {
        if (ok) {
            passed++;
        } else {
            failures.add(message);
            System.out.println("  FAIL: " + message);
        }
    }

    public static void equal(Object expected, Object actual, String message) {
        that(Objects.equals(expected, actual), message + " (expected <" + expected + "> but was <" + actual + ">)");
    }

    public static void near(double expected, double actual, String message) {
        that(Math.abs(expected - actual) < 1e-6, message + " (expected <" + expected + "> but was <" + actual + ">)");
    }

    public static void contains(String haystack, String needle, String message) {
        that(haystack != null && haystack.contains(needle),
                message + " (expected to contain <" + needle + "> in <" + haystack + ">)");
    }

    public static <T extends Throwable> T throwsA(Class<T> type, ThrowingRunnable body, String message) {
        try {
            body.run();
        } catch (Throwable thrown) {
            if (type.isInstance(thrown)) {
                passed++;
                return type.cast(thrown);
            }
            that(false, message + " (threw " + thrown + ", expected " + type.getSimpleName() + ")");
            return null;
        }
        that(false, message + " (nothing thrown, expected " + type.getSimpleName() + ")");
        return null;
    }

    /** Prints the summary and exits non-zero when any check failed. */
    public static void done(String suite) {
        if (failures.isEmpty()) {
            System.out.println("PASS " + suite + ": " + passed + " checks");
            return;
        }
        System.out.println("FAILED " + suite + ": " + failures.size() + " failed, " + passed + " passed");
        System.exit(1);
    }

    public static void section(String name) {
        System.out.println("- " + name);
    }

    @FunctionalInterface
    public interface ThrowingRunnable {
        void run() throws Throwable;
    }

    // ---------- files ----------

    public static Path tempDir(String prefix) {
        try {
            Path dir = Files.createTempDirectory(prefix);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTree(dir)));
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Path write(Path file, String content) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        return Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    public static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // best effort cleanup of temp folders
        }
    }

    /** Zips every file under {@code folder}; entry names are relative to {@code folder}'s parent when {@code includeRoot}. */
    public static Path zipFolder(Path folder, Path zipFile, boolean includeRoot) throws IOException {
        Path base = includeRoot ? folder.getParent() : folder;
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipFile));
                var paths = Files.walk(folder)) {
            for (Path p : paths.sorted().toList()) {
                if (Files.isRegularFile(p)) {
                    zip.putNextEntry(new ZipEntry(base.relativize(p).toString().replace('\\', '/')));
                    Files.copy(p, zip);
                    zip.closeEntry();
                }
            }
        }
        return zipFile;
    }

    public static Path zipEntries(Path zipFile, Map<String, String> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipFile))) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return zipFile;
    }

    public static void unzip(Path zipFile, Path target) throws IOException {
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zipFile))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null;) {
                Path out = target.resolve(e.getName()).normalize();
                if (!out.startsWith(target)) {
                    throw new IOException("Unsafe entry " + e.getName());
                }
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    public static void copyTree(Path from, Path to) throws IOException {
        try (var paths = Files.walk(from)) {
            for (Path p : paths.toList()) {
                Path dest = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dest);
                } else {
                    Files.copy(p, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /** Project root: tests are started from the repository folder by tools/test.sh. */
    public static Path projectRoot() {
        Path here = Path.of("").toAbsolutePath();
        for (Path p = here; p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("app/backend/src")) && Files.isDirectory(p.resolve("data"))) {
                return p;
            }
        }
        throw new IllegalStateException("Run the tests from the project folder (tools/test.sh)");
    }
}
