package analytics;

import static testsupport.Check.*;

import java.util.List;

/** Unit tests: class summary on the dashboard (average, median, min, max). */
public final class StatisticsTest {

    public static void main(String[] args) {
        section("ground-truth class totals 12, 10, 10, 0, 20, 1");
        Statistics s = Statistics.of(List.of(12.0, 10.0, 10.0, 0.0, 20.0, 1.0));
        equal(6, s.count(), "count");
        near(53.0 / 6, s.mean(), "mean");
        near(10.0, s.median(), "median of an even count");
        near(0.0, s.min(), "minimum");
        near(20.0, s.max(), "maximum");

        section("odd count and empty input");
        near(3.0, Statistics.of(List.of(5, 1, 3)).median(), "median of odd count");
        that(Statistics.of(List.of()).isEmpty(), "empty statistics");
        done("StatisticsTest");
    }
}
