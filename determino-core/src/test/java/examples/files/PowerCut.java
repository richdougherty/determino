package examples.files;

import java.io.FileOutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import nz.rd.determino.Guest;

/** A file written and not synced before the power goes, made in several ways; then what is there of it. */
public final class PowerCut {
    private static final Path DATA = Path.of("/data"), FILE = DATA.resolve("value"), TEMP = DATA.resolve("temp");

    private PowerCut() {}

    private static void write(Path file, String text, boolean sync) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file.toFile())) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            if (sync) {
                out.getFD().sync();
            }
        }
    }

    private static FileChannel open(String text) throws Exception {
        write(FILE, text, true);
        return FileChannel.open(FILE, StandardOpenOption.WRITE);
    }

    private static void syncDirectory() throws Exception {
        try (FileChannel d = FileChannel.open(DATA, StandardOpenOption.READ)) {
            d.force(true);
        }
    }

    public static void serve(String how) throws Exception {
        make(how);
        Guest.send("harness", "written");
        Guest.receive();
    }

    private static void make(String how) throws Exception {
        Files.createDirectories(DATA);
        switch (how) {
            case "new" -> write(FILE, "new!", false);
            case "dated long ago" -> {
                Thread.sleep(40_000);
                write(FILE, "new!", false);
                Files.setLastModifiedTime(FILE, FileTime.fromMillis(0));
            }
            case "directory synced" -> {
                write(FILE, "new!", false);
                syncDirectory();
            }
            case "directory synced meanwhile" -> {
                try (FileChannel d = FileChannel.open(DATA, StandardOpenOption.READ)) {
                    Thread t = new Thread(() -> {
                        try {
                            d.force(true);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    });
                    t.start();
                    write(FILE, "new!", false);
                    t.join();
                }
            }
            case "renamed" -> {
                write(TEMP, "new!", false);
                Files.move(TEMP, FILE, StandardCopyOption.ATOMIC_MOVE);
            }
            case "renamed over" -> {
                write(FILE, "old", true);
                write(TEMP, "new!", false);
                Files.move(TEMP, FILE, StandardCopyOption.ATOMIC_MOVE);
            }
            case "renamed over, synced" -> {
                write(FILE, "old", true);
                write(TEMP, "new!", true);
                Files.move(TEMP, FILE, StandardCopyOption.ATOMIC_MOVE);
            }
            case "appended" -> {
                write(FILE, "old", true);
                Files.writeString(FILE, "new!", StandardOpenOption.APPEND);
            }
            case "deleted, then synced through what was open" -> {
                try (FileChannel c = open("old")) {
                    Files.delete(FILE);
                    c.write(java.nio.ByteBuffer.wrap("new".getBytes(StandardCharsets.UTF_8)), 0);
                    c.force(true);
                }
            }
            case "replaced, then synced through what was open" -> {
                try (FileChannel c = open("old")) {
                    write(TEMP, "new!", true);
                    Files.move(TEMP, FILE, StandardCopyOption.ATOMIC_MOVE);
                    c.write(java.nio.ByteBuffer.wrap("lost".getBytes(StandardCharsets.UTF_8)), 0);
                    c.force(true);
                }
            }
            default -> throw new IllegalArgumentException(how);
        }
    }

    /** What is at the two names. */
    public static void look() throws Exception {
        Guest.send("harness", left());
    }

    private static String left() throws Exception {
        return there(FILE) + (Files.exists(TEMP) ? ", temp " + there(TEMP) : "");
    }

    private static String there(Path file) throws Exception {
        return Files.exists(file) ? "[" + Files.readString(file) + "]" : "none";
    }

    /** The same in one program, through {@code Guest.powerOff}. */
    public static String guest(String how) throws Exception {
        Thread t = new Thread(() -> {
            Guest.setHost("box");
            try {
                make(how);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        t.start();
        t.join();
        Guest.powerOff("box", "/data");
        return left();
    }
}
