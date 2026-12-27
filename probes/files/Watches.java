// flags: ; seconds: 600
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static java.nio.file.StandardOpenOption.*;
import static java.nio.file.StandardWatchEventKinds.*;

/** Which events a WatchService gives for each thing that is done in a directory, in which order and with which counts. */
public class Watches {
    interface Deed { void on(Path d) throws Exception; }

    static final WatchEvent.Kind<?>[] ALL = {ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE};
    static final Deed NOTHING = d -> { };
    /** Longer where the JDK looks at the directory every two seconds, or whatever `poll` says there. */
    static final long QUIET = System.getProperty("os.name").startsWith("Mac") ? 11_000 : 1_000;
    static final Path TOP = make();
    static int made;

    static Path make() {
        try {
            return Files.createTempDirectory("watches").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(System.getProperty("os.name") + " " + System.getProperty("os.version") + ", " + System.getProperty("java.vm.version") + ", " + Files.getFileStore(TOP).type());
        Deed f = d -> Files.write(d.resolve("f"), new byte[10]);
        Deed both = d -> { f.on(d); Files.write(d.resolve("g"), new byte[20]); };
        Deed inside = d -> { Files.createDirectory(d.resolve("sub")); Files.write(d.resolve("sub").resolve("in"), new byte[1]); };
        sees("create an empty file", NOTHING, d -> Files.createFile(d.resolve("f")));
        sees("create and write", NOTHING, f);
        sees("create, write twice, close", NOTHING, d -> {
            try (var out = Files.newOutputStream(d.resolve("f"))) {
                out.write(new byte[10]);
                out.write(new byte[10]);
            }
        });
        sees("append", f, d -> Files.write(d.resolve("f"), new byte[5], APPEND));
        sees("write over, the same size", f, d -> Files.write(d.resolve("f"), new byte[10], WRITE));
        sees("truncate and write", f, f);
        sees("rename", f, d -> Files.move(d.resolve("f"), d.resolve("g")));
        sees("replace by a rename", both, d -> Files.move(d.resolve("f"), d.resolve("g"), StandardCopyOption.REPLACE_EXISTING));
        sees("replace by an atomic move", both, d -> Files.move(d.resolve("f"), d.resolve("g"), StandardCopyOption.ATOMIC_MOVE));
        sees("move out", f, d -> Files.move(d.resolve("f"), TOP.resolve("out" + made)));
        sees("move in", d -> Files.write(TOP.resolve("in" + made), new byte[3]), d -> Files.move(TOP.resolve("in" + made), d.resolve("f")));
        sees("delete", f, d -> Files.delete(d.resolve("f")));
        sees("set the time", f, d -> Files.setLastModifiedTime(d.resolve("f"), FileTime.fromMillis(1_000_000_000_000L)));
        sees("read", f, d -> Files.readAllBytes(d.resolve("f")));
        sees("create and delete", NOTHING, d -> { f.on(d); Files.delete(d.resolve("f")); });
        sees("create a directory", NOTHING, d -> Files.createDirectory(d.resolve("sub")));
        sees("create a file in a directory below", d -> Files.createDirectory(d.resolve("sub")), d -> Files.write(d.resolve("sub").resolve("in"), new byte[1]));
        sees("delete a file in a directory below", inside, d -> Files.delete(d.resolve("sub").resolve("in")));
        sees("three appends", f, d -> { for (int i = 0; i < 3; i++) Files.write(d.resolve("f"), new byte[5], APPEND); });
        sees("append and force, open throughout", f, d -> {
            try (FileChannel c = FileChannel.open(d.resolve("f"), WRITE, APPEND)) {
                c.write(java.nio.ByteBuffer.allocate(5));
                c.force(true);
                Thread.sleep(QUIET / 4);
                c.write(java.nio.ByteBuffer.allocate(5));
            }
        });
        sees("another case of the name", f, d -> Files.move(d.resolve("f"), d.resolve("F")));
        only("only deletions: create, rename, delete", new WatchEvent.Kind<?>[] {ENTRY_DELETE}, d -> { f.on(d); Files.move(d.resolve("f"), d.resolve("g")); Files.delete(d.resolve("g")); });
        only("only creations: create, rename, delete", new WatchEvent.Kind<?>[] {ENTRY_CREATE}, d -> { f.on(d); Files.move(d.resolve("f"), d.resolve("g")); Files.delete(d.resolve("g")); });
        many();
        gone();
        closed();
        keys();
    }

    static void sees(String what, Deed before, Deed deed) throws Exception {
        Path d = Files.createDirectory(TOP.resolve("d" + ++made));
        before.on(d);
        try (WatchService w = d.getFileSystem().newWatchService()) {
            d.register(w, ALL);
            Thread.sleep(300);
            tells(what, w, d, deed);
        }
    }

    static void only(String what, WatchEvent.Kind<?>[] kinds, Deed deed) throws Exception {
        Path d = Files.createDirectory(TOP.resolve("d" + ++made));
        try (WatchService w = d.getFileSystem().newWatchService()) {
            d.register(w, kinds);
            Thread.sleep(300);
            tells(what, w, d, deed);
        }
    }

    static void tells(String what, WatchService w, Path d, Deed deed) throws Exception {
        String failed = "";
        try {
            deed.on(d);
        } catch (Exception e) {
            failed = " (" + e.toString().replace(TOP.toString(), "<dir>") + ")";
        }
        System.out.println(what + failed + ": " + events(w));
    }

    /** All that comes until nothing does for a while; a bar between two keys. */
    static String events(WatchService w) throws Exception {
        List<String> keys = new ArrayList<>();
        for (WatchKey k; (k = w.poll(QUIET, TimeUnit.MILLISECONDS)) != null; ) {
            List<String> events = new ArrayList<>();
            for (WatchEvent<?> e : k.pollEvents()) {
                events.add(e.kind() + " " + e.context() + (e.count() == 1 ? "" : " x" + e.count()));
            }
            boolean on = k.reset();
            keys.add(String.join(", ", events) + (on ? "" : " (no longer valid)"));
            if (!on) {
                break;
            }
        }
        return keys.isEmpty() ? "nothing" : String.join(" | ", keys);
    }

    /** More than a key or the system's buffer keeps, while nobody asks. */
    static void many() throws Exception {
        for (int n : new int[] {100, 600, 5000}) {
            Path d = Files.createDirectory(TOP.resolve("d" + ++made));
            try (WatchService w = d.getFileSystem().newWatchService()) {
                d.register(w, ENTRY_CREATE);
                Thread.sleep(300);
                for (int i = 0; i < n; i++) {
                    Files.createFile(d.resolve("a-file-with-a-long-name-" + i));
                }
                Thread.sleep(QUIET);
                int events = 0, overflows = 0, keys = 0, counts = 0;
                for (WatchKey k; (k = w.poll(QUIET, TimeUnit.MILLISECONDS)) != null; k.reset()) {
                    keys++;
                    for (WatchEvent<?> e : k.pollEvents()) {
                        if (e.kind() == OVERFLOW) {
                            overflows++;
                            counts += e.count();
                        } else {
                            events++;
                        }
                    }
                }
                System.out.println(n + " files, asked afterwards: " + events + " events and " + overflows + " overflows (counts " + counts + ") in " + keys + " keys");
            }
        }
    }

    static void gone() throws Exception {
        sees("the directory itself is deleted", NOTHING, Files::delete);
        sees("the directory itself is renamed", NOTHING, d -> Files.move(d, d.resolveSibling("renamed" + made)));
        sees("a file in the directory after its renaming", NOTHING, d -> Files.write(Files.move(d, d.resolveSibling("renamed" + made)).resolve("f"), new byte[1]));
    }

    static void closed() throws Exception {
        WatchService w = FileSystems.getDefault().newWatchService();
        WatchKey k = TOP.register(w, ALL);
        String[] waited = new String[1];
        Thread t = new Thread(() -> {
            try {
                waited[0] = "" + w.take();
            } catch (Throwable e) {
                waited[0] = "" + e;
            }
        });
        t.start();
        Thread.sleep(300);
        w.close();
        t.join();
        System.out.println("closed while one waits: " + waited[0] + "; the key is " + (k.isValid() ? "valid" : "not valid"));
        try {
            System.out.println("poll after close: " + w.poll());
        } catch (Throwable e) {
            System.out.println("poll after close: " + e);
        }
    }

    static void keys() throws Exception {
        Path d = Files.createDirectory(TOP.resolve("d" + ++made)), file = Files.createFile(TOP.resolve("a-file"));
        try (WatchService w = d.getFileSystem().newWatchService()) {
            WatchKey one = d.register(w, ENTRY_CREATE), two = d.register(w, ENTRY_DELETE);
            System.out.println("registered twice: " + (one == two ? "one key" : "two keys") + ", watching " + two.watchable().toString().replace(TOP.toString(), "<dir>"));
            Files.createFile(d.resolve("f"));
            Files.delete(d.resolve("f"));
            System.out.println("then only the last kinds count: " + events(w));
            two.cancel();
            System.out.println("cancelled: valid " + two.isValid() + ", reset " + two.reset());
            for (Path p : List.of(file, TOP.resolve("none"))) {
                try {
                    System.out.println("register " + p.getFileName() + ": " + (p.register(w, ALL) != null));
                } catch (Throwable e) {
                    System.out.println("register " + p.getFileName() + ": " + e.toString().replace(TOP.toString(), "<dir>"));
                }
            }
        }
    }
}
