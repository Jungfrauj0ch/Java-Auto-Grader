
package loader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class ZipExtractor {

    public void extract(Path archive, Path targetDir)
            throws IOException {

        Files.createDirectories(targetDir);

        try (InputStream input = Files.newInputStream(archive);
                ZipInputStream zip = new ZipInputStream(input)) {

            ZipEntry entry;

            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();

                if (name.startsWith("__MACOSX/")
                        || name.equals("__MACOSX")
                        || name.endsWith(".DS_Store")) {
                    zip.closeEntry();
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
                    Files.copy(zip, target,
                            StandardCopyOption.REPLACE_EXISTING);
                }

                zip.closeEntry();
            }
        }
    }
}