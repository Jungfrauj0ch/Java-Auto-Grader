package report.diagnostics;

import java.util.*;


/*
 * An immutable diagnostic. Null optional values mean unavailable, never a
 * successful zero/false.
 */
// Keep diagnostic evidence separate from grading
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
        Map<String, String> copied = new LinkedHashMap<>();
        List<String> channels = new ArrayList<>(evidence.keySet());
        for (String channel : channels) {
            if (channel == null || !channel.matches("[A-Za-z][A-Za-z0-9_.-]*")) {
                throw new IllegalArgumentException("Evidence channel must be a simple name: " + channel);
            }
        }
        Collections.sort(channels);
        for (String channel : channels) {
            copied.put(channel, Objects.requireNonNull(evidence.get(channel), "evidence contents"));
        }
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

    /*
     * Stable ordering includes evidence, so parallel completion order never changes
     * the saved report.
     */
    public static Comparator<DiagnosticEntry> ordering() {
        return new Comparator<DiagnosticEntry>() {
            @Override
            public int compare(DiagnosticEntry first, DiagnosticEntry second) {
                int order = Integer.compare(stageOrder(first.stage), stageOrder(second.stage));
                if (order != 0) {
                    return order;
                }
                String[] firstNames = { first.stage, first.student, first.question, first.part,
                        first.tester, first.code };
                String[] secondNames = { second.stage, second.student, second.question, second.part,
                        second.tester, second.code };
                for (int i = 0; i < firstNames.length; i++) {
                    order = firstNames[i].compareTo(secondNames[i]);
                    if (order != 0) {
                        return order;
                    }
                }
                order = first.severity.compareTo(second.severity);
                if (order != 0) {
                    return order;
                }
                String[] firstDetails = { first.source, first.detail, nullable(first.autoFixed),
                        first.executionStatus, first.gradeStatus };
                String[] secondDetails = { second.source, second.detail, nullable(second.autoFixed),
                        second.executionStatus, second.gradeStatus };
                for (int i = 0; i < firstDetails.length; i++) {
                    order = firstDetails[i].compareTo(secondDetails[i]);
                    if (order != 0) {
                        return order;
                    }
                }
                order = Comparator.nullsFirst(Comparator.<Integer>naturalOrder())
                        .compare(first.exitCode, second.exitCode);
                if (order != 0) {
                    return order;
                }
                order = Comparator.nullsFirst(Comparator.<Long>naturalOrder())
                        .compare(first.durationMillis, second.durationMillis);
                if (order != 0) {
                    return order;
                }
                order = nullable(first.outputTruncated).compareTo(nullable(second.outputTruncated));
                if (order != 0) {
                    return order;
                }
                return compareEvidence(first.evidence, second.evidence);
            }
        };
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
        private final Map<String, String> evidence = new LinkedHashMap<>();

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
