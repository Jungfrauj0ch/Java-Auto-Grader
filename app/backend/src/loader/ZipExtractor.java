
package loader;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class ZipExtractor {

    /**
     * Extracts every entry except macOS metadata.
     *
     * @throws java.util.zip.ZipException if the archive is corrupt or not a zip
     */
    public void extract(Path archive, Path targetDir)
            throws IOException {

        Files.createDirectories(targetDir);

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

                Path target = targetDir.toAbsolutePath()
                        .normalize()
                        .resolve(name)
                        .normalize();

                if (!target.startsWith(
                        targetDir.toAbsolutePath().normalize())) {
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