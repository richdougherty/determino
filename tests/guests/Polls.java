import static java.nio.file.StandardWatchEventKinds.*;

import java.nio.file.*;

/** A WatchService that is told of one thing at a time, and how long that took. */
public class Polls {
    public static void main(String[] args) throws Exception {
        Path d = Files.createDirectories(Path.of(args.length > 0 ? args[0] : "/polled"));
        try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
            d.register(watcher, ENTRY_CREATE, ENTRY_DELETE);
            for (int i = 0; i < 2; i++) {
                long begin = System.nanoTime();
                if (i == 0) {
                    Files.createFile(d.resolve("a"));
                } else {
                    Files.delete(d.resolve("a"));
                }
                WatchKey k = watcher.take();
                k.pollEvents().forEach(e -> System.out.println(e.kind() + " " + e.context()));
                System.out.println("seconds: " + (System.nanoTime() - begin) / 1_000_000_000);
                k.reset();
            }
        }
    }
}
