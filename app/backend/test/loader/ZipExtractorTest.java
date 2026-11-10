package loader;

import static testsupport.Check.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.Map;
import testsupport.Check;

/** Unit tests: student zips (rule 8, "download the source code and rename the root folder in the zip"). */
public final class ZipExtractorTest {

    public static void main(String[] args) throws Exception {
        extractsFolders();
        rejectsZipSlip();
        done("ZipExtractorTest");
    }

    private static void extractsFolders() throws Exception {
        section("folder structure is kept");
        Path root = Check.tempDir("zip-test-");
        Path zip = Check.zipEntries(root.resolve("a.zip"), Map.of(
                "jiagu.wen.2025/Q1/Q1a.java", "class Q1a {}", "jiagu.wen.2025/Q2/persons.txt", "John LEE-28"));
        new ZipExtractor().extract(zip, root.resolve("out"));
        that(Files.isRegularFile(root.resolve("out/jiagu.wen.2025/Q1/Q1a.java")), "java file extracted");
        equal("John LEE-28", Files.readString(root.resolve("out/jiagu.wen.2025/Q2/persons.txt")), "data file content");
    }

    private static void rejectsZipSlip() throws Exception {
        section("entries escaping the target folder are not written outside it");
        Path root = Check.tempDir("zip-slip-");
        Path zip = Check.zipEntries(root.resolve("evil.zip"), Map.of("../../escaped.txt", "x", "ok/Q1/Q1a.java", "y"));
        try {
            new ZipExtractor().extract(zip, root.resolve("out"));
        } catch (IOException expected) {
            // rejecting the whole archive is also acceptable
        }
        that(!Files.exists(root.resolve("escaped.txt")) && !Files.exists(root.getParent().resolve("escaped.txt")),
                "no file written outside the target");
    }
}
