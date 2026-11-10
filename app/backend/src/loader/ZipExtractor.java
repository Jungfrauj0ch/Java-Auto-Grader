
package loader;

import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;

/** Extracts submission archives while rejecting paths outside the destination. */
public class ZipExtractor {

    /*
     * Extracts every entry except macOS metadata.
     *
     * java.util.zip.ZipException: if the archive is corrupt or not a zip
     */
    public void extract(Path archive, Path targetDir)
            throws IOException {

        Files.createDirectories(targetDir);
        Path root = targetDir.toAbsolutePath().normalize();

        // ZipFile, not ZipInputStream: the stream reads a corrupt file as an empty zip
        try (ZipFile zip = new ZipFile(archive.toFile())) {

            Enumeration<? extends ZipEntry> entries = zip.entries();

            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();

                if (name.startsWith("__MACOSX/")
                        || name.equals("__MACOSX")
                        || name.endsWith(".DS_Store")) {
                    continue;
                }

                Path target = root.resolve(name).normalize();

                if (!target.startsWith(root)) {
                    throw new IOException("Invalid ZIP path: " + name);
                }

                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    try (InputStream in = zip.getInputStream(entry)) {
                        Files.copy(in, target,
                                StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
    }
}
