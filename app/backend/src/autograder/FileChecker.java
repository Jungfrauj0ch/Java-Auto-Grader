package autograder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

public class FileChecker {

    public static Path findTesterFolder(Path directory) {

        if (!Files.exists(directory)
                || !Files.isDirectory(directory)) {

            System.out.println("Invalid directory path.");
            return null;
        }

        try (Stream<Path> paths = Files.walk(directory)) {

            return paths
                    .filter(Files::isDirectory)
                    .filter(path -> path.getFileName()
                            .toString()
                            .equalsIgnoreCase("Tester-Files"))
                    .findFirst()
                    .orElse(null);

        } catch (Exception e) {

            System.out.println("Unable to search for Tester-Files.");
            return null;
        }
    }
}