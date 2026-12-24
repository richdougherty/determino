package examples.files;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** A file's time beside the clock's, as a cache asks for an entry's age. */
public final class FileTimes {
    private FileTimes() {}

    /** Whether {@code millis} is now, give or take what a file system rounds to. */
    private static boolean now(long millis) {
        long age = System.currentTimeMillis() - millis;
        return -1_000 <= age && age < 2_000;
    }

    public static String ages() throws Exception {
        Path dir = Files.createTempDirectory("times");
        Path path = dir.resolve("f");
        File file = path.toFile();
        Files.writeString(path, "a");
        String made = now(file.lastModified()) + " " + now(Files.getLastModifiedTime(path).toMillis());
        Thread.sleep(3_000);
        boolean stillNow = now(file.lastModified());
        Files.writeString(path, "b");
        boolean again = now(Files.readAttributes(path, BasicFileAttributes.class).lastModifiedTime().toMillis());
        boolean set = file.setLastModified(5_000) && file.lastModified() == 5_000;
        return made + " " + stillNow + " " + again + " " + set + " " + (dir.toFile().lastModified() > 0) + " "
                + new File(dir.toFile(), "none").lastModified();
    }
}
