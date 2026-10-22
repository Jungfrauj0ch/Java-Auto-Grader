package compile;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.stream.Stream;

public final class FileChecker {

    private FileChecker() {
    }

    /**
     * Finds the folder named folderName that is closest to searchDirectory.
     * Picking the shallowest match keeps the result stable when several exist,
     * e.g. data/Tester-Files is chosen over data/dummy/Tester-Files.
     */

    public static Path findFolder(Path searchDirectory, String folderName) throws IOException {
        if (!Files.isDirectory(searchDirectory)) {
            throw new IOException("Search directory not found: " + searchDirectory.toAbsolutePath());
        }

        try (Stream<Path> paths = Files.walk(searchDirectory)) {
            return paths
                    .filter(Files::isDirectory)
                    .filter(path -> path.getFileName() != null
                            && path.getFileName().toString().equalsIgnoreCase(folderName))
                    .min(Comparator.comparingInt(Path::getNameCount))
                    .orElse(null);
        }
    }
}
