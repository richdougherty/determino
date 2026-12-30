import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/** What fails when a process has as many files and sockets open as it may, and that all goes well again after a close. */
public class OpenLimit {
    interface Opens {
        Closeable open() throws Exception;
    }

    static final Path FILE = Path.of(System.getProperty("java.io.tmpdir"), "limited");
    static final Path NEW = FILE.resolveSibling("limited-new");
    static final ArrayDeque<Closeable> held = new ArrayDeque<>();

    /** All that is still free but for so many. */
    static void fill(int free) throws IOException {
        try {
            while (true) held.push(new FileInputStream(FILE.toFile()));
        } catch (FileNotFoundException e) {
            for (int i = 0; i < free; i++) held.pop().close();
        }
    }

    static String attempt(Opens o) {
        try (Closeable c = o.open()) {
            return "opened";
        } catch (Exception e) {
            return String.valueOf(e).replace(FILE.toString(), "FILE");
        }
    }

    public static void main(String[] args) throws Exception {
        Files.writeString(FILE, "text");
        Files.deleteIfExists(NEW);
        ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        ServerSocket old = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Map<String, Opens> all = new LinkedHashMap<>();
        all.put("FileInputStream", () -> new FileInputStream(FILE.toFile()));
        all.put("RandomAccessFile", () -> new RandomAccessFile(NEW.toFile(), "rw"));
        all.put("FileChannel", () -> FileChannel.open(FILE));
        all.put("Files.list", () -> Files.list(FILE.getParent())::close);
        all.put("SocketChannel", () -> SocketChannel.open());
        all.put("DatagramChannel", () -> DatagramChannel.open());
        all.put("ServerSocket", () -> new ServerSocket(0));
        all.put("Pipe", () -> {
            Pipe p = Pipe.open();
            p.sink().close();
            return p.source();
        });
        all.put("Selector", () -> Selector.open());
        SocketChannel one = SocketChannel.open(server.getLocalAddress());
        Socket two = new Socket(old.getInetAddress(), old.getLocalPort());
        all.put("accept of a channel", () -> server.accept());
        all.put("accept of a socket", () -> old.accept());
        // Each once with room, so that all is loaded that they need. The connections stay for later.
        for (var e : all.entrySet()) if (!e.getKey().startsWith("accept")) System.out.println(e.getKey() + ": " + attempt(e.getValue()));
        Files.delete(NEW);
        for (int free : args.length > 0 ? new int[] {0} : new int[] {0, 1}) {
            fill(free);
            System.out.println("room for " + free);
            for (var e : all.entrySet()) {
                if (free == 1 && !Set.of("FileChannel", "Pipe", "Selector").contains(e.getKey())) continue;
                System.out.println("  " + e.getKey() + ": " + attempt(e.getValue()));
            }
            System.out.println("  made a file: " + Files.exists(NEW));
            while (!held.isEmpty()) held.pop().close();
        }
        System.out.println("closed");
        for (var e : all.entrySet()) System.out.println("  " + e.getKey() + ": " + attempt(e.getValue()));
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.UnixOperatingSystemMXBean os) {
            System.out.println("at most " + os.getMaxFileDescriptorCount());
            long before = os.getOpenFileDescriptorCount();
            var names = Files.list(FILE.getParent());
            long meanwhile = os.getOpenFileDescriptorCount();
            names.close();
            System.out.println("the names of a directory hold " + (meanwhile - before) + ", then " + (os.getOpenFileDescriptorCount() - before));
        }
    }
}
