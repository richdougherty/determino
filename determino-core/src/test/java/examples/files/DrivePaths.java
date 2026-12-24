package examples.files;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;

/** Paths of a Windows machine's: a drive, which nothing of the class path is on, and backslashes. */
public class DrivePaths {
    /** Where there is no such directory, as on a run's disk. */
    public static String write() throws Exception {
        try {
            Files.writeString(Path.of("Q:\\left.txt"), "left");
            return "written";
        } catch (NoSuchFileException e) {
            return "no such file " + e.getMessage();
        }
    }

    /** The same file by its Windows path and by its URL's. */
    public static String sameFile() throws Exception {
        Path p = Path.of("Q:\\dir\\a.txt");
        Files.createDirectories(Path.of("/Q:/dir"));
        Files.writeString(p, "a");
        Files.writeString(Path.of("/Q:/dir/a.txt"), "b", java.nio.file.StandardOpenOption.APPEND);
        return Files.readString(p) + " " + new File("Q:\\dir\\a.txt").length() + " " + List.of(new File("/Q:").list());
    }

    /** A native library that isn't there. */
    public static String libraries() {
        try {
            System.load("/opt/none/libnone.so");
            return "loaded";
        } catch (UnsatisfiedLinkError e) {
            return e.getMessage();
        }
    }

    public static String javac() throws Exception {
        return examples.env.Natives.javacInMemory();
    }
}
