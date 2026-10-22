package rbac;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Loading, validation and lookup rules of the course section catalogue, using synthetic sections. */
public final class SectionDirectoryTest {

    private static int checks;

    private SectionDirectoryTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("rbac-sections-");
        try {
            loading(root);
            rejected(root);
            lookups();
            courses();
            constructors();
        } finally {
            deleteTree(root);
        }
        System.out.println("SectionDirectoryTest: " + checks + " checks passed.");
    }

    private static void loading(Path root) throws IOException {
        Path file = write(root, "sections.csv", "\uFEFF# synthetic catalogue for tests (leading byte-order mark)",
                "",
                "# a second comment line before the header",
                "Section,Course,Title",
                "G1,IS442,G1 - Monday",
                "",
                " g2 ,IS442,",
                "G3,,Friday",
                "X9,IS999,Elective");
        SectionDirectory directory = SectionDirectory.load(file);
        List<CourseSection> all = directory.all();
        check(all.size() == 4, "comments, blank lines and the header are skipped");
        check(all.stream().map(CourseSection::id).toList().equals(List.of("G1", "g2", "G3", "X9")),
                "file order and original id case are kept, with whitespace trimmed");
        check(all.get(1).title().equals("g2"), "a blank title defaults to the id");
        check(all.get(2).course().isEmpty() && all.get(2).title().equals("Friday"), "a blank course stays empty");
        check(all.get(0).course().equals("IS442") && all.get(0).title().equals("G1 - Monday"), "cells are read by position");
        check(throwsUnsupported(() -> directory.all().add(new CourseSection("Z1", "", ""))), "all() is read-only");

        Path empty = write(root, "empty.csv");
        check(SectionDirectory.load(empty).all().isEmpty(), "an empty file gives an empty catalogue");
        Path headerOnly = write(root, "header-only.csv", "section,course,title");
        check(SectionDirectory.load(headerOnly).all().isEmpty(), "a header-only file gives an empty catalogue");
    }

    private static void rejected(Path root) throws IOException {
        rejects(root, "duplicate id ignoring case", "Duplicate section id",
                "section,course,title", "G1,IS442,first", "g1,IS442,second");
        rejects(root, "id with a space", "line 2", "section,course,title", "G 1,IS442,x");
        rejects(root, "id starting with a dash", "Invalid section id", "section,course,title", "-G1,IS442,x");
        rejects(root, "id with a path separator", "Invalid section id", "section,course,title", "../G1,IS442,x");
        rejects(root, "id with a semicolon", "Invalid section id", "section,course,title", "G1;G2,IS442,x");
        rejects(root, "id longer than 32 characters", "Invalid section id", "section,course,title",
                "G" + "1".repeat(32) + ",IS442,x");
        rejects(root, "malformed CSV", "Invalid CSV", "section,course,title", "\"G1,IS442,x");
        rejects(root, "line numbers count comment lines", "line 4",
                "# one", "# two", "section,course,title", "G 9,IS442,x");

        boolean missing = false;
        try {
            SectionDirectory.load(root.resolve("does-not-exist.csv"));
        } catch (IOException e) {
            missing = e.getMessage().contains("Sections file not found");
        }
        check(missing, "a missing sections file is an IOException");
        boolean nullPath = false;
        try {
            SectionDirectory.load(null);
        } catch (IOException e) {
            nullPath = e.getMessage().contains("not configured");
        }
        check(nullPath, "an unconfigured sections file is an IOException");
        boolean directory = false;
        try {
            SectionDirectory.load(root);
        } catch (IOException e) {
            directory = true;
        }
        check(directory, "a directory is not accepted as the sections file");
    }

    private static void lookups() {
        SectionDirectory directory = SectionDirectory.of(List.of(
                new CourseSection("G1", "IS442", "G1 - Monday"),
                new CourseSection("g2", "IS442", null),
                new CourseSection("X9", "IS999", "Elective")));
        check(directory.find("G1").isPresent() && directory.find("g1").isPresent(), "find ignores case");
        check(directory.find(" G2 ").map(CourseSection::id).orElse("").equals("g2"),
                "find trims and returns the catalogue spelling");
        check(directory.find("G4").isEmpty(), "an unknown id is not found");
        check(directory.find(null).isEmpty() && !directory.contains(null), "null ids are not found");
        check(directory.find("").isEmpty() && !directory.contains("  "), "blank ids are not found");
        check(directory.contains("x9") && !directory.contains("X"), "contains needs the whole id");
        check(directory.find("G1*").isEmpty() && directory.find("*").isEmpty(), "wildcards are not ids");
    }

    private static void courses() {
        SectionDirectory directory = SectionDirectory.of(List.of(
                new CourseSection("G1", "IS442", "a"),
                new CourseSection("X9", "IS999", "b"),
                new CourseSection("G2", "IS442", "c"),
                new CourseSection("Z1", "", "d")));
        Map<String, List<CourseSection>> byCourse = directory.byCourse();
        check(List.copyOf(byCourse.keySet()).equals(List.of("IS442", "IS999", "")), "courses keep first-seen order");
        check(byCourse.get("IS442").stream().map(CourseSection::id).toList().equals(List.of("G1", "G2")),
                "each course lists its sections in file order");
        check(byCourse.get("").size() == 1, "sections without a course are grouped together");
        check(throwsUnsupported(() -> byCourse.get("IS442").clear()), "course section lists are read-only");
        byCourse.clear();
        check(directory.byCourse().size() == 3, "byCourse returns a fresh map each call");
    }

    private static void constructors() {
        boolean duplicate = false;
        try {
            SectionDirectory.of(List.of(new CourseSection("G1", "", ""), new CourseSection("G1", "", "")));
        } catch (IllegalArgumentException e) {
            duplicate = e.getMessage().contains("Duplicate");
        }
        check(duplicate, "of() rejects duplicate ids");
        check(new CourseSection(" G1 ", " IS442 ", " Title ").equals(new CourseSection("G1", "IS442", "Title")),
                "CourseSection trims every field");
        boolean nullId = false;
        try {
            new CourseSection(null, "IS442", "x");
        } catch (NullPointerException e) {
            nullId = true;
        }
        check(nullId, "CourseSection requires an id");
        check(new CourseSection("G1\n", "", "").id().equals("G1"), "surrounding whitespace, including a newline, is trimmed");
        for (String bad : List.of("", " ", "G 1", "G1,", "G\n1", "\u00C91", "G1/2", "G1\\2", "*", "G1*")) {
            boolean rejected = false;
            try {
                new CourseSection(bad, "IS442", "x");
            } catch (IllegalArgumentException e) {
                rejected = true;
            }
            check(rejected, "CourseSection rejects id '" + bad.replace("\n", "\\n") + "'");
        }
        String longest = "G" + "1".repeat(31);
        check(new CourseSection(longest, "", "").id().equals(longest), "a 32-character id is accepted");
        check(SectionDirectory.of(List.of()).all().isEmpty(), "an empty catalogue is allowed");
    }

    private static void rejects(Path root, String label, String fragment, String... lines) throws IOException {
        Path file = write(root, "bad-" + Math.abs(label.hashCode()) + ".csv", lines);
        boolean rejected = false;
        String message = "";
        try {
            SectionDirectory.load(file);
        } catch (IOException e) {
            message = e.getMessage();
            rejected = message.contains(fragment);
        }
        check(rejected, "rejects " + label + " (message was: " + message + ")");
    }

    private static Path write(Path root, String name, String... lines) throws IOException {
        Path file = root.resolve(name);
        Files.writeString(file, lines.length == 0 ? "" : String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        return file;
    }

    private static boolean throwsUnsupported(Runnable action) {
        try {
            action.run();
            return false;
        } catch (UnsupportedOperationException e) {
            return true;
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        checks++;
    }
}
