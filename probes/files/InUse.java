// flags: ; seconds: 300
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.*;

/** What can be done with a file or a directory that is in use: open, mapped, locked or listed; and what another thread sees of a write or a replacement half done. */
public class InUse {
    interface Holder { AutoCloseable hold(Path p) throws Exception; }
    interface Deed { Object on(Path p) throws Exception; }

    static final Path TOP = make();
    static int made;

    static Path make() {
        try {
            return Files.createTempDirectory("in-use").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(System.getProperty("os.name") + " " + System.getProperty("os.version") + ", " + System.getProperty("java.vm.version") + ", " + Files.getFileStore(TOP).type());
        held();
        others();
        mapped();
        locked();
        times();
        replaced("ATOMIC_MOVE", ATOMIC_MOVE);
        replaced("REPLACE_EXISTING", REPLACE_EXISTING);
        overwritten(4096);
        overwritten(1 << 20);
        appended(false);
        appended(true);
        System.exit(0); // The mapped files' buffers hold the directory on some systems; it is a temporary one.
    }

    static Path file(int size) throws IOException {
        Path d = Files.createDirectory(TOP.resolve("d" + made++));
        return Files.write(d.resolve("f"), new byte[size]);
    }

    static String tell(Path p, Deed deed) {
        try {
            return "" + deed.on(p);
        } catch (Throwable e) {
            return ("" + e).replace(TOP.toString(), "<dir>");
        }
    }

    static void held() throws Exception {
        Map<String, Holder> holders = new LinkedHashMap<>();
        holders.put("FileInputStream", p -> new FileInputStream(p.toFile()));
        holders.put("FileChannel", p -> FileChannel.open(p, READ));
        holders.put("mapping", p -> {
            try (FileChannel c = FileChannel.open(p, READ)) {
                var bytes = c.map(FileChannel.MapMode.READ_ONLY, 0, 100);
                return () -> bytes.get(0);
            }
        });
        Map<String, Deed> deeds = new LinkedHashMap<>();
        deeds.put("Files.delete", p -> {
            Files.delete(p);
            return "done; exists " + Files.exists(p) + "; a new one: " + tell(p, Files::createFile).replace(p.toString(), "made");
        });
        deeds.put("ATOMIC_MOVE of another onto it", p -> {
            Path other = Files.write(p.resolveSibling("other"), new byte[7]);
            Files.move(other, p, ATOMIC_MOVE);
            return "done, size now " + Files.size(p);
        });
        deeds.put("REPLACE_EXISTING of another onto it", p -> {
            Path other = Files.write(p.resolveSibling("other"), new byte[7]);
            Files.move(other, p, REPLACE_EXISTING);
            return "done, size now " + Files.size(p);
        });
        deeds.put("Files.move away", p -> {
            Files.move(p, p.resolveSibling("new"));
            return "done";
        });
        deeds.put("Files.move of its directory", p -> {
            Files.move(p.getParent(), TOP.resolve("moved" + made++));
            return "done";
        });
        deeds.put("Files.delete, then of its directory", p -> {
            Files.delete(p);
            Files.delete(p.getParent());
            return "done";
        });
        for (var h : holders.entrySet()) {
            System.out.println("a file held by a " + h.getKey());
            for (var d : deeds.entrySet()) {
                Path p = file(100);
                try (AutoCloseable open = h.getValue().hold(p)) {
                    System.out.println("  " + d.getKey() + ": " + tell(p, d.getValue()));
                }
            }
        }
    }

    static void others() throws Exception {
        System.out.println("directories and marks");
        Path d = file(1).getParent();
        System.out.println("  FileChannel.open of a directory, READ: " + tell(d, p -> {
            try (FileChannel c = FileChannel.open(p, READ)) {
                c.force(true);
                return "done, force too";
            }
        }));
        System.out.println("  new FileInputStream of a directory: " + tell(d, p -> {
            new FileInputStream(p.toFile()).close();
            return "done";
        }));
        Path empty = Files.createDirectory(d.resolve("empty"));
        try (var list = Files.newDirectoryStream(empty)) {
            System.out.println("  Files.delete of a directory being listed: " + tell(empty, p -> {
                Files.delete(p);
                return "done; exists " + Files.exists(p) + "; a new one: " + tell(p, Files::createDirectory).replace(p.toString(), "made");
            }));
        }
        if (System.getProperty("os.name").startsWith("Windows")) {
            Path hidden = file(5);
            Files.setAttribute(hidden, "dos:hidden", true);
            System.out.println("  new FileOutputStream of a hidden file: " + tell(hidden, p -> {
                new FileOutputStream(p.toFile()).close();
                return "done, size " + Files.size(p);
            }));
            System.out.println("  Files.write to a hidden file: " + tell(hidden, p -> {
                Files.write(p, new byte[3]);
                return "done, size " + Files.size(p) + ", hidden " + Files.isHidden(p);
            }));
        }
    }

    static void mapped() throws Exception {
        System.out.println("a file of 8192 bytes, all of it mapped to read and write");
        Map<String, Deed> deeds = new LinkedHashMap<>();
        deeds.put("truncate to 100", p -> {
            try (FileChannel c = FileChannel.open(p, WRITE)) {
                c.truncate(100);
                return "done, size " + Files.size(p);
            }
        });
        deeds.put("write past its end", p -> {
            try (FileChannel c = FileChannel.open(p, WRITE)) {
                c.write(ByteBuffer.wrap(new byte[] {1}), 9000);
                return "done, size " + Files.size(p);
            }
        });
        for (var d : deeds.entrySet()) {
            Path p = file(8192);
            try (FileChannel c = FileChannel.open(p, READ, WRITE)) {
                var bytes = c.map(FileChannel.MapMode.READ_WRITE, 0, 8192);
                System.out.println("  " + d.getKey() + ": " + tell(p, d.getValue()));
                bytes.limit(1).get(0);
            }
        }
        Path p = file(8192);
        try (FileChannel c = FileChannel.open(p, READ, WRITE)) {
            var bytes = c.map(FileChannel.MapMode.READ_WRITE, 0, 8192);
            bytes.put(5, (byte) 42);
            ByteBuffer one = ByteBuffer.allocate(1);
            c.read(one, 5);
            c.write(ByteBuffer.wrap(new byte[] {43}), 6);
            System.out.println("  written by the mapping, read by the channel: " + one.get(0) + " of 42; the other way: " + bytes.get(6) + " of 43");
        }
    }

    static void locked() throws Exception {
        for (boolean shared : new boolean[] {false, true}) {
            System.out.println("the first 10 bytes locked by a channel, " + (shared ? "shared" : "exclusive"));
            Path p = file(100);
            try (FileChannel c = FileChannel.open(p, READ, WRITE); FileLock lock = c.lock(0, 10, shared)) {
                System.out.println("  that channel writes there: " + tell(p, x -> c.write(ByteBuffer.wrap(new byte[1]), 3)));
                System.out.println("  another channel reads there: " + tell(p, x -> {
                    try (FileChannel o = FileChannel.open(x, READ)) {
                        return o.read(ByteBuffer.allocate(5), 0);
                    }
                }));
                System.out.println("  another channel writes there: " + tell(p, x -> {
                    try (FileChannel o = FileChannel.open(x, WRITE)) {
                        return o.write(ByteBuffer.wrap(new byte[5]), 0);
                    }
                }));
                System.out.println("  another channel reads and writes behind it: " + tell(p, x -> {
                    try (FileChannel o = FileChannel.open(x, READ, WRITE)) {
                        return o.read(ByteBuffer.allocate(5), 50) + " " + o.write(ByteBuffer.wrap(new byte[5]), 50);
                    }
                }));
                System.out.println("  Files.readAllBytes: " + tell(p, x -> Files.readAllBytes(x).length));
                System.out.println("  another channel's tryLock: " + tell(p, x -> {
                    try (FileChannel o = FileChannel.open(x, READ, WRITE)) {
                        return o.tryLock(0, 10, shared);
                    }
                }));
            }
        }
    }

    static void times() throws Exception {
        System.out.println("times of last change, read by name");
        Path p = file(10);
        long old = Files.getLastModifiedTime(p).toMillis();
        try (FileChannel c = FileChannel.open(p, READ, WRITE)) {
            Thread.sleep(200);
            c.write(ByteBuffer.wrap(new byte[20]), 0);
            System.out.println("  after a write, still open: " + (Files.getLastModifiedTime(p).toMillis() > old ? "new" : "old") + ", size " + Files.size(p) + ", in the listing " + listed(p, old));
        }
        System.out.println("  after the close: " + (Files.getLastModifiedTime(p).toMillis() > old ? "new" : "old") + ", in the listing " + listed(p, old));
        long before = Files.getLastModifiedTime(p).toMillis();
        try (FileChannel c = FileChannel.open(p, READ, WRITE)) {
            var bytes = c.map(FileChannel.MapMode.READ_WRITE, 0, 10);
            Thread.sleep(200);
            bytes.put(0, (byte) 1);
            System.out.print("  after a write by a mapping: " + (Files.getLastModifiedTime(p).toMillis() > before ? "new" : "old"));
            bytes.force();
            System.out.println("; after its force: " + (Files.getLastModifiedTime(p).toMillis() > before ? "new" : "old"));
        }
        System.out.println("  after the channel's close: " + (Files.getLastModifiedTime(p).toMillis() > before ? "new" : "old"));
    }

    /** What walking the directory tells, which on some systems comes from the directory's own entry. */
    static String listed(Path p, long old) throws IOException {
        String[] said = {""};
        Files.walkFileTree(p.getParent(), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) {
                said[0] += (a.lastModifiedTime().toMillis() > old ? "new" : "old") + " and size " + a.size();
                return FileVisitResult.CONTINUE;
            }
        });
        return said[0];
    }

    /** One thread replaces a file again and again, another opens and reads it. */
    static void replaced(String how, CopyOption option) throws Exception {
        Path p = file(1000);
        Map<String, Integer> moves = new TreeMap<>(), reads = new TreeMap<>();
        long end = System.nanoTime() + 5_000_000_000L;
        Thread mover = new Thread(() -> {
            while (System.nanoTime() < end) {
                moves.merge(tell(p, x -> {
                    Files.move(Files.write(x.resolveSibling("next"), new byte[2000]), x, option);
                    return "done";
                }), 1, Integer::sum);
            }
        });
        mover.start();
        while (System.nanoTime() < end) {
            reads.merge(tell(p, x -> Files.readAllBytes(x).length + " bytes"), 1, Integer::sum);
        }
        mover.join();
        System.out.println("a file replaced with " + how + " while another thread reads it\n  the moves: " + moves + "\n  the reads: " + reads);
    }

    /** One thread writes a block of equal bytes over another with one call, another thread reads the block with one call: does it see both kinds? */
    static void overwritten(int size) throws Exception {
        Path p = file(size);
        long end = System.nanoTime() + 5_000_000_000L;
        Thread writer = new Thread(() -> {
            try (FileChannel c = FileChannel.open(p, WRITE)) {
                for (byte b = 0; System.nanoTime() < end; b ^= 1) {
                    ByteBuffer block = ByteBuffer.allocateDirect(size);
                    while (block.hasRemaining()) {
                        block.put(b);
                    }
                    c.write(block.flip(), 0);
                }
            } catch (IOException e) {
                System.out.println("  " + e);
            }
        });
        writer.start();
        int reads = 0, mixed = 0;
        ByteBuffer block = ByteBuffer.allocateDirect(size);
        try (FileChannel c = FileChannel.open(p, READ)) {
            while (System.nanoTime() < end) {
                block.clear();
                int n = c.read(block, 0);
                boolean differs = false;
                for (int i = 1; i < n; i++) {
                    differs |= block.get(i) != block.get(0);
                }
                reads++;
                mixed += differs ? 1 : 0;
            }
        }
        writer.join();
        System.out.println("a block of " + size + " bytes overwritten by one call while another reads it: " + mixed + " of " + reads + " reads saw old and new bytes");
    }

    /** Two channels append records of their own, whole or in two buffers with one call: does a record of one come inside a record of the other? */
    static void appended(boolean gathering) throws Exception {
        Path p = file(0);
        CountDownLatch go = new CountDownLatch(1);
        Thread[] writers = new Thread[2];
        for (int t = 0; t < 2; t++) {
            byte b = (byte) (t + 1);
            writers[t] = new Thread(() -> {
                try (FileChannel c = FileChannel.open(p, APPEND)) {
                    go.await();
                    byte[] half = new byte[50];
                    Arrays.fill(half, b);
                    for (int i = 0; i < 20_000; i++) {
                        if (gathering) {
                            c.write(new ByteBuffer[] {ByteBuffer.wrap(half), ByteBuffer.wrap(half)});
                        } else {
                            c.write(ByteBuffer.wrap(Arrays.copyOf(half, 100)).put(50, half).position(0));
                        }
                    }
                } catch (Exception e) {
                    System.out.println("  " + e);
                }
            });
            writers[t].start();
        }
        go.countDown();
        for (Thread w : writers) {
            w.join();
        }
        byte[] all = Files.readAllBytes(p);
        int split = 0, run = 1;
        for (int i = 1; i <= all.length; i++) {
            if (i < all.length && all[i] == all[i - 1]) {
                run++;
            } else {
                split += run % 100 != 0 ? 1 : 0;
                run = 1;
            }
        }
        System.out.println("two channels append 20000 records of 100 bytes each, " + (gathering ? "in two buffers with one call" : "in one buffer") + ": " + all.length + " bytes, " + split + " runs of equal bytes that aren't whole records");
    }
}
