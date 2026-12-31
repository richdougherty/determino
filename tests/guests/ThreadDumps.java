import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.HotSpotDiagnosticMXBean.ThreadDumpFormat;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/// Threads that wait in each way there is, platform and virtual ones, as a dump into a file has them. A virtual one makes it.
public class ThreadDumps {
    static final Object ON = new Object();
    static final Object MONITOR = new Object();
    static final ReentrantLock LOCK = new ReentrantLock();
    static final List<String> NAMES =
            List.of("waits", "waitsShort", "enters", "entersMethod", "locks", "parks", "parksOn", "sleeps");

    static void waits() {
        synchronized (MONITOR) {
            synchronized (ON) {
                try {
                    ON.wait();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        }
    }

    static void waitsShort() {
        synchronized (ON) {
            try {
                ON.wait(1_000_000);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
    }

    static void enters() {
        synchronized (MONITOR) {
            LOCK.isLocked();
        }
    }

    static synchronized void entersMethod() {}

    static void locks() {
        LOCK.lock();
    }

    static void parks() {
        LockSupport.park();
    }

    static void parksOn() {
        LockSupport.parkNanos(ON, 1L << 60);
    }

    static void sleeps() {
        try {
            Thread.sleep(1_000_000);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    static Void dump() throws Exception {
        var bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        for (ThreadDumpFormat format : ThreadDumpFormat.values()) {
            Path file = Files.createTempDirectory("dump").resolve("dump");
            bean.dumpThreads(file.toString(), format);
            // Of threads that this program has named, in an order of its own; and without numbers and times, which are
            // the run's.
            var threads = new TreeMap<String, List<String>>();
            List<String> own = null;
            for (String line : Files.readAllLines(file)) {
                if (line.contains("\"name\":") || line.startsWith("#")) {
                    String name = line.replaceAll("\"name\": ", "").split("\"")[1];
                    boolean isOwn = NAMES.contains(name) || name.startsWith("virtual");
                    own = isOwn ? threads.computeIfAbsent(name, n -> new ArrayList<>()) : null;
                } else if (line.isBlank() || line.strip().startsWith("}") && line.indexOf('}') < 12) {
                    own = null;
                }
                if (own != null) {
                    own.add(line.replaceAll("#\\d+", "#N").replaceAll("@[0-9a-f]+", "@H").replaceAll("\\d{4}-[^\" ]*Z", "")
                            .replaceAll("\"(owner|carrier)\": \"?\\d+\"?", "\"$1\": \"N\"")
                            .replaceAll("(cpuTime\\W+)\\d+", "$1N"));
                }
            }
            threads.values().forEach(lines -> lines.forEach(System.out::println));
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        Runnable[] all = {
            ThreadDumps::waits, ThreadDumps::waitsShort, ThreadDumps::enters, ThreadDumps::entersMethod,
            ThreadDumps::locks, ThreadDumps::parks, ThreadDumps::parksOn, ThreadDumps::sleeps};
        LOCK.lock();
        ExecutorService virtual = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("virtual-", 0).factory());
        synchronized (ThreadDumps.class) {
            for (int i = 0; i < all.length; i++) {
                Thread t = new Thread(all[i], NAMES.get(i));
                t.setDaemon(true);
                t.start();
                Thread.sleep(50);
                virtual.submit(all[i]);
                Thread.sleep(50);
            }
            virtual.submit(ThreadDumps::dump).get();
        }
        System.exit(0);
    }
}
