package analytics;

/**
 * Marks grouped into equal-width bins, with the counts a normal distribution of
 * the same mean and standard deviation would predict, for drawing a bell curve
 * over the bars.
 */
public final class Histogram {

    private final double lower;
    private final double upper;
    private final int[] counts;
    private final double[] expected;
    private final int total;

    private Histogram(double lower, double upper, int[] counts, double[] expected, int total) {
        this.lower = lower;
        this.upper = upper;
        this.counts = counts;
        this.expected = expected;
        this.total = total;
    }

    /**
     * @param values marks to bin
     * @param lower  left edge of the first bin
     * @param upper  right edge of the last bin (values equal to it fall in the last bin)
     * @param bins   number of bins, at least 1
     */
    public static Histogram of(double[] values, double lower, double upper, int bins) {
        if (bins < 1) {
            throw new IllegalArgumentException("bins must be >= 1");
        }
        if (!(upper > lower)) {
            upper = lower + 1;
        }
        int[] counts = new int[bins];
        double width = (upper - lower) / bins;
        for (double v : values) {
            int index = (int) Math.floor((v - lower) / width);
            counts[Math.max(0, Math.min(bins - 1, index))]++;
        }

        Statistics stats = Statistics.of(values);
        double[] expected = new double[bins];
        if (!stats.isEmpty()) {
            double sd = stats.stdDev();
            for (int i = 0; i < bins; i++) {
                double from = lower + i * width;
                double to = from + width;
                if (sd == 0) {
                    boolean holdsMean = stats.mean() >= from && (stats.mean() < to || i == bins - 1);
                    expected[i] = holdsMean ? values.length : 0;
                } else {
                    expected[i] = values.length
                            * (normalCdf((to - stats.mean()) / sd) - normalCdf((from - stats.mean()) / sd));
                }
            }
        }
        return new Histogram(lower, upper, counts, expected, values.length);
    }

    public int bins() {
        return counts.length;
    }

    public int count(int bin) {
        return counts[bin];
    }

    /** Count a normal curve with the class mean and standard deviation predicts for this bin. */
    public double expected(int bin) {
        return expected[bin];
    }

    public double binStart(int bin) {
        return lower + bin * width();
    }

    public double binEnd(int bin) {
        return binStart(bin) + width();
    }

    public double width() {
        return (upper - lower) / counts.length;
    }

    public int total() {
        return total;
    }

    public int maxCount() {
        int max = 0;
        for (int c : counts) {
            max = Math.max(max, c);
        }
        return max;
    }

    public double maxExpected() {
        double max = 0;
        for (double e : expected) {
            max = Math.max(max, e);
        }
        return max;
    }

    /** "40-50" style label; the last bin is closed on the right. */
    public String label(int bin) {
        return trim(binStart(bin)) + "-" + trim(binEnd(bin));
    }

    /** Standard normal cumulative distribution, via the Abramowitz-Stegun erf approximation (error &lt; 1.5e-7). */
    public static double normalCdf(double z) {
        return 0.5 * (1 + erf(z / Math.sqrt(2)));
    }

    private static double erf(double x) {
        double sign = Math.signum(x);
        double ax = Math.abs(x);
        double t = 1 / (1 + 0.3275911 * ax);
        double poly = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))));
        return sign * (1 - poly * Math.exp(-ax * ax));
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format("%.1f", v);
    }
}
