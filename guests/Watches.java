import static java.nio.file.StandardWatchEventKinds.*;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** What a WatchService tells of a directory: names that come and go, files that change, and its own end. */
public class Watches {
    static WatchService watcher;

    interface Does {
        void run() throws Exception;
    }

    /** What is told of this. The last thing that it does makes a file whose event marks the end. */
    static void told(String what, Path directory, Does does) throws Exception {
        does.run();
        Path end = directory.resolve("end");
        Files.createFile(end);
        List<String> all = new ArrayList<>();
        for (boolean ended = false; !ended; ) {
            WatchKey key = watcher.take();
            for (WatchEvent<?> e : key.pollEvents()) {
                if (String.valueOf(e.context()).equals("end")) {
                    ended |= e.kind() == ENTRY_CREATE;
                } else {
                    all.add(key.watchable().toString().replaceAll(".*/", "") + "/" + e.context() + " "
                            + e.kind().name().substring(6).toLowerCase());
                }
            }
            key.reset();
        }
        Files.delete(end);
        // Events of the same kind that are told at once are counted, which depends on how soon they are asked for.
        List<String> once = new ArrayList<>();
        all.forEach(e -> {
            if (once.isEmpty() || !once.get(once.size() - 1).equals(e)) {
                once.add(e);
            }
        });
        System.out.println(what + ": " + once);
    }

    public static void main(String[] args) throws Exception {
        Path top = Path.of(args.length > 0 ? args[0] : "/watched");
        Path d = Files.createDirectories(top.resolve("d"));
        Path other = Files.createDirectories(top.resolve("other"));
        watcher = FileSystems.getDefault().newWatchService();
        System.out.println("nothing yet: " + watcher.poll() + " " + watcher.poll(10, TimeUnit.MILLISECONDS));
        WatchKey key = d.register(watcher, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY);
        System.out.println("the same key: " + (key == d.register(watcher, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY)));

        Path a = d.resolve("a"), b = d.resolve("b");
        told("a new file", d, () -> Files.writeString(a, "one"));
        told("written over", d, () -> Files.writeString(a, "two"));
        told("added to", d, () -> Files.writeString(a, "three", StandardOpenOption.APPEND));
        told("its time set", d, () -> Files.setLastModifiedTime(a, FileTime.fromMillis(1000)));
        told("cut", d, () -> {
            try (FileChannel c = FileChannel.open(a, StandardOpenOption.WRITE)) {
                c.truncate(1);
            }
        });
        told("read", d, () -> Files.readString(a));
        told("renamed", d, () -> Files.move(a, b));
        told("written to by its old name", d, () -> {
            try (RandomAccessFile f = new RandomAccessFile(b.toFile(), "rw")) {
                Files.move(b, a);
                f.write(1);
            }
        });
        told("another name", d, () -> Files.createLink(b, a));
        told("one of two names gone", d, () -> Files.delete(a));
        told("a directory", d, () -> Files.createDirectory(d.resolve("sub")));
        told("a file in that", d, () -> Files.writeString(d.resolve("sub/in"), "x"));
        told("a link", d, () -> Files.createSymbolicLink(d.resolve("link"), Path.of("b")));
        told("written to through it", d, () -> Files.writeString(d.resolve("link"), "x"));
        told("moved away", d, () -> Files.move(b, other.resolve("b")));
        told("moved here", d, () -> Files.move(other.resolve("b"), b));
        told("put in place of another", d, () -> {
            Files.writeString(other.resolve("c"), "x");
            Files.move(other.resolve("c"), b, StandardCopyOption.ATOMIC_MOVE);
        });
        told("a longer name", d, () -> Files.createFile(d.resolve("0123456789abcdef")));

        d.register(watcher, ENTRY_DELETE);
        System.out.println("fewer kinds: " + key.isValid());
        Files.createFile(d.resolve("unheard"));
        Files.delete(d.resolve("unheard"));
        WatchKey k = null;
        for (boolean ended = false; !ended; ) {
            k = watcher.take();
            for (WatchEvent<?> e : k.pollEvents()) {
                ended |= e.context().toString().equals("unheard");
                if (ended) {
                    System.out.println(e.kind() + " " + e.context() + " " + e.count());
                }
            }
            if (!ended) {
                k.reset();
            }
        }
        System.out.println("nobody reset it: " + watcher.poll(10, TimeUnit.MILLISECONDS) + ", " + k.reset());

        WatchKey of = other.register(watcher, ENTRY_CREATE);
        Files.delete(other);
        System.out.println("its directory is gone: " + (watcher.take() == of) + " " + of.pollEvents() + " " + of.reset()
                + " " + of.isValid());
        key.cancel();
        System.out.println("called off: " + key.isValid());
        try {
            d.resolve("b").register(watcher, ENTRY_CREATE);
        } catch (IOException e) {
            System.out.println("a file: " + e.getClass().getName());
        }
        try {
            top.resolve("none").register(watcher, ENTRY_CREATE);
        } catch (IOException e) {
            System.out.println("nothing there: " + e.getClass().getName());
        }

        Thread waits = new Thread(() -> {
            try {
                watcher.take();
            } catch (Exception e) {
                System.out.println("who waits is told: " + e.getClass().getName());
            }
        });
        waits.start();
        watcher.close();
        waits.join();
        try {
            watcher.poll();
        } catch (ClosedWatchServiceException e) {
            System.out.println("closed");
        }
    }
}
