import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** Small things that libraries ask of a JVM and its system. */
public class Wants {
    interface Do { Object go() throws Exception; }
    record Pair(int a) { }
    static class Plain { final int a = Integer.parseInt("1"); }

    static void tell(String what, Do that) {
        Object got;
        try { got = that.go(); } catch (Exception e) { got = e; }
        System.out.println(what + ": " + got);
    }

    static Object set(Object o) throws Exception {
        Field f = o.getClass().getDeclaredField("a");
        f.setAccessible(true);
        System.out.println(f.get(o));
        f.set(o, 2);
        return f.get(o);
    }

    public static void main(String[] args) throws Exception {
        tell("a record's field", () -> set(new Pair(1)));
        tell("a final field", () -> set(new Plain()));
        for (String p : new String[] {"no-such-program", "/no/such/program", "./none"}) {
            tell(p, () -> new ProcessBuilder(p, "x").start());
        }
        var threads = ManagementFactory.getThreadMXBean();
        int all = threads.getThreadCount(), daemons = threads.getDaemonThreadCount();
        long begun = threads.getTotalStartedThreadCount();
        Thread t = new Thread(() -> {
            tell("one more thread", () -> threads.getThreadCount() - all);
            tell("and no more daemons", () -> threads.getDaemonThreadCount() - daemons);
        });
        t.start();
        t.join();
        tell("it began", () -> threads.getTotalStartedThreadCount() - begun);
        tell("all but it", () -> threads.getAllThreadIds().length - all);
        var runtime = ManagementFactory.getRuntimeMXBean();
        long up = runtime.getUptime();
        Thread.sleep(20);
        tell("it is up", () -> up >= 0 && runtime.getUptime() >= up + 20);
        var classes = ManagementFactory.getClassLoadingMXBean();
        tell("classes", () -> classes.getLoadedClassCount() > 100 && classes.getUnloadedClassCount() == 0);
        var system = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        tell("memory", () -> system.getFreeMemorySize() > 0 && system.getFreeMemorySize() <= system.getTotalMemorySize());

        Path d = Files.createTempDirectory("wants"), f = d.resolve("f"), g = d.resolve("g");
        try (var c = FileChannel.open(f, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            var parts = new ByteBuffer[] {ByteBuffer.wrap("two ".getBytes()), ByteBuffer.wrap("parts".getBytes())};
            tell("two buffers", () -> c.write(parts));
        }
        tell("a copy", () -> Files.readString(Files.copy(f, g, StandardCopyOption.COPY_ATTRIBUTES)));
        InetAddress six = InetAddress.getByName("::1");
        tell("a server of IPv6", () -> new ServerSocket(0, 1, six));
        tell("a client", () -> new Socket(six, 9));
        for (Path p : new Path[] {f, g, d}) { Files.delete(p); }
    }
}
