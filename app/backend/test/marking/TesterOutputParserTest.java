package marking;

import static testsupport.Check.*;

import marking.TestCaseResult.Outcome;
import marking.TesterOutputParser.TesterOutput;

/**
 * Unit tests: reading the course tester output format (exam rule 4, "exactly the same output").
 * The testers print "Test n: ...", Expected/Actual, a Passed/Failed verdict, and the score last.
 */
public final class TesterOutputParserTest {
    private static final TesterOutputParser PARSER = new TesterOutputParser();

    public static void main(String[] args) {
        allPassed();
        mixedVerdicts();
        exceptionVerdict();
        studentNoiseIgnored();
        killedMidTest();
        emptyOutput();
        done("TesterOutputParserTest");
    }

    private static void allPassed() {
        section("all tests passed with final score line");
        TesterOutput out = PARSER.parse("""
                -------------------------------------------------------
                ---------------------- Q1a ----------------------------
                Test 1: getIsogramWords([alice, ben, cathy])
                Expected  :|[alice, ben, cathy]|
                Actual    :|[alice, ben, cathy]|
                Passed
                -------------------------------------------------------
                Test 2: getIsogramWords([ellen, alan, zoe])
                Expected  :|[zoe]|
                Actual    :|[zoe]|
                Passed
                -------------------------------------------------------
                3.0
                """);
        equal(2, out.testCases().size(), "two test cases");
        near(3.0, out.reportedScore().getAsDouble(), "final score line read");
        equal(2L, out.passedCount(), "both passed");
        equal("[zoe]", out.testCases().get(1).expected(), "expected value captured between pipes");
        equal("getIsogramWords([ellen, alan, zoe])", out.testCases().get(1).description(), "test description");
        that(out.finished(), "finished when a score is printed");
    }

    private static void mixedVerdicts() {
        section("failed test keeps expected and actual");
        TesterOutput out = PARSER.parse("""
                Test 1: getSumOfEvenIntegers([10, a, 3, true, 20.0, 4])
                Expected  :|14|
                Actual    :|34|
                Failed
                Test 2: getSumOfEvenIntegers([2])
                Expected  :|2|
                Actual    :|2|
                Passed
                1.0
                """);
        equal(Outcome.FAILED, out.testCases().get(0).outcome(), "first test failed");
        equal("34", out.testCases().get(0).actual(), "actual value of failed test");
        equal(1L, out.passedCount(), "one passed");
    }

    private static void exceptionVerdict() {
        section("Failed -> Exception verdict");
        TesterOutput out = PARSER.parse("""
                Test 1: getTopStudent(students.txt, IS999)
                Failed -> Exception
                0.0
                """);
        TestCaseResult t = out.testCases().get(0);
        that(!t.passed(), "exception is not a pass");
        that(t.outcome() == Outcome.EXCEPTION || t.outcome() == Outcome.FAILED, "exception verdict recorded");
    }

    private static void studentNoiseIgnored() {
        section("debug prints from student code are ignored");
        TesterOutput out = PARSER.parse("""
                hello from student main
                42
                Test 1: getAverageAge(persons.txt, LEE)
                debug: reading line John LEE-28
                Expected  :|30.0|
                Actual    :|30.0|
                Passed
                1.0
                """);
        equal(1, out.testCases().size(), "noise before first test is not a test");
        near(1.0, out.reportedScore().getAsDouble(), "score is the last line, not a debug number");
    }

    private static void killedMidTest() {
        section("tester killed mid-test (timeout) leaves NOT_RUN verdict");
        TesterOutput out = PARSER.parse("""
                Test 1: getAverageAge(persons.txt, LEE)
                Passed
                Test 2: getAverageAge(persons.txt, Lee)
                """);
        equal(2, out.testCases().size(), "both headers seen");
        equal(Outcome.NOT_RUN, out.testCases().get(1).outcome(), "second test never got a verdict");
        that(!out.finished(), "no score line means not finished");
    }

    private static void emptyOutput() {
        section("empty / null output");
        that(PARSER.parse("").testCases().isEmpty(), "empty output has no tests");
        that(PARSER.parse(null).reportedScore().isEmpty(), "null output has no score");
    }
}
