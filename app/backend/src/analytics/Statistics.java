package analytics;

import java.util.Arrays;
import java.util.Collection;

/** Average, median and score range used by the dashboard. Empty sets return NaN. */
public final class Statistics {

    private final double[] sorted;
    private final double mean;

    private Statistics(Collection<? extends Number> values) {
        sorted = new double[values.size()];
        int index = 0;
        double sum = 0;
        for (Number value : values) {
            double score = value.doubleValue();
            sorted[index++] = score;
            sum += score;
        }
        Arrays.sort(sorted);
        mean = sorted.length == 0 ? Double.NaN : sum / sorted.length;
    }

    public static Statistics of(Collection<? extends Number> values) {
        return new Statistics(values);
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
        if (isEmpty()) { return Double.NaN; }
        int middle = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[middle] : sorted[middle - 1] / 2 + sorted[middle] / 2;
    }

    public double min() {
        return isEmpty() ? Double.NaN : sorted[0];
    }

    public double max() {
        return isEmpty() ? Double.NaN : sorted[sorted.length - 1];
    }

}
