package grading;

/** Rounding, comparison and display rules shared by every mark the engine produces. */
public final class MarkMath {

    static final double EPSILON = 1e-6;

    private MarkMath() {
    }

    /** Marks are kept to two decimal places so totals add up the same way in every report. */
    public static double round(double marks) {
        return Math.round(marks * 100.0) / 100.0;
    }

    static double clamp(double marks, double min, double max) {
        return Math.max(min, Math.min(max, marks));
    }

    /** "3" rather than "3.0", "2.5" stays "2.5". */
    public static String format(double marks) {
        if (Double.isNaN(marks)) {
            return "-";
        }
        double rounded = round(marks);
        return rounded == Math.rint(rounded)
                ? String.valueOf((long) rounded)
                : String.valueOf(rounded);
    }
}
