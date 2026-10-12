package report.scoresheet;

import csv.CsvCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** AI-assisted with Codex: synthetic roster fixtures contain no real student identities. */
public final class ScoresheetTemplateTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("scoresheet-template-", ".csv");
        try {
            List<String> row = row("#001", "#amy.tan.2025", "");
            row.set(2, "O'Neil, Jr."); row.set(3, "'=preserve\nName");
            write(file, List.of(row));
            ScoresheetTemplate template = ScoresheetTemplate.load(file);
            check(template.rows().equals(List.of(row)), "cells preserved exactly");
            check(template.source().equals(file.toAbsolutePath()), "source retained");
            Files.writeString(file, "\uFEFF" + Files.readString(file), StandardCharsets.UTF_8);
            check(ScoresheetTemplate.load(file).rows().equals(template.rows()), "BOM accepted");
            rejects(file, List.of(row, row), "duplicate OrgDefinedId");
            rejects(file, List.of(row, row("#002", " #AMY.TAN.2025 ", "")), "duplicate Username");
            rejects(file, List.of(row("#", "#amy", "")), "must identify");
            rejects(file, List.of(row("#001", "#", "")), "must identify");
            for (String bad : List.of("0", "-1", "NaN", "Infinity", "", "20x")) {
                List<String> invalid = row("#001", "#amy", ""); invalid.set(6, bad);
                rejects(file, List.of(invalid), "Denominator");
            }
            List<String> invalid = row("#001", "#amy", ""); invalid.set(7, "");
            rejects(file, List.of(invalid), "End-of-Line");
            rejects(file, List.of(List.of("#001", "#amy")), "eight cells");
            rejects(file, List.of(), "no student rows");
            Files.writeString(file, "Username,OrgDefinedId\r\n");
            try { ScoresheetTemplate.load(file); throw new AssertionError("bad header accepted"); }
            catch (IOException e) { check(e.getMessage().contains("header"), "header error"); }
            check(ScoresheetTemplate.submissionKey("2023-2024-Amy.Tan.2025").equals("amy.tan.2025"), "term prefix");
            check(ScoresheetTemplate.submissionKey("other-amy.tan.2025").equals("other-amy.tan.2025"), "no loose suffix");
            System.out.println("ScoresheetTemplateTest: " + checks + " checks passed.");
        } finally { Files.deleteIfExists(file); }
    }

    public static List<String> row(String id, String username, String marks) {
        return new ArrayList<>(List.of(id, username, "Example", "Student", "student@example.invalid", marks, "20", "#"));
    }

    public static void write(Path file, List<List<String>> rows) throws IOException {
        StringBuilder text = new StringBuilder(CsvCodec.row(ScoresheetTemplate.HEADER)).append("\r\n");
        for (List<String> row : rows) { text.append(CsvCodec.row(row)).append("\r\n"); }
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static void rejects(Path file, List<List<String>> rows, String message) throws IOException {
        write(file, rows);
        try { ScoresheetTemplate.load(file); throw new AssertionError("Invalid template accepted: " + message); }
        catch (IOException e) { check(e.getMessage().contains(message), "error: " + message); }
    }

    private static void check(boolean ok, String message) {
        if (!ok) { throw new AssertionError(message); } checks++;
    }
}
