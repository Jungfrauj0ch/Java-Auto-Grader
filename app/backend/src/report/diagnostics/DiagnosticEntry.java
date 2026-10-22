package report.diagnostics;

import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * An immutable diagnostic. Null optional values mean unavailable, never a
 * successful zero/false.
 */
// AI-assisted with Codex: keep diagnostic evidence separate from grading
// decisions and mutable workers.
public record DiagnosticEntry(String stage, String code, Severity severity, String student,
        String question, String part, String tester, String source, String detail, Boolean autoFixed,
        String executionStatus, String gradeStatus, Integer exitCode, Long durationMillis,
        Boolean outputTruncated, Map<String, String> evidence) {

    public enum Severity {
        INFO, WARNING, ERROR
    }

    public DiagnosticEntry {
        stage = text(stage);
        code = Objects.requireNonNull(code, "code");
        if (code.isBlank()) {
            throw new IllegalArgumentException("Diagnostic code must not be blank");
        }
        Objects.requireNonNull(severity, "severity");
        student = text(student);
        question = text(question);
        part = text(part);
        tester = text(tester);
        source = text(source);
        detail = text(detail);
        executionStatus = text(executionStatus);
        gradeStatus = text(gradeStatus);
        if (durationMillis != null && durationMillis < 0) {
            throw new IllegalArgumentException("Diagnostic duration must not be negative");
        }
        TreeMap<String, String> copied = new TreeMap<>();
        Objects.requireNonNull(evidence, "evidence").forEach((channel, contents) -> {
            if (channel == null || !channel.matches("[A-Za-z][A-Za-z0-9_.-]*")) {
                throw new IllegalArgumentException("Evidence channel must be a simple name: " + channel);
            }
            copied.put(channel, Objects.requireNonNull(contents, "evidence contents"));
        });
        evidence = Collections.unmodifiableMap(copied);
    }

    public static Builder builder(String stage, String code, Severity severity) {
        return new Builder(stage, code, severity);
    }

    public static DiagnosticEntry message(String stage, String code, Severity severity, String detail) {
        return builder(stage, code, severity).detail(detail).build();
    }

    public Builder toBuilder() {
        return builder(stage, code, severity).student(student).question(question).part(part).tester(tester)
                .source(source).detail(detail).autoFixed(autoFixed).executionStatus(executionStatus)
                .gradeStatus(gradeStatus).exitCode(exitCode).durationMillis(durationMillis)
                .outputTruncated(outputTruncated).evidence(evidence);
    }

    /**
     * Stable ordering includes evidence, so parallel completion order never changes
     * the saved report.
     */
    public static Comparator<DiagnosticEntry> ordering() {
        Comparator<String> strings = Comparator.naturalOrder();
        return Comparator.comparingInt((DiagnosticEntry e) -> stageOrder(e.stage))
                .thenComparing(DiagnosticEntry::stage).thenComparing(DiagnosticEntry::student)
                .thenComparing(DiagnosticEntry::question).thenComparing(DiagnosticEntry::part)
                .thenComparing(DiagnosticEntry::tester).thenComparing(DiagnosticEntry::code)
                .thenComparing(DiagnosticEntry::severity).thenComparing(DiagnosticEntry::source)
                .thenComparing(DiagnosticEntry::detail)
                .thenComparing(e -> nullable(e.autoFixed), strings)
                .thenComparing(DiagnosticEntry::executionStatus).thenComparing(DiagnosticEntry::gradeStatus)
                .thenComparing(e -> e.exitCode, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(e -> e.durationMillis, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(e -> nullable(e.outputTruncated), strings)
                .thenComparing(DiagnosticEntry::evidence, DiagnosticEntry::compareEvidence);
    }

    private static int stageOrder(String stage) {
        return switch (stage) {
            case "PREPARING" -> 0;
            case "ARRANGING" -> 1;
            case "TESTING", "COMPILATION" -> 2;
            case "EXECUTION" -> 3;
            case "GRADING" -> 4;
            case "CLEANUP" -> 5;
            case "SAVING" -> 6;
            case "COMPLETED", "FAILED", "CANCELLED" -> 7;
            default -> 8;
        };
    }

    private static int compareEvidence(Map<String, String> a, Map<String, String> b) {
        var first = a.entrySet().iterator();
        var second = b.entrySet().iterator();
        while (first.hasNext() && second.hasNext()) {
            var x = first.next();
            var y = second.next();
            int order = x.getKey().compareTo(y.getKey());
            if (order == 0) {
                order = x.getValue().compareTo(y.getValue());
            }
            if (order != 0) {
                return order;
            }
        }
        return Boolean.compare(first.hasNext(), second.hasNext());
    }

    private static String nullable(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    public static final class Builder {
        private final String stage;
        private final String code;
        private final Severity severity;
        private String student, question, part, tester, source, detail, executionStatus, gradeStatus;
        private Boolean autoFixed, outputTruncated;
        private Integer exitCode;
        private Long durationMillis;
        private final Map<String, String> evidence = new TreeMap<>();

        private Builder(String stage, String code, Severity severity) {
            this.stage = stage;
            this.code = code;
            this.severity = severity;
        }

        public Builder student(String value) {
            student = value;
            return this;
        }

        public Builder question(String value) {
            question = value;
            return this;
        }

        public Builder part(String value) {
            part = value;
            return this;
        }

        public Builder tester(String value) {
            tester = value;
            return this;
        }

        public Builder source(String value) {
            source = value;
            return this;
        }

        public Builder detail(String value) {
            detail = value;
            return this;
        }

        public Builder autoFixed(Boolean value) {
            autoFixed = value;
            return this;
        }

        public Builder executionStatus(String value) {
            executionStatus = value;
            return this;
        }

        public Builder gradeStatus(String value) {
            gradeStatus = value;
            return this;
        }

        public Builder exitCode(Integer value) {
            exitCode = value;
            return this;
        }

        public Builder durationMillis(Long value) {
            durationMillis = value;
            return this;
        }

        public Builder durationMillis(long value) {
            durationMillis = value;
            return this;
        }

        public Builder outputTruncated(Boolean value) {
            outputTruncated = value;
            return this;
        }

        public Builder evidence(String channel, String contents) {
            evidence.put(channel, contents);
            return this;
        }

        public Builder evidence(Map<String, String> values) {
            evidence.putAll(values);
            return this;
        }

        public DiagnosticEntry build() {
            return new DiagnosticEntry(stage, code, severity, student, question, part, tester, source, detail,
                    autoFixed, executionStatus, gradeStatus, exitCode, durationMillis, outputTruncated, evidence);
        }
    }
}
