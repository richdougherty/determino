package examples.files;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Files.write / Files.writeString, read back. */
public class WriteHelpers {
    public static String run() throws Exception {
        Path p = Path.of("/tmp/w.txt");
        Files.writeString(p, "héllo");
        Files.writeString(p, " wörld", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        Files.write(p, "!".getBytes(StandardCharsets.US_ASCII), StandardOpenOption.APPEND);
        String a = Files.readString(p);
        Files.write(p, new byte[] {'x'});
        return a + " | " + Files.readString(p) + " | " + Files.size(p);
    }
}
