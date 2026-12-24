package examples.files;

import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.Map;

/** A zip that the JDK is asked to make as it opens it as a file system. */
public final class NewZip {
    private NewZip() {}

    public static String in(String directory) throws Exception {
        try (FileSystem made = FileSystems.newFileSystem(Path.of(directory, "new.zip"), Map.of("create", "true"))) {
            return "made " + made.isOpen();
        }
    }
}
