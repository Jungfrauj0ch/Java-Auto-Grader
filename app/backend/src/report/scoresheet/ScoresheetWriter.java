package report.scoresheet;

import csv.CsvCodec;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/** Publishes a completed CSV without writing through template or saved-run paths. */
final class ScoresheetWriter {
    private ScoresheetWriter() { }

    // AI-assisted with Codex: validate first, stage beside the destination, then publish the complete file.
    static void write(ExportPreview preview, Path destination, List<Path> protectedDirectories,
            boolean replaceExisting) throws IOException {
        if (!preview.canExport()) {
            throw new IOException("Scoresheet export has blocking conflicts: " + String.join("; ", preview.conflicts()));
        }
        Path target = destination.toAbsolutePath().normalize();
        validateDestination(preview, target, protectedDirectories, replaceExisting);
        Path parent = target.getParent();
        if (parent == null) { throw new IOException("Choose a CSV file destination"); }
        Files.createDirectories(parent);
        // Recheck after creating parents, including any symbolic links along the path.
        validateDestination(preview, target, protectedDirectories, replaceExisting);
        Path temporary = Files.createTempFile(parent, ".scoresheet-", ".tmp");
        try {
            try (BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                writer.write(CsvCodec.row(ScoresheetTemplate.HEADER)); writer.write("\r\n");
                for (List<String> row : preview.rows()) {
                    writer.write(CsvCodec.row(row)); writer.write("\r\n");
                }
            }
            validateDestination(preview, target, protectedDirectories, replaceExisting);
            if (replaceExisting) {
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    throw new IOException("This destination does not support safe replacement; choose a new filename", e);
                }
            } else {
                // No REPLACE_EXISTING: a file created after the preview must not be overwritten.
                Files.move(temporary, target);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void validateDestination(ExportPreview preview, Path target, List<Path> protectedDirectories,
            boolean replaceExisting) throws IOException {
        Path resolved = canonical(target);
        if (resolved.equals(canonical(preview.source()))
                || (Files.exists(target) && Files.exists(preview.source()) && Files.isSameFile(target, preview.source()))) {
            throw new IOException("The destination must not overwrite the scoresheet template");
        }
        for (Path directory : protectedDirectories) {
            if (resolved.startsWith(canonical(directory))) {
                throw new IOException("The destination must be outside saved-run storage: " + directory);
            }
        }
        if (Files.isSymbolicLink(target) || Files.isDirectory(target)) {
            throw new IOException("Choose a regular CSV file destination: " + target);
        }
        if (Files.exists(target) && !replaceExisting) {
            throw new IOException("Destination already exists; choose a new filename or explicitly replace it: " + target);
        }
    }

    /** Resolve existing ancestors so a missing child below a directory link is still protected. */
    private static Path canonical(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        Path ancestor = absolute;
        while (!Files.exists(ancestor)) {
            if (Files.isSymbolicLink(ancestor)) { return ancestor.toRealPath(); }
            ancestor = ancestor.getParent();
            if (ancestor == null) { throw new IOException("Cannot resolve destination: " + path); }
        }
        return ancestor.toRealPath().resolve(ancestor.relativize(absolute)).normalize();
    }
}
