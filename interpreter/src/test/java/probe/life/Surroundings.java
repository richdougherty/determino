package probe.life;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;

/** What a program asks of what is around it: its own files, the date, the environment. One answer each, in any JVM. */
public class Surroundings {
    public static Object files() throws Exception {
        URL url = Surroundings.class.getResource("settings.txt");
        String text;
        try (InputStream in = Surroundings.class.getClassLoader().getResourceAsStream("probe/life/settings.txt")) {
            text = new String(in.readAllBytes()).trim();
        }
        return text + " " + url.getProtocol() + " " + url.getPath().endsWith("/probe/life/settings.txt") + " " + url.openConnection().getContentLength() + " "
                + Files.readString(Path.of(url.toURI())).trim() + " " + Collections.list(ClassLoader.getSystemResources("probe/life/settings.txt")).size() + " "
                + Surroundings.class.getResource("none") + " " + Collections.list(ClassLoader.getSystemResources("none")).size();
    }

    public static Object ownClassFile() throws IOException {
        try (InputStream in = Surroundings.class.getResourceAsStream("Surroundings.class")) {
            return Integer.toHexString(new java.io.DataInputStream(in).readInt());
        }
    }

    public static Object domain() {
        ProtectionDomain d = Surroundings.class.getProtectionDomain();
        URL from = d.getCodeSource().getLocation();
        return from.getProtocol() + " " + from.getPath().endsWith("/") + " " + (d == Absent.class.getProtectionDomain()) + " " + (d.getClassLoader() == Surroundings.class.getClassLoader()) + " "
                + String.class.getProtectionDomain().getCodeSource();
    }

    public static Object date() {
        Instant before = Instant.now();
        long now = System.currentTimeMillis();
        Instant after = Instant.now();
        long started = ManagementFactory.getRuntimeMXBean().getStartTime();
        return !before.isAfter(after) + " " + (before.toEpochMilli() <= now && now <= after.toEpochMilli()) + " " + (LocalDate.now().getYear() > 2020) + " " + (started <= now) + " "
                + (ManagementFactory.getRuntimeMXBean().getUptime() >= 0);
    }

    public static Object environment() {
        String none = System.getenv().get("NO_SUCH_VARIABLE");
        boolean path = System.getenv().containsKey("PATH") && System.getenv("PATH").equals(System.getenv().get("PATH"));
        try {
            System.getenv().put("A", "b");
            return "changed";
        } catch (UnsupportedOperationException e) {
            return none + " " + path + " can't be changed";
        }
    }

    public static Object host() throws IOException {
        InetAddress here = InetAddress.getLocalHost();
        return !here.getHostName().isEmpty() + " " + (here.getAddress().length == 4) + " " + here.equals(InetAddress.getLocalHost());
    }

    /** A class that a Lookup defines from the bytes of a class file. */
    public static Object versionOfAClass() throws Exception {
        byte[] file;
        try (InputStream in = Surroundings.class.getResourceAsStream("Surroundings.class")) {
            file = in.readAllBytes();
        }
        file[7] = 99;
        try {
            return java.lang.invoke.MethodHandles.lookup().defineClass(file);
        } catch (UnsupportedClassVersionError | IllegalArgumentException e) {
            return e.toString();
        }
    }

    /** System.out set to a stream of the program's, and written to by its descriptor. */
    public static Object output() throws IOException {
        java.io.PrintStream out = System.out;
        java.io.ByteArrayOutputStream kept = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(kept, true));
        System.out.print("kept");
        System.setOut(out);
        java.io.PrintStream err = System.err;
        System.setErr(System.out);
        boolean same = System.err == out;
        System.setErr(err);
        new java.io.FileOutputStream(java.io.FileDescriptor.out).write("by its descriptor\n".getBytes());
        return kept + " " + same + " " + (System.out == out);
    }

    /** The options of sockets: as they are at first, and as they were set. */
    public static Object options() throws IOException {
        StringBuilder all = new StringBuilder();
        try (java.net.Socket s = new java.net.Socket()) {
            all.append(s.getTcpNoDelay()).append(s.getKeepAlive()).append(s.getReuseAddress()).append(s.getReceiveBufferSize() > 0).append(s.getSendBufferSize() > 0);
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setReceiveBufferSize(5000);
            all.append(' ').append(s.getTcpNoDelay()).append(s.getKeepAlive()).append(s.getReceiveBufferSize());
        }
        try (java.net.ServerSocket listener = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                java.net.Socket client = new java.net.Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
                java.net.Socket served = listener.accept();
                java.nio.channels.ServerSocketChannel channel = java.nio.channels.ServerSocketChannel.open()) {
            all.append(' ').append(listener.getReuseAddress()).append(served.getReuseAddress()).append(client.getReuseAddress());
            all.append(' ').append(channel.getOption(java.net.StandardSocketOptions.SO_REUSEADDR));
        }
        return all.toString();
    }

    /** Three ways to say what becomes of an uncaught exception that set no handler: the thread's own method, and its group's. */
    public static Object handlers() throws InterruptedException {
        java.util.List<String> seen = Collections.synchronizedList(new java.util.ArrayList<>());
        Runnable fails = () -> {
            throw new IllegalStateException("boom");
        };
        Thread own = new Thread(fails) {
            @Override
            public UncaughtExceptionHandler getUncaughtExceptionHandler() {
                return (t, e) -> seen.add("its own: " + e.getMessage());
            }
        };
        own.start();
        own.join();
        ThreadGroup group = new ThreadGroup("group") {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                seen.add("its group's: " + e.getMessage());
            }
        };
        Thread inGroup = new Thread(new ThreadGroup(group, "within"), fails);
        inGroup.start();
        inGroup.join();
        return seen.toString();
    }

    public static Object groups() {
        ThreadGroup main = Thread.currentThread().getThreadGroup();
        while (!main.getName().equals("main")) {
            main = main.getParent();
        }
        return main.getParent().getName() + " " + main.getParent().getParent() + " " + main.getParent().parentOf(main) + " " + main.getParent().getMaxPriority();
    }
}
