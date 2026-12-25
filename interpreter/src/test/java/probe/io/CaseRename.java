package probe.io;

import java.io.File;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * A file "Abc": can "abc" be created beside it, and what does Files.move(Abc, abc) leave? On a file system that
 * tells the two apart, two files and then one; on macOS the create is refused and the move returns and changes
 * nothing (mac-windows.md section 1, "Case").
 */
public class CaseRename {
    public static Object run() throws Exception {
        Files.write(Path.of("Abc"), "1".getBytes());
        String s;
        try {
            Files.createFile(Path.of("abc"));
            s = "abc created";
            Files.delete(Path.of("abc"));
        } catch (FileAlreadyExistsException e) {
            s = "abc: FileAlreadyExistsException";
        }
        Files.move(Path.of("Abc"), Path.of("abc"));
        return s + ", after the move: " + Arrays.toString(new File(".").list());
    }
}
