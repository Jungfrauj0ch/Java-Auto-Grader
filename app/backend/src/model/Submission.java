package model;

import java.util.*;
import java.nio.file.Path;

public class Submission {

    private String username;
    private final Path sourceFile;
    private final List<Anomaly> anomalies = new ArrayList<>();
    private Path arrangedDir;
    private String studentName = "";
    private String studentEmail = "";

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

    public String getStudentName() {
        return studentName;
    }

    public void setStudentName(String studentName) {
        this.studentName = studentName;
    }

    public String getStudentEmail() {
        return studentEmail;
    }

    public void setStudentEmail(String studentEmail) {
        this.studentEmail = studentEmail;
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
