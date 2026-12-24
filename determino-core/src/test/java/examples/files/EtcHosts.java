package examples.files;

import java.nio.file.Files;
import java.nio.file.Path;

/** What a library that finds names for itself asks of a Linux machine first. */
public class EtcHosts {
    public static String read() throws Exception {
        return Files.readString(Path.of("/etc/hosts")).strip();
    }
}
