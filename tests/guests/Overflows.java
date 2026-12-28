import static java.nio.file.StandardWatchEventKinds.*;

import java.nio.file.*;

/** So many files are made in a directory that whoever watches it, but doesn't get to run, can't be told of all. */
public class Overflows {
    static void take(WatchService watcher, String before) throws Exception {
        WatchKey key = watcher.take();
        for (WatchEvent<?> e : key.pollEvents()) {
            System.out.println(before + e.kind() + " " + e.context() + " " + e.count());
        }
        key.reset();
    }

    public static void main(String[] args) throws Exception {
        Path d = Files.createDirectories(Path.of(args[0]));
        WatchService watcher = FileSystems.getDefault().newWatchService();
        d.register(watcher, ENTRY_CREATE);
        for (int i = 0; i < 600; i++) {
            Files.createFile(d.resolve("a-file-with-a-longer-name-" + i));
        }
        take(watcher, "");
        Files.createFile(d.resolve("last"));
        take(watcher, "and then ");
        Thread waits = new Thread(() -> {
            try {
                watcher.take();
            } catch (Exception e) {
                System.out.println("who waits is told: " + e.getClass().getSimpleName());
            }
        });
        waits.start();
        while (waits.getState() == Thread.State.RUNNABLE || waits.getState() == Thread.State.NEW) {
            Thread.sleep(1);
        }
        watcher.close();
        waits.join();
    }
}
