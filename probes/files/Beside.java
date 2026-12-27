// flags: ; seconds: 200
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;

import static java.nio.file.StandardOpenOption.APPEND;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** What other threads see of one call on a file while it goes on: half a write, a size on the way, two writers' bytes, a name that is gone for a moment. */
public class Beside {
    interface Step { void run() throws Exception; }

    static final long EACH = 3_000_000_000L;
    static volatile boolean stop;
    static Path dir;

    /** Does one again and again in a thread while the other goes on here for its time. */
    static void with(Step again, Step here) throws Exception {
        stop = false;
        Throwable[] failed = new Throwable[1];
        Thread t = new Thread(() -> { try { while (!stop) again.run(); } catch (Throwable e) { failed[0] = e; } });
        t.start();
        long end = System.nanoTime() + EACH;
        while (System.nanoTime() < end && t.isAlive()) here.run();
        stop = true; t.join();
        if (failed[0] != null) System.out.println("   the other thread ended: " + failed[0]);
    }

    static ByteBuffer full(int n, char c) { ByteBuffer b = ByteBuffer.allocateDirect(n); while (b.hasRemaining()) b.put((byte) c); return b.flip(); }
    static boolean mixed(ByteBuffer b, int n) { for (int i = 1; i < n; i++) if (b.get(i) != b.get(0)) return true; return false; }
    static boolean has(ByteBuffer b, int from, int to, int what) { for (int i = from; i < to; i++) if (b.get(i) == what) return true; return false; }
    static String word(Exception e) { return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " \"" + e.getMessage().replace(dir.toString(), "") + "\""); }
    static void count(Map<String, Long> m, String what) { m.merge(what, 1L, Long::sum); }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) { // Another process, which is killed as it writes.
            try (FileChannel c = FileChannel.open(Path.of(args[0]), WRITE)) { ByteBuffer b = full(1 << 28, 'k'); System.out.println("go"); System.out.flush(); c.write(b, 0); }
            return;
        }
        dir = Files.createTempDirectory("beside"); Path f = dir.resolve("f");
        System.out.println(System.getProperty("os.name") + ", " + Files.getFileStore(dir).type());
        try (FileChannel c = FileChannel.open(f, CREATE, READ, WRITE); FileChannel c2 = FileChannel.open(f, READ, WRITE)) {
            for (int n : new int[] {64, 4096, 65536, 1 << 20}) for (FileChannel by : new FileChannel[] {c, c2}) {
                ByteBuffer a = full(n, 'a'), b = full(n, 'b'), r = ByteBuffer.allocateDirect(n); c.write(a.duplicate(), 0);
                long[] of = new long[3];
                with(() -> { c.write(a.duplicate(), 0); c.write(b.duplicate(), 0); }, () -> { r.clear(); int got = by.read(r, 0); of[0]++; if (got != n) of[2]++; else if (mixed(r, n)) of[1]++; });
                System.out.println("1. read beside a write of " + n + (by == c ? ", one channel" : ", two channels") + ": partly old, partly new " + of[1] + ", another length " + of[2] + ", of " + of[0]);
            }
            for (int n : new int[] {8192, 1 << 20}) {
                ByteBuffer x = full(n, 'x'), r = ByteBuffer.allocateDirect(n); long[] of = new long[4];
                with(() -> { c.truncate(0); c.write(x.duplicate(), 0); }, () -> { long s = c2.size(); of[0]++; if (s != 0 && s != n) of[1]++; r.clear(); int got = c2.read(r, 0); if (got > 0 && got != n) of[2]++; if (got > 0 && has(r, 0, got, 0)) of[3]++; });
                System.out.println("2. beside a cut to 0 and one write of " + n + ": a size between " + of[1] + ", a read of a part " + of[2] + ", a read with zeros, which nobody wrote " + of[3] + ", of " + of[0]);
            }
            {
                ByteBuffer x = full(8192, 'x'), r = ByteBuffer.allocateDirect(4096); long[] of = new long[3];
                with(() -> { c.write(x.duplicate(), 0); c.truncate(100); }, () -> { r.clear(); int got = c2.read(r, 0); of[0]++; if (got > 100 && has(r, 100, got, 0)) of[1]++; else if (got != 100 && got != 4096) of[2]++; });
                System.out.println("3. read beside a cut from 8192 to 100: zeros past byte 100 " + of[1] + ", another length " + of[2] + ", of " + of[0]);
            }
            for (int n : new int[] {4096, 65536, 1 << 20}) for (FileChannel by : new FileChannel[] {c, c2}) {
                ByteBuffer a = full(n, 'a'), b = full(n, 'b'), r = ByteBuffer.allocateDirect(n); long all = 0, both = 0; c.truncate(0); 
                for (long end = System.nanoTime() + EACH; System.nanoTime() < end; all++) {
                    CountDownLatch go = new CountDownLatch(1); Thread t = new Thread(() -> { try { go.await(); by.write(b.duplicate(), 0); } catch (Exception e) { System.out.println(word(e)); } });
                    t.start(); go.countDown(); for (int i = 0; i < 50_000_000 / (n + 20_000) && t.isAlive(); i++) c.write(a.duplicate(), 0);
                    t.join(); r.clear(); c.read(r, 0); if (mixed(r, n)) both++;
                }
                System.out.println("4. two writers of the same " + n + (by == c ? ", one channel" : ", two channels") + ": bytes of both afterwards " + both + " of " + all);
            }
        }
        for (int n : new int[] {100, 5000, 100_000}) {
            Path p = dir.resolve("log" + n); AtomicLong wrote = new AtomicLong(); Files.createFile(p);
            try (FileChannel a = FileChannel.open(p, APPEND); FileChannel b = FileChannel.open(p, APPEND)) {
                ByteBuffer x = full(n, 'a'), y = full(n, 'b'); long most = 200_000_000L / n;
                with(() -> { if (wrote.get() < most) { b.write(y.duplicate()); wrote.incrementAndGet(); } else stop = true; }, () -> { if (wrote.get() < most) { a.write(x.duplicate()); wrote.incrementAndGet(); } else Thread.sleep(1); });
            }
            long torn = 0, size = Files.size(p); ByteBuffer r = ByteBuffer.allocateDirect(n);
            try (FileChannel c = FileChannel.open(p, READ)) { for (long at = 0; at + n <= size; at += n) { r.clear(); c.read(r, at); if (mixed(r, n)) torn++; } }
            System.out.println("5. two channels append " + n + " each time: " + wrote + " written, " + (wrote.get() * n - size) + " bytes too few, records with bytes of both " + torn); Files.delete(p);
        }
        for (boolean atomic : new boolean[] {true, false}) {
            Path p = dir.resolve("name"), q = dir.resolve("next"); Files.writeString(p, "full"); Map<String, Long> reads = new TreeMap<>(), moves = new TreeMap<>();
            with(() -> { try { Files.writeString(q, "full"); if (atomic) Files.move(q, p, StandardCopyOption.ATOMIC_MOVE); else Files.move(q, p, StandardCopyOption.REPLACE_EXISTING); count(moves, "went"); } catch (IOException e) { count(moves, word(e)); } },
                    () -> { try { count(reads, "\"" + Files.readString(p) + "\""); } catch (IOException e) { count(reads, word(e)); } });
            System.out.println("6. a file moved over a name, " + (atomic ? "ATOMIC_MOVE" : "REPLACE_EXISTING") + ": moves " + moves + ", reads by the name " + reads);
        }
        {
            Path p = dir.resolve("again"); Files.writeString(p, "full"); Map<String, Long> reads = new TreeMap<>(), writes = new TreeMap<>();
            with(() -> { try { Files.writeString(p, "full"); count(writes, "went"); } catch (IOException e) { count(writes, word(e)); } }, () -> { try { count(reads, "\"" + Files.readString(p) + "\""); } catch (IOException e) { count(reads, word(e)); } });
            System.out.println("7. a file written anew under its name: writes " + writes + ", reads by the name " + reads);
        }
        {
            Path a = dir.resolve("a"), b = dir.resolve("b"); Files.createFile(a); long[] of = new long[3];
            with(() -> { try { Files.move(a, b); Files.move(b, a); } catch (NoSuchFileException e) { throw new IllegalStateException(e); } }, () -> { of[0]++; boolean x = Files.exists(a), y = Files.exists(b), z = Files.exists(a); if (x && y && z) of[1]++; if (!x && !y && !z) of[2]++; });
            System.out.println("8. a file moved to and fro between two names, first, second, first asked for: all there " + of[1] + ", none there " + of[2] + ", of " + of[0] + " (the file may move between two questions)");
        }
        Path k = dir.resolve("killed"); StringBuilder s = new StringBuilder("9. another process killed in one write of 268435456:");
        for (int i = 0; i < 6; i++) {
            Files.deleteIfExists(k); Files.createFile(k);
            Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"), "Beside", k.toString()).redirectErrorStream(true).start();
            p.getInputStream().read(); Thread.sleep(10 + 15 * i); p.destroyForcibly().waitFor(); s.append(' ').append(Files.size(k));
        }
        System.out.println(s);
    }
}
