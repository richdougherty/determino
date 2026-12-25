package examples.files;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A plain field stored before a change to the disk, and read after another thread has seen that change: "true 0" is the
 * old value, which no HotSpot shows. Both calls are native ones, and the kernel locks what they change.
 */
public class FileSignals {
    static final Path FILE = Path.of("/tmp/signal");
    static final Path OTHER = Path.of("/tmp/other");

    private interface Change {
        void make() throws Exception;
    }

    private interface Look {
        boolean seen() throws Exception;
    }

    private static class Shared {
        int data;
    }

    private static class Flagged {
        int data;
        int ready;
    }

    public static String created() throws Exception {
        return signal(() -> Files.createFile(FILE), () -> Files.exists(FILE));
    }

    public static String moved() throws Exception {
        Files.writeString(OTHER, "1");
        return signal(() -> Files.move(OTHER, FILE), () -> Files.exists(FILE));
    }

    public static String deleted() throws Exception {
        Files.writeString(FILE, "1");
        return signal(() -> Files.delete(FILE), () -> !Files.exists(FILE));
    }

    public static String openedByAStream() throws Exception {
        return signal(() -> new FileOutputStream(FILE.toFile()).close(), () -> new File(FILE.toString()).exists());
    }

    public static String grown() throws Exception {
        Files.writeString(FILE, "");
        return signal(() -> Files.writeString(FILE, "1", StandardOpenOption.WRITE), () -> Files.size(FILE) == 1);
    }

    public static String written() throws Exception {
        Files.writeString(FILE, "0");
        return signal(
                () -> Files.writeString(FILE, "1", StandardOpenOption.WRITE),
                () -> Files.readString(FILE).equals("1"));
    }

    /** The signal is a plain field; beside it one thread makes a file, and the other looks for another, which isn't there. */
    public static String filesOfTheirOwn() throws Exception {
        Flagged f = new Flagged();
        int[] read = new int[2];
        Thread writer = new Thread(() -> {
            f.data = 1;
            FILE.toFile().mkdir();
            f.ready = 1;
        });
        Thread reader = new Thread(() -> {
            read[0] = f.ready;
            Files.exists(OTHER);
            read[1] = f.data;
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return read[0] + " " + read[1];
    }

    private static String signal(Change change, Look look) throws Exception {
        Shared s = new Shared();
        String[] result = {"nothing"};
        Thread writer = new Thread(() -> {
            try {
                s.data = 1;
                change.make();
            } catch (Exception e) {
                result[0] = "writer: " + e;
            }
        });
        Thread reader = new Thread(() -> {
            try {
                boolean seen = look.seen();
                result[0] = seen + " " + s.data;
            } catch (Exception e) {
                result[0] = "reader: " + e;
            }
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return result[0];
    }
}
