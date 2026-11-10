package marking;

import static testsupport.Check.*;

import config.AppConfig;
import java.nio.file.*;
import java.util.*;
import testsupport.Check;

/**
 * Unit tests: the marking scheme is read from the official tester files and must
 * match the mark allocation in the IS442 sample paper (Q1 6, Q2 10, Q3 4 = 20).
 */
public final class MarkingSchemeTest {

    public static void main(String[] args) throws Exception {
        schemeFromOfficialTesters();
        configOverrides();
        rejectsBadConfig();
        done("MarkingSchemeTest");
    }

    private static List<Path> officialTesters() throws Exception {
        Path dir = Check.projectRoot().resolve("data/Tester-Files");
        try (var files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith("Tester.java")).sorted().toList();
        }
    }

    private static AppConfig config() throws Exception {
        return AppConfig.load(Check.projectRoot().resolve("app/backend/config/app.properties"));
    }

    private static void schemeFromOfficialTesters() throws Exception {
        section("marks inferred from data/Tester-Files match the paper");
        MarkingScheme scheme = MarkingScheme.build(officialTesters(), config());
        equal(List.of("Q1", "Q2", "Q3"), scheme.questions(), "three questions in order");
        Map<String, Double> expected = Map.of("Q1a", 3.0, "Q1b", 3.0, "Q2a", 5.0, "Q2b", 5.0, "Q3", 4.0);
        for (TesterInfo part : scheme.allParts()) {
            near(expected.get(part.part()), part.maxMarks(), part.part() + " max marks");
        }
        Map<String, Integer> tests = Map.of("Q1a", 3, "Q1b", 3, "Q2a", 5, "Q2b", 5, "Q3", 4);
        for (TesterInfo part : scheme.allParts()) {
            equal(tests.get(part.part()), part.testCount(), part.part() + " test count");
        }
        near(20.0, scheme.maxTotal(), "paper total 20 marks");
        equal(List.of("Q1a", "Q1b"), scheme.partsOf("Q1").stream().map(TesterInfo::part).toList(), "Q1 parts");
        that(scheme.answerFilesFor("Q3").contains("Q3.java"), "Q3 needs Q3.java");
        that(scheme.partsWithUnknownMax().isEmpty(), "no unknown maxima");
        equal(List.of("Q1a.java"), scheme.partsOf("Q1").get(0).answerFiles(), "Q1aTester grades Q1a.java");
        equal(List.of("Q2b.java"), scheme.partsOf("Q2").get(1).answerFiles(), "Q2bTester grades Q2b.java");
        that(scheme.partialCredit(), "partial credit on by default");
    }

    private static void configOverrides() throws Exception {
        section("grading.max / weight / penalty overrides");
        AppConfig cfg = config().with(Map.of("grading.max.Q3", "8", "grading.weight.Q1", "2",
                "grading.penalty.MISSING_HEADER", "0.5", "grading.partial.credit", "false"));
        MarkingScheme scheme = MarkingScheme.build(officialTesters(), cfg);
        near(2 * 6 + 10 + 8, scheme.maxTotal(), "Q1 doubled and Q3 max 8");
        near(0.5, scheme.penalty(model.AnomalyType.MISSING_HEADER), "penalty read");
        near(0.0, scheme.penalty(model.AnomalyType.MISSING_FILE), "no penalty by default");
        that(!scheme.partialCredit(), "partial credit switched off");
    }

    private static void rejectsBadConfig() throws Exception {
        section("negative or non-numeric config values are rejected");
        List<Path> testers = officialTesters();
        throwsA(IllegalStateException.class,
                () -> MarkingScheme.build(testers, config().with("grading.weight.Q1", "-1")), "negative weight");
        throwsA(IllegalStateException.class,
                () -> MarkingScheme.build(testers, config().with("grading.penalty.MISSING_FILE", "abc")),
                "non-numeric penalty");
    }
}
