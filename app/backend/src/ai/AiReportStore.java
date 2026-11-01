package ai;

import filesystem.FileTree;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.List;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/** Immutable enrichment artifacts outside the published grading bundle. */
final class AiReportStore {
    private static final List<String> FILES = List.of("request.json", "response.json", "report.txt");
    private static final long MAX_FILE_BYTES = 512 * 1024;
    private AiReportStore() { }

    static Path save(Path savedRun, AiRequest request, AiReport report) throws IOException {
        Path run = savedRun.toAbsolutePath().normalize();
        regularDirectory(run);
        Path root = run.getParent().resolve(".ai-reviews");
        ensureDirectory(root);
        root = root.resolve(run.getFileName());
        ensureDirectory(root);
        Path stage = Files.createTempDirectory(root, ".pending-");
        try {
            String payload = request.payload();
            String response = Json.write(report.data());
            String text = report.text();
            write(stage.resolve("request.json"), payload);
            write(stage.resolve("response.json"), response);
            write(stage.resolve("report.txt"), text);
            Properties metadata = new Properties();
            metadata.setProperty("version", "1");
            metadata.setProperty("run.id", report.runId());
            metadata.setProperty("student", report.student());
            metadata.setProperty("task", report.task().option());
            metadata.setProperty("model", report.model());
            if (!report.provider().isBlank()) { metadata.setProperty("provider", report.provider()); }
            metadata.setProperty("generated.at", report.generatedAt().toString());
            metadata.setProperty("prompt.version", request.promptVersion());
            metadata.setProperty("input.sha256", request.inputHash());
            metadata.setProperty("sha256.request.json", AiRequest.sha256(payload));
            metadata.setProperty("sha256.response.json", AiRequest.sha256(response));
            metadata.setProperty("sha256.report.txt", AiRequest.sha256(text));
            StringWriter buffer = new StringWriter();
            metadata.store(buffer, "AI assistance provenance; marks are unchanged");
            write(stage.resolve("review.properties"), buffer.toString());
            Path destination = root.resolve(Instant.now().toString().replace(":", "-") + "-" + UUID.randomUUID());
            Files.move(stage, destination, StandardCopyOption.ATOMIC_MOVE);
            return destination.resolve("report.txt");
        } catch (IOException | RuntimeException failure) {
            try { FileTree.deleteRecursively(stage); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    static String load(Path file) throws IOException {
        return loadData(file).text();
    }

    /** Both text downloads and the UI use the same integrity and provenance checks. */
    static AiReport loadData(Path file) throws IOException {
        Path report = file.toAbsolutePath().normalize();
        if (!report.getFileName().toString().equals("report.txt")) {
            throw new IOException("Select an AI report.txt file.");
        }
        regularDirectory(report.getParent());
        Properties metadata = new Properties();
        try {
            metadata.load(new StringReader(read(report.getParent().resolve("review.properties"))));
        } catch (IllegalArgumentException malformedMetadata) {
            throw new IOException("AI report metadata is malformed.", malformedMetadata);
        }
        if (!"1".equals(metadata.getProperty("version"))) { throw new IOException("Unsupported AI report version."); }
        Map<String, String> contents = new LinkedHashMap<>();
        for (String name : FILES) {
            String content = read(report.getParent().resolve(name));
            if (!AiRequest.sha256(content).equals(metadata.getProperty("sha256." + name))) {
                throw new IOException("AI report integrity check failed for " + name + ".");
            }
            contents.put(name, content);
        }
        try {
            String promptVersion = metadata.getProperty("prompt.version");
            if (!AiRequest.supportsPromptVersion(promptVersion)) {
                throw new IllegalArgumentException();
            }
            Map<String, Object> payload = Json.object(Json.read(contents.get("request.json")));
            AiTask task = AiTask.parse(Json.string(payload.get("task")));
            String context = Json.string(payload.get("assessment_context"));
            Map<String, Object> evidence = Json.object(payload.get("evidence"));
            var ids = new HashSet<String>();
            for (Object row : Json.array(evidence.get("records"))) {
                if (!ids.add(Json.string(Json.object(row).get("id")))) { throw new IllegalArgumentException(); }
            }
            String hash = AiRequest.hash(promptVersion, task, context, Json.write(evidence));
            if (!hash.equals(metadata.getProperty("input.sha256"))
                    || !task.option().equals(metadata.getProperty("task"))) { throw new IllegalArgumentException(); }
            AiRequest request = new AiRequest(task, metadata.getProperty("run.id"), metadata.getProperty("student"),
                    context, Json.write(evidence), hash, ids, promptVersion);
            AiReport parsed = AiReport.parse(contents.get("response.json"), request, metadata.getProperty("model"),
                    metadata.getProperty("provider", ""));
            AiReport restored = new AiReport(task, parsed.runId(), parsed.student(), parsed.model(), parsed.provider(),
                    Instant.parse(metadata.getProperty("generated.at")), hash, parsed.summary(),
                    parsed.findings(), parsed.limitations(), parsed.promptVersion(), parsed.observedFacts(), parsed.ratings(), parsed.question());
            if (!restored.text().equals(contents.get("report.txt"))) { throw new IllegalArgumentException(); }
            return restored;
        } catch (RuntimeException e) {
            throw new IOException("AI report provenance or content is inconsistent.");
        }
    }

    static void regularDirectory(Path path) throws IOException {
        for (Path part = path.toAbsolutePath().normalize(); part != null; part = part.getParent()) {
            BasicFileAttributes attributes = Files.readAttributes(part, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
                throw new IOException("AI reports require ordinary directories, without symbolic links: " + part);
            }
        }
    }
    private static void ensureDirectory(Path path) throws IOException {
        regularDirectory(path.getParent());
        try { Files.createDirectory(path); }
        catch (java.nio.file.FileAlreadyExistsException alreadyCreated) {
            // Another explicit review may have created the shared report root concurrently.
        }
        regularDirectory(path);
    }
    private static String read(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_FILE_BYTES) {
            throw new IOException("AI report file is missing, linked or too large.");
        }
        // Bounded even if a file grows between metadata inspection and read.
        try (var stream = Files.newInputStream(file)) {
            byte[] bytes = stream.readNBytes((int) MAX_FILE_BYTES + 1);
            if (bytes.length > MAX_FILE_BYTES) { throw new IOException("AI report file is too large."); }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }
    private static void write(Path file, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE_BYTES) { throw new IOException("AI report file is too large."); }
        Files.write(file, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }
}
