package model;

import java.util.*;
import java.nio.file.Path;

public class Submission {

    private String username;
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

    public void rename(String username) {
        this.username = username;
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
        for (Anomaly anomaly : anomalies) {
            if (!anomaly.autoFixed()) {
                return true;
            }
        }
        return false;
    }
}
