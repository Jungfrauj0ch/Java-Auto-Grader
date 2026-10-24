package grader;

import filesystem.FileTree;

import java.util.*;
import grading.ResultStore;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import report.diagnostics.*;

public final class AttemptReportsTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            Instant now = Instant.now();
            RunDiagnostics report = new RunDiagnostics("attempt-fixture", "", RunDiagnostics.Outcome.FAILED,
                    RunDiagnostics.Coverage.PARTIAL, now, now, "fixture", List.of());
            Path results = f.root.resolve("results").toAbsolutePath();
            Path saved = AttemptReports.save(report, results, DiagnosticsIO::write,
                    () -> Files.createTempDirectory(f.root, "fallback-"));
            check(saved.startsWith(results.resolve(".attempts")), "failure kept outside run history");
            check(DiagnosticsIO.read(saved).equals(report), "attempt report round trip");
            check(new ResultStore(results).listRuns().isEmpty(), "failure is not a graded run");
            try { new ResultStore(results).load(saved); throw new AssertionError("attempt loaded as grades"); }
            catch (IOException expected) { checks++; }

            Path blocker = Files.writeString(f.root.resolve("blocked"), "preserve");
            Path fallback = AttemptReports.save(report, blocker, DiagnosticsIO::write,
                    () -> Files.createTempDirectory(f.root, "fallback-"));
            check(fallback.startsWith(f.root) && !fallback.startsWith(results), "unusable output uses temporary location");
            boolean hasFallbackReason = false;
            for (var e : DiagnosticsIO.read(fallback).entries()) {
                if (e.code().equals("DIAGNOSTIC_TEMPORARY_FALLBACK")) {
                    hasFallbackReason = true;
                    break;
                }
            }
            check(hasFallbackReason, "fallback reason retained");
            check(Files.readString(blocker).equals("preserve"), "blocked location untouched");

            AtomicInteger writes = new AtomicInteger();
            Path recovered = AttemptReports.save(report, results, (value, folder) -> {
                if (writes.incrementAndGet() == 1) { Files.writeString(folder.resolve("partial"), "partial"); throw new IOException("injected write failure"); }
                DiagnosticsIO.write(value, folder);
            }, () -> Files.createTempDirectory(f.root, "fallback-"));
            check(writes.get() == 2 && DiagnosticsIO.read(recovered).outcome() == RunDiagnostics.Outcome.FAILED,
                    "failed preferred write retries in fallback");
            {
                var paths = FileTree.list(results.resolve(".attempts"));
                boolean noPendingFolders = true;
                for (Path path : paths) {
                    if (path.getFileName().toString().startsWith(".pending-")) {
                        noPendingFolders = false;
                        break;
                    }
                }
                check(noPendingFolders, "failed stage cleaned");
            }
            try {
                AttemptReports.save(report, results, (value, folder) -> { throw new IOException("writer unavailable"); },
                        () -> Files.createTempDirectory(f.root, "fallback-"));
                throw new AssertionError("failed diagnostic write reported success");
            } catch (IOException expected) {
                check(expected.getSuppressed().length == 1 && expected.getMessage().contains("writer unavailable"),
                        "both persistence failures retained");
            }
            directoryAlias(f, report);
        }
        System.out.println("AttemptReportsTest: " + checks + " checks passed.");
    }

    /** A junction to another folder inside results must be rejected just like an external alias. */
    private static void directoryAlias(PipelineFixture fixture, RunDiagnostics report) throws Exception {
        Path results = Files.createDirectory(fixture.root.resolve("alias-results")).toRealPath();
        Path target = Files.createDirectory(results.resolve("20261014-010203"));
        Path sentinel = Files.writeString(target.resolve("preserve.txt"), "completed-run contents");
        Path link = results.resolve(".attempts");
        try {
            if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                Process process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                        .redirectErrorStream(true).start();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new IOException("Timed out creating the attempt-directory junction fixture");
                }
                if (process.exitValue() != 0) {
                    throw new IOException("Could not create the attempt-directory junction: "
                            + new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            } else {
                Files.createSymbolicLink(link, target);
            }
            check(!link.toRealPath().equals(link), "fixture points into another folder inside results");
            AtomicInteger writes = new AtomicInteger();
            Path saved = AttemptReports.save(report, results, (value, directory) -> {
                writes.incrementAndGet();
                check(!directory.toRealPath().startsWith(target), "no artifact is written through the alias");
                DiagnosticsIO.write(value, directory);
            }, () -> Files.createTempDirectory(fixture.root, "alias-fallback-"));
            check(!saved.startsWith(results), "internal result-directory alias forces temporary fallback");
            check(writes.get() == 1, "only the fallback writer is called");
            boolean hasAliasRefusal = false;
            for (var e : DiagnosticsIO.read(saved).entries()) {
                if (e.code().equals("DIAGNOSTIC_TEMPORARY_FALLBACK")
                    && e.detail().contains("dedicated validated location")) {
                    hasAliasRefusal = true;
                    break;
                }
            }
            check(hasAliasRefusal, "alias refusal is retained in fallback diagnostics");
            check(Files.readString(sentinel).equals("completed-run contents"), "pre-existing target file is unchanged");
            {
                var files = FileTree.list(target); check(files.size() == 1, "no staging or final attempt folder added to completed run"); }
        } finally {
            // Delete only the link before fixture cleanup; never recursively walk a directory alias.
            Files.deleteIfExists(link);
        }
    }
    private static void check(boolean condition, String message) { PipelineFixture.require(condition, message); checks++; }
}
