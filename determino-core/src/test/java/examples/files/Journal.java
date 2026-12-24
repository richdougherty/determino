package examples.files;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import nz.rd.determino.Guest;

/**
 * A node that keeps a value in a file through java.io and java.nio.file: on "set v" it replaces the file and
 * acknowledges; on start it reads back what it had. Modes: "sync" fsyncs before the ack; "nosync" doesn't; "rename"
 * writes a temporary file, fsyncs it and renames it into place; "rename-nosync" renames without the fsync.
 */
public final class Journal {
    private Journal() {}

    public static void serve(String mode) throws IOException {
        File dir = new File("/data");
        dir.mkdirs();
        Path value = Path.of("/data/value");
        String recovered = Files.exists(value) ? Files.readString(value) : "(none)";
        Guest.send("harness", "recovered " + recovered + " " + String.join(",", dir.list()));
        while (true) {
            String m = Guest.receive();
            if (!m.startsWith("set ")) {
                continue;
            }
            byte[] v = m.substring(4).getBytes(StandardCharsets.UTF_8);
            if (mode.startsWith("rename")) {
                File tmp = new File("/data/value.tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(v);
                    if (mode.equals("rename")) {
                        out.getFD().sync();
                    }
                }
                Files.move(tmp.toPath(), value, StandardCopyOption.ATOMIC_MOVE);
            } else {
                try (FileOutputStream out = new FileOutputStream("/data/value")) {
                    out.write(v);
                    if (mode.equals("sync")) {
                        out.getFD().sync();
                    }
                }
            }
            Guest.send("harness", "ok");
        }
    }
}
