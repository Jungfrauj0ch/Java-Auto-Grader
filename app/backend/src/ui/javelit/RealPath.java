package ui.javelit;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Prints the real spelling of a folder (the current one by default) for run.bat / run.sh.
 *
 * <p>Javelit 0.86 names the compiled app by comparing the working folder with the compiler's
 * output paths letter by letter. A working folder spelled differently from the disk, such as
 * {@code c:\} instead of {@code C:\} in some terminals, makes it fail with
 * "NoClassDefFoundError ... (wrong name: App)" and every page shows "This app seems empty!".
 * The launchers therefore start Javelit from the spelling printed here.
 */
public final class RealPath {

    private RealPath() {
    }

    public static void main(String[] args) throws IOException {
        System.out.println(Path.of(args.length > 0 ? args[0] : "").toRealPath());
    }
}
