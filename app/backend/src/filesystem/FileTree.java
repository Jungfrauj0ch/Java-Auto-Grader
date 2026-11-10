package filesystem;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;

/* Shared operations for listing, resolving and safely removing filesystem trees. */
public final class FileTree {
    /* Orders paths by depth, then by their text for a stable tie-break. */
    public static final Comparator<Path> SHALLOWEST_FIRST = new Comparator<Path>() {
        @Override
        public int compare(Path first, Path second) {
            int depth = Integer.compare(first.getNameCount(), second.getNameCount());
            if (depth != 0) {
                return depth;
            }
            return first.toString().compareTo(second.toString());
        }
    };

    private FileTree() {
    }

    /** Prints the real folder spelling for the launchers; Javelit requires exact path casing. */
    public static void main(String[] args) throws IOException {
        System.out.println(Path.of(args.length > 0 ? args[0] : "").toRealPath());
    }

    /* All paths in traversal order, without following symbolic links. */
    public static List<Path> walk(Path root) throws IOException {
        List<Path> paths = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                paths.add(directory);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                paths.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        return paths;
    }

    /* Immediate children in directory iteration order. */
    public static List<Path> list(Path directory) throws IOException {
        List<Path> paths = new ArrayList<>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                paths.add(child);
            }
        }
        return paths;
    }

    /*
     * Deletes a file, directory, or symbolic link and all entries below a
     * directory.
     */
    public static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }

        List<Path> paths = walk(root);
        paths.sort(Comparator.reverseOrder());
        for (Path path : paths) {
            Files.deleteIfExists(path);
        }
    }
}
