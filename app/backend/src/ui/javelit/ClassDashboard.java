package ui.javelit;

import analytics.ClassAnalytics;
import analytics.StudentStanding;
import config.AppConfig;
import grader.GraderSettings;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import marking.GradingRun;
import marking.ResultStore;
import marking.StudentResult;

/**
 * Class results for one saved grading run, prepared for the frontend dashboard.
 * Reads the run exactly as the grading engine saved it; nothing is regraded or written.
 */
public record ClassDashboard(GradingRun run, ClassAnalytics analytics, List<Band> distribution,
        List<FollowUp> followUps) {

    public static final String BELOW_PASS_MARK = "Below the pass mark";
    private static final int BANDS = 10;

    public ClassDashboard {
        distribution = List.copyOf(distribution);
        followUps = List.copyOf(followUps);
    }

    /** Students whose percentage is at least {@code from} and below {@code to}; the last band includes 100. */
    public record Band(String label, int from, int to, int students) {
    }

    /** A student a marker should look at, with every reason: the pass mark first, then the review flags. */
    public record FollowUp(StudentResult student, int rank, List<String> reasons) {
        public FollowUp {
            reasons = List.copyOf(reasons);
        }
    }

    /** Loads a saved run folder; the pass mark comes from analytics.pass.percent in the config. */
    public static ClassDashboard load(Path run, Path configuration) throws IOException {
        Path folder = run.toAbsolutePath().normalize();
        GradingRun graded = new ResultStore(folder.getParent()).load(folder);
        return of(graded, GraderSettings.from(AppConfig.load(configuration)).analytics());
    }

    public static ClassDashboard of(GradingRun run, ClassAnalytics.Settings settings) {
        ClassAnalytics analytics = ClassAnalytics.compute(run.students(), null, settings);
        return new ClassDashboard(run, analytics, distribution(run.students()), followUps(analytics));
    }

    /** True when every percentage in the band is below the pass mark. */
    public boolean belowPassMark(Band band) {
        return band.to() <= analytics.settings().passPercent();
    }

    /** Students at or above the pass mark. */
    public int passing() {
        return analytics.size() - countBelowPassMark();
    }

    private int countBelowPassMark() {
        int below = 0;
        for (StudentResult student : analytics.students()) {
            if (student.percent() < analytics.settings().passPercent()) {
                below++;
            }
        }
        return below;
    }

    /** Ten equal bands of percentage: 0-10, 10-20, ... 90-100. */
    static List<Band> distribution(List<StudentResult> students) {
        int[] counts = new int[BANDS];
        int width = 100 / BANDS;
        for (StudentResult student : students) {
            // The small allowance keeps a mark such as 70% out of the band below after rounding.
            int band = (int) Math.floor((student.percent() + 1e-9) / width);
            counts[Math.max(0, Math.min(BANDS - 1, band))]++;
        }
        List<Band> bands = new ArrayList<>();
        for (int i = 0; i < BANDS; i++) {
            bands.add(new Band(i * width + "-" + (i + 1) * width, i * width, (i + 1) * width, counts[i]));
        }
        return bands;
    }

    /** Students below the pass mark or flagged for review, lowest percentage first. */
    static List<FollowUp> followUps(ClassAnalytics analytics) {
        List<FollowUp> selected = new ArrayList<>();
        for (StudentStanding standing : analytics.standings()) {
            StudentResult student = standing.student();
            List<String> reasons = new ArrayList<>();
            if (student.percent() < analytics.settings().passPercent()) {
                reasons.add(BELOW_PASS_MARK);
            }
            reasons.addAll(student.flags());
            if (!reasons.isEmpty()) {
                selected.add(new FollowUp(student, standing.rank(), reasons));
            }
        }
        selected.sort(new Comparator<FollowUp>() {
            @Override
            public int compare(FollowUp first, FollowUp second) {
                int order = Double.compare(first.student().percent(), second.student().percent());
                return order != 0 ? order : first.student().username().compareTo(second.student().username());
            }
        });
        return selected;
    }
}
