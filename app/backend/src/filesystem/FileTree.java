package filesystem;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;

/** Shared operations for safely removing filesystem trees. */
public final class FileTree {
    private FileTree() {
    }

    /**
     * Deletes a file, directory, or symbolic link and all entries below a
     * directory.
     */
    public static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }

        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
