package report.scoresheet;

import static testsupport.Check.*;

import java.io.IOException;
import java.nio.file.Path;
import testsupport.Check;

/** Unit tests: the eLearn course scoresheet (IS442-ScoreSheet.csv) the marks are exported into. */
public final class ScoresheetTemplateTest {
    private static final String HEADER = String.join(",", ScoresheetTemplate.HEADER);

    public static void main(String[] args) throws Exception {
        section("the sample IS442 scoresheet is accepted");
        Path sample = Check.projectRoot().resolve("app/backend/test/resources/IS442-ScoreSheet.csv");
        ScoresheetTemplate t = ScoresheetTemplate.load(sample);
        equal(6, t.rows().size(), "six students");
        equal(0, t.prefilledMarks(), "numerators start blank");
        equal(java.util.List.of("20"), t.denominators(), "denominator is the paper total 20");
        equal("#ping.lee.2023", t.rows().get(0).get(ScoresheetTemplate.USERNAME), "username column");

        section("invalid templates are rejected");
        throwsA(IOException.class, () -> ScoresheetTemplate.parse("Username,Score\n#a,1\n", "bad.csv"), "wrong header");
        throwsA(IOException.class, () -> ScoresheetTemplate.parse(HEADER + "\n#1,#a,_,A,a@x,,20,#\n#2,#a,_,B,b@x,,20,#\n",
                "dup.csv"), "duplicate username");
        throwsA(IOException.class, () -> ScoresheetTemplate.parse(HEADER + "\n#1,#a,_,A,a@x,,20\n", "short.csv"),
                "row with seven cells");
        throwsA(IOException.class, () -> ScoresheetTemplate.parse(HEADER + "\n#1,#a,_,A,a@x,,20,#\n\n#2,#b,_,B,b@x,,20,#\n",
                "gap.csv"), "blank row between students");
        done("ScoresheetTemplateTest");
    }
}
