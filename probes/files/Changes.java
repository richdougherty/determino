// flags: ; seconds: 200
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/** What a file's times look like, what a change of case in its name does, and what a WatchService says of a few changes, and when. */
public class Changes {
    interface Change {
        void make(Path dir) throws Exception;
    }

    public static void main(String[] args) throws Exception {
        times();
        cases();
        watch("create a", dir -> Files.writeString(dir.resolve("a"), "1"));
        watch("write to old", dir -> Files.writeString(dir.resolve("old"), "22"));
        watch("write to old and set its time back", dir -> {
            FileTime was = Files.getLastModifiedTime(dir.resolve("old"));
            Files.writeString(dir.resolve("old"), "22");
            Files.setLastModifiedTime(dir.resolve("old"), was);
        });
        watch("delete old", dir -> Files.delete(dir.resolve("old")));
        watch("create a and delete it", dir -> {
            Files.writeString(dir.resolve("a"), "1");
            Files.delete(dir.resolve("a"));
        });
        watch("delete old and create it", dir -> {
            Files.delete(dir.resolve("old"));
            Files.writeString(dir.resolve("old"), "1");
        });
        watch("rename old to new", dir -> Files.move(dir.resolve("old"), dir.resolve("new")));
        watch("rename other onto old", dir -> Files.move(dir.resolve("other"), dir.resolve("old"), StandardCopyOption.REPLACE_EXISTING));
        watch("three writes to old, 50 ms apart", dir -> {
            for (int i = 0; i < 3; i++) {
                Files.writeString(dir.resolve("old"), "3".repeat(i + 1));
                Thread.sleep(50);
            }
        });
    }

    private static void times() throws IOException {
        Path dir = Files.createTempDirectory("times");
        TreeSet<Long> steps = new TreeSet<>();
        int same = 0;
        boolean wholeMicros = true, wholeSecondsAtBirth = true;
        long before = 0;
        for (int i = 0; i < 2000; i++) {
            Path file = dir.resolve("f" + i);
            Files.createFile(file);
            BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class);
            long now = a.lastModifiedTime().to(TimeUnit.NANOSECONDS);
            wholeMicros &= now % 1000 == 0;
            wholeSecondsAtBirth &= a.creationTime().to(TimeUnit.NANOSECONDS) % 1_000_000_000 == 0;
            if (i > 0 && now == before) same++;
            if (i > 0 && now != before) steps.add(now - before);
            before = now;
        }
        System.out.println("2000 files made one after another: " + same + " have the time of the one before, the smallest step is " + steps.first()
                + " ns; whole microseconds: " + wholeMicros + "; creation time in whole seconds: " + wholeSecondsAtBirth);
        Path file = dir.resolve("f0");
        FileTime fine = FileTime.from(1_700_000_000_123_456_789L, TimeUnit.NANOSECONDS);
        Files.setLastModifiedTime(file, fine);
        System.out.println("set to ...123456789 ns, read back ..." + Files.getLastModifiedTime(file).to(TimeUnit.NANOSECONDS) % 1_000_000_000);
    }

    private static void cases() throws IOException {
        Path dir = Files.createTempDirectory("cases");
        Files.writeString(dir.resolve("abc"), "1");
        System.out.println("rename abc to Abc: " + result(() -> Files.move(dir.resolve("abc"), dir.resolve("Abc"))) + ", there is " + names(dir));
        System.out.println("  then create abc: " + result(() -> Files.createFile(dir.resolve("abc"))) + ", there is " + names(dir));
        Path other = Files.createTempDirectory("cases");
        Files.writeString(other.resolve("\u00e9"), "1");
        System.out.println("\\u00e9 is there: e\\u0301 exists " + Files.exists(other.resolve("e\u0301")) + ", is the same file "
                + (Files.exists(other.resolve("e\u0301")) && Files.isSameFile(other.resolve("\u00e9"), other.resolve("e\u0301"))));
        Files.writeString(other.resolve("stra\u00dfe"), "1");
        System.out.println("stra\\u00dfe is there: STRASSE exists " + Files.exists(other.resolve("STRASSE")));
    }

    interface Action {
        Object run() throws IOException;
    }

    private static String result(Action a) {
        try {
            a.run();
            return "done";
        } catch (IOException e) {
            return e.getClass().getSimpleName();
        }
    }

    private static List<String> names(Path dir) throws IOException {
        try (var all = Files.list(dir)) {
            return all.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static void watch(String what, Change change) throws Exception {
        Path dir = Files.createTempDirectory("watch");
        Files.writeString(dir.resolve("old"), "1");
        Files.writeString(dir.resolve("other"), "1");
        Thread.sleep(20);
        try (WatchService service = dir.getFileSystem().newWatchService()) {
            dir.register(service, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE);
            long start = System.nanoTime();
            change.make(dir);
            List<String> said = new ArrayList<>();
            WatchKey key;
            // Longer than two rounds of a service that looks every 2 seconds.
            while ((key = service.poll(5, TimeUnit.SECONDS)) != null) {
                long ms = (System.nanoTime() - start) / 1_000_000;
                for (WatchEvent<?> e : key.pollEvents()) {
                    said.add(e.kind().name().replace("ENTRY_", "").toLowerCase() + " " + e.context() + (e.count() > 1 ? " x" + e.count() : "")
                            + " (" + (ms < 100 ? "at once" : ms / 100 / 10.0 + " s") + ")");
                }
                key.reset();
            }
            System.out.println("watched, " + what + ": " + said);
        }
    }
}
