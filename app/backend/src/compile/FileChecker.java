package compile;

import filesystem.FileTree;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;

public final class FileChecker {

    private FileChecker() {
    }

    /*
     * Finds the folder named folderName that is closest to searchDirectory.
     * Picking the shallowest match keeps the result stable when several exist,
     * e.g. data/Tester-Files is chosen over data/dummy/Tester-Files.
     */

    public static Path findFolder(Path searchDirectory, String folderName) throws IOException {
        if (!Files.isDirectory(searchDirectory)) {
            throw new IOException("Search directory not found: " + searchDirectory.toAbsolutePath());
        }

        var paths = FileTree.walk(searchDirectory);
        Path closest = null;
        for (Path path : paths) {
            if (Files.isDirectory(path) && path.getFileName() != null
                    && path.getFileName().toString().equalsIgnoreCase(folderName)
                    && (closest == null || path.getNameCount() < closest.getNameCount())) {
                closest = path;
            }
        }
        return closest;
    }
}
