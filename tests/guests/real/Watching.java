import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static java.nio.file.StandardWatchEventKinds.*;

/** A directory that this program and another one change. */
public class Watching {
    static WatchService service;

    /** What is told of each name, until all of these were. */
    static void told(String title, String... these) throws Exception {
        Map<String, Set<String>> all = new TreeMap<>();
        Set<String> left = new HashSet<>(List.of(these));
        while (!left.isEmpty()) {
            WatchKey key = service.poll(20, TimeUnit.SECONDS);
            if (key == null) {
                System.out.println("nothing more, without " + left);
                break;
            }
            for (WatchEvent<?> e : key.pollEvents()) {
                String of = key.watchable() instanceof Path d ? d.getFileName() + "/" + e.context() : "" + e.context();
                all.computeIfAbsent(of, k -> new TreeSet<>()).add(e.kind().name());
                left.remove(of + " " + e.kind());
            }
            System.out.print(key.reset() ? "" : key.watchable() instanceof Path d ? d.getFileName() + " is gone\n" : "");
        }
        System.out.println(title + ": " + all);
    }

    public static void main(String[] args) throws Exception {
        Path at = Files.createTempDirectory("watching");
        Path one = Files.createDirectory(at.resolve("one"));
        Path two = Files.createDirectory(at.resolve("two"));
        Files.writeString(one.resolve("old"), "old");
        service = at.getFileSystem().newWatchService();
        WatchKey first = one.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY);
        two.register(service, ENTRY_DELETE, ENTRY_CREATE);
        System.out.println(first == one.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY));

        Files.createDirectory(one.resolve("folder"));
        told("made", "one/folder ENTRY_CREATE");
        // One write, so one event: a second one could come as late as the next lines.
        Files.writeString(one.resolve("old"), " and more", StandardOpenOption.APPEND);
        told("written", "one/old ENTRY_MODIFY");
        Files.move(one.resolve("old"), two.resolve("new"));
        told("moved", "one/old ENTRY_DELETE", "two/new ENTRY_CREATE");
        new ProcessBuilder("sh", "-c", "mkdir " + one + "/theirs; rm " + two + "/new").start().waitFor();
        told("another's", "one/theirs ENTRY_CREATE", "two/new ENTRY_DELETE");
        try {
            one.resolve("absent").register(service, ENTRY_CREATE);
        } catch (IOException e) {
            System.out.println(e.getClass().getSimpleName());
        }
        first.cancel();
        Files.createDirectory(one.resolve("unseen"));
        Files.createDirectory(two.resolve("seen"));
        told("after a cancel", "two/seen ENTRY_CREATE");
        System.out.println(first.isValid());
        service.close();
        try {
            service.poll();
        } catch (ClosedWatchServiceException e) {
            System.out.println("closed");
        }
        try (var all = Files.walk(at)) {
            all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }
}
