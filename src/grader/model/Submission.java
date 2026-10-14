package grader.model;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class Submission {

    private final String username;
    private final Path sourceFile;
    private final List<Anomaly> anomalies = new ArrayList<>();
    private Path arrangedDir;

    public Submission(String username, Path sourceFile) {
        this.username = username;
        this.sourceFile = sourceFile;
    }

    public String getUsername() {
        return username;
    }

    public Path getSourceFile() {
        return sourceFile;
    }

    public Path getArrangedDir() {
        return arrangedDir;
    }

    public void setArrangedDir(Path arrangedDir) {
        this.arrangedDir = arrangedDir;
    }

    public void addAnomaly(AnomalyType type, String detail, boolean autoFixed) {
        anomalies.add(new Anomaly(type, detail, autoFixed));
    }

    public List<Anomaly> getAnomalies() {
        return List.copyOf(anomalies);
    }

    public boolean needsAttention() {
        return anomalies.stream().anyMatch(a -> !a.autoFixed());
    }
}
