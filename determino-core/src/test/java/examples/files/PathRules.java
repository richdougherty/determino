package examples.files;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;

/** Paths with one answer, a JVM's on Linux, which {@code PathRulesTest} asks for. */
public class PathRules {
    static Path d;

    static String t(Callable<Object> b) {
        String s;
        try {
            s = String.valueOf(b.call());
        } catch (Exception e) {
            s = e.getClass().getSimpleName() + ":" + e.getMessage();
        }
        return s.replace(d.toString(), "D") + ";";
    }

    static void dir() throws IOException {
        d = Files.createTempDirectory("x");
    }

    /** A path that goes on through a file: "Not a directory", not a missing file. */
    public static String throughAFile() throws Exception {
        dir();
        Path f = Files.writeString(d.resolve("f"), "1"), x = f.resolve("x"), y = x.resolve("y");
        return t(() -> Files.readString(x))
                + t(() -> Files.newInputStream(x))
                + t(() -> Files.newOutputStream(x))
                + t(() -> Files.createDirectory(x))
                + t(() -> Files.createFile(x))
                + t(() -> Files.size(x))
                + t(() -> Files.getLastModifiedTime(x))
                + t(() -> Files.list(x))
                + t(() -> Files.exists(x))
                + t(() -> Files.copy(x, y))
                + t(() -> Files.copy(f, x))
                + t(() -> Files.move(f, y))
                + t(() -> Files.move(f, d.resolve("no/x")))
                + t(() -> new FileInputStream(x.toFile()))
                + t(() -> new FileOutputStream(x.toFile()))
                + t(() -> new RandomAccessFile(x.toFile(), "rw"))
                + t(() -> x.toFile().createNewFile())
                + x.toFile().mkdirs()
                + x.toFile().exists()
                + t(() -> Files.newByteChannel(x));
    }

    /** A path's URI has an empty authority, {@code file:///a}; a File's has none, {@code file:/a}. */
    public static String uris() {
        StringBuilder s = new StringBuilder("/");
        for (char c = 32; c < 127; c++) {
            s.append(c);
        }
        return Path.of(s.toString()).toUri() + " " + new File(s.toString()).toURI()
                + Path.of(URI.create("file:///a%20b")) + Path.of("/").toUri();
    }
}
