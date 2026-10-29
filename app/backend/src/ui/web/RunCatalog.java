package ui.web;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import marking.GradingRun;
import marking.ResultStore;
import marking.StudentResult;
import report.diagnostics.RunDiagnostics;

/**
 * Cached view of the saved runs in {@code results.dir}.
 *
 * <p>{@link ResultStore#listRuns()} re-validates every run folder, so the folder list is cached
 * and refreshed only after {@link #LIST_TTL}, or at once when a grading job finishes
 * ({@link #invalidate()}). Published run folders never change, so what was loaded for an id stays
 * valid while the id is listed: a lightweight summary per run (usernames and sections only) is
 * kept for every run, and full results (which can hold large tester output) and diagnostics for
 * the few most recently used.
 *
 * <p>Run ids from requests are accepted only when they look like a run folder name
 * ({@code yyyyMMdd-HHmmss[-n]}) <em>and</em> are in the cached listing; only then is the id
 * resolved under the results root. Request text never reaches {@link ResultStore#resolveRun},
 * which also accepts arbitrary paths.
 */
final class RunCatalog {

    /** Shape of a run folder name. */
    static final Pattern RUN_ID = Pattern.compile("\\d{8}-\\d{6}(-\\d+)?");

    /** How long a folder listing is trusted before it is read again. */
    static final Duration LIST_TTL = Duration.ofSeconds(30);

    private static final int FULL_RUNS_KEPT = 6;
    private static final int DIAGNOSTICS_KEPT = 4;

    private final ResultStore store;
    private final Clock clock;

    // all guarded by this
    private List<String> ids;
    private Instant listedAt;
    private final Map<String, GradingRun> summaries = new HashMap<>();
    private final Set<String> unreadable = new HashSet<>();
    private final Map<String, GradingRun> runs = new Lru<>(FULL_RUNS_KEPT);
    private final Map<String, RunDiagnostics> diagnostics = new Lru<>(DIAGNOSTICS_KEPT);

    RunCatalog(ResultStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** True when the text has the shape of a run id; says nothing about whether the run exists. */
    static boolean isRunId(String id) {
        return id != null && id.length() <= 64 && RUN_ID.matcher(id).matches();
    }

    /** Saved run ids, newest first. */
    synchronized List<String> ids() throws IOException {
        Instant now = clock.instant();
        if (ids == null || listedAt == null || !now.isBefore(listedAt.plus(LIST_TTL))) {
            List<String> listed = new ArrayList<>();
            for (Path folder : store.listRuns()) {
                String id = folder.getFileName().toString();
                if (isRunId(id)) {
                    listed.add(id);
                }
            }
            ids = List.copyOf(listed);
            listedAt = now;
            summaries.keySet().retainAll(ids);
            unreadable.retainAll(ids);
            runs.keySet().retainAll(ids);
            diagnostics.keySet().retainAll(ids);
        }
        return ids;
    }

    /** The folder of a listed run, or empty when the id is malformed or not a saved run. */
    synchronized Optional<Path> folder(String id) throws IOException {
        if (!isRunId(id) || !ids().contains(id)) {
            return Optional.empty();
        }
        return Optional.of(store.root().resolve(id));
    }

    /** Full results of a listed run; empty when the id is unknown or the run cannot be read. */
    synchronized Optional<GradingRun> run(String id) throws IOException {
        Optional<Path> folder = folder(id);
        if (folder.isEmpty() || unreadable.contains(id)) {
            return Optional.empty();
        }
        GradingRun run = runs.get(id);
        if (run == null) {
            run = load(id, folder.get());
            if (run == null) {
                return Optional.empty();
            }
        }
        return Optional.of(run);
    }

    /**
     * Every readable run, newest first, as summaries: run id, time, source and each student's
     * username and section, without marks. Enough for scoping and listing.
     */
    synchronized List<GradingRun> summaries() throws IOException {
        List<GradingRun> list = new ArrayList<>();
        for (String id : ids()) {
            if (unreadable.contains(id)) {
                continue;
            }
            GradingRun summary = summaries.get(id);
            if (summary == null && load(id, store.root().resolve(id)) != null) {
                summary = summaries.get(id);
            }
            if (summary != null) {
                list.add(summary);
            }
        }
        return list;
    }

    /** Diagnostics saved with a listed run (an "unavailable" report for older runs). */
    synchronized Optional<RunDiagnostics> diagnostics(String id) throws IOException {
        Optional<Path> folder = folder(id);
        if (folder.isEmpty()) {
            return Optional.empty();
        }
        RunDiagnostics report = diagnostics.get(id);
        if (report == null) {
            report = store.loadDiagnostics(folder.get());
            diagnostics.put(id, report);
        }
        return Optional.of(report);
    }

    /** Forgets the folder listing, so the next request sees runs saved since. */
    synchronized void invalidate() {
        ids = null;
        listedAt = null;
    }

    /** Loads and caches a run under its folder name; null (and remembered) when it cannot be read. */
    private GradingRun load(String id, Path folder) {
        GradingRun loaded;
        try {
            loaded = store.load(folder);
        } catch (IOException | RuntimeException e) {
            unreadable.add(id);
            System.err.println("Saved run " + id + " could not be read and is hidden from the dashboard: "
                    + HttpIO.printable(e.getMessage(), 500));
            return null;
        }
        // The folder name is the id clients use, even when run.properties says otherwise.
        GradingRun run = new GradingRun(id, loaded.createdAt(), loaded.source(), loaded.students());
        runs.put(id, run);
        summaries.put(id, summary(run));
        return run;
    }

    private static GradingRun summary(GradingRun run) {
        List<StudentResult> students = run.students().stream()
                .map(s -> new StudentResult(s.username(), s.section(), List.of(), 0, List.of(), List.of()))
                .toList();
        return new GradingRun(run.runId(), run.createdAt(), run.source(), students);
    }

    /** A small access-ordered cache. */
    private static final class Lru<K, V> extends LinkedHashMap<K, V> {
        private static final long serialVersionUID = 1L;
        private final int capacity;

        Lru(int capacity) {
            super(16, 0.75f, true);
            this.capacity = capacity;
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
            return size() > capacity;
        }
    }
}
