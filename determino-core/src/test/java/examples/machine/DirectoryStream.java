package examples.machine;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** {@code Files.newInputStream} on a directory opens, as on a JVM, and reading it fails. */
public class DirectoryStream {
    public static void main(String[] args) throws Exception {
        Files.createDirectories(Path.of("/work/dir"));
        try (InputStream in = Files.newInputStream(Path.of("/work/dir"))) {
            System.out.println("read " + in.read());
        } catch (Exception e) {
            System.out.println(e);
        }
        try (InputStream in = Files.newInputStream(Path.of("/work/dir/file"))) {
            System.out.println("read " + in.read());
        } catch (Exception e) {
            System.out.println(e);
        }
    }
}
