package analytics;

import java.util.*;


/**
 * Descriptive statistics for a set of marks. Every value is NaN for an empty set.
 *
 * <p>Standard deviation is the population form (the class is the whole
 * population, not a sample); {@link #sampleStdDev()} is there if a sample
 * estimate is wanted. Percentiles use linear interpolation between closest
 * ranks, the same method as Excel's PERCENTILE.INC.
 */
public final class Statistics {

    private final double[] sorted;
    private final double mean;
    private final double variance;

    private Statistics(double[] values) {
        this.sorted = values.clone();
        Arrays.sort(sorted);
        double sum = 0;
        for (double v : sorted) {
            sum += v;
        }
        mean = sorted.length == 0 ? Double.NaN : sum / sorted.length;
        double squares = 0;
        for (double v : sorted) {
            squares += (v - mean) * (v - mean);
        }
        variance = sorted.length == 0 ? Double.NaN : squares / sorted.length;
    }

    public static Statistics of(double... values) {
        return new Statistics(values);
    }

    public static Statistics of(Collection<? extends Number> values) {
        double[] numbers = new double[values.size()];
        int index = 0;
        for (Number value : values) {
            numbers[index++] = value.doubleValue();
        }
        return new Statistics(numbers);
    }

    public int count() {
        return sorted.length;
    }

    public boolean isEmpty() {
        return sorted.length == 0;
    }

    public double mean() {
        return mean;
    }

    public double median() {
        return percentile(50);
    }

    public double min() {
        return isEmpty() ? Double.NaN : sorted[0];
    }

    public double max() {
        return isEmpty() ? Double.NaN : sorted[sorted.length - 1];
    }

    public double variance() {
        return variance;
    }

    public double stdDev() {
        return Math.sqrt(variance);
    }

    public double sampleStdDev() {
        return sorted.length < 2 ? Double.NaN : Math.sqrt(variance * sorted.length / (sorted.length - 1));
    }

    public double q1() {
        return percentile(25);
    }

    public double q3() {
        return percentile(75);
    }

    public double iqr() {
        return q3() - q1();
    }

    /** @param p percentile in 0..100 */
    public double percentile(double p) {
        if (isEmpty()) {
            return Double.NaN;
        }
        if (p < 0 || p > 100) {
            throw new IllegalArgumentException("percentile must be within 0..100: " + p);
        }
        double rank = p / 100.0 * (sorted.length - 1);
        int lower = (int) Math.floor(rank);
        int upper = (int) Math.ceil(rank);
        return sorted[lower] + (rank - lower) * (sorted[upper] - sorted[lower]);
    }

    /**
     * Skewness (population, Fisher-Pearson). Negative means a long tail of low
     * marks, i.e. most of the class did well; positive means the opposite.
     * 0 when every mark is the same.
     */
    public double skewness() {
        if (isEmpty()) {
            return Double.NaN;
        }
        double sd = stdDev();
        if (sd == 0) {
            return 0;
        }
        double cubes = 0;
        for (double v : sorted) {
            cubes += Math.pow((v - mean) / sd, 3);
        }
        return cubes / sorted.length;
    }

    /** Most frequent values (after rounding to 2 dp). Empty when every value occurs once. */
    public List<Double> modes() {
        Map<Double, Integer> counts = new TreeMap<>();
        for (double v : sorted) {
            double rounded = Math.round(v * 100) / 100.0;
            counts.put(rounded, counts.getOrDefault(rounded, 0) + 1);
        }
        int best = 0;
        for (int count : counts.values()) {
            best = Math.max(best, count);
        }
        List<Double> modes = new ArrayList<>();
        if (best > 1) {
            for (var entry : counts.entrySet()) {
                if (entry.getValue() == best) {
                    modes.add(entry.getKey());
                }
            }
        }
        return modes;
    }

    /** z-score of {@code value} against this distribution; 0 when there is no spread. */
    public double zScore(double value) {
        double sd = stdDev();
        return sd == 0 || Double.isNaN(sd) ? 0 : (value - mean) / sd;
    }

    double[] sortedValues() {
        return sorted.clone();
    }
}
