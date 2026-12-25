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

    /** What a library looks at to tell a lambda's class from others. */
    public static Object lambda() {
        Runnable r = () -> { };
        Class<?> c = r.getClass();
        String found;
        try {
            found = Class.forName(c.getName()).getName();
        } catch (ClassNotFoundException e) {
            found = "not found by its name";
        }
        return c.getName().replaceAll("0x[0-9a-f]{16}$", "0x..") + " " + c.getSimpleName().replaceAll("0x[0-9a-f]{16}$", "0x..") + " " + c.getPackageName() + " " + c.isHidden() + c.isSynthetic()
                + c.isAnonymousClass() + " " + found + " " + (c.getClassLoader() == Surroundings.class.getClassLoader());
    }

    private static class OwnFile extends java.io.File {
        OwnFile(String name) {
            super(name);
        }

        @Override
        public long length() {
            return super.length() + 100;
        }
    }

    /** A File of the program's own class. */
    public static Object ownFile() throws IOException {
        java.nio.file.Path there = java.nio.file.Files.writeString(java.nio.file.Files.createTempFile("own", "file"), "hi");
        java.io.File f = new OwnFile(there.toString());
        String s = f.exists() + " " + f.length() + " " + f.isFile() + " " + f.canRead() + " " + f.delete() + " " + f.exists() + " " + f.length();
        return s + " " + new OwnFile(there + "/none").mkdir();
    }

    /** A program's own class found again as a file, by the directory that its URL names. */
    public static Object ownDirectory() throws Exception {
        String self = Surroundings.class.getResource("Surroundings.class").toString();
        java.net.URL directory = new java.net.URL(self.substring(0, self.length() - "probe/life/Surroundings.class".length()));
        java.io.File f = new java.io.File(directory.getPath(), "probe/life/Surroundings.class");
        java.net.URL found = new java.net.URLClassLoader(new java.net.URL[] {directory}, null).getResource("probe/life/Surroundings.class");
        return f.exists() + " " + (f.length() > 1000) + " " + new java.io.File(directory.getPath(), "probe/life/None.class").exists() + " " + found.toString().equals(self);
    }

    /** The table of the system's properties, changed in each way and read in each. */
    public static Object setProperties() {
        StringBuilder s = new StringBuilder();
        s.append(System.setProperty("own.p", "1")).append(System.getProperty("own.p")).append(Integer.getInteger("own.p")).append(System.getProperties().get("own.p"));
        s.append(System.setProperty("own.p", "2")).append(System.getProperty("own.p", "no")).append(System.clearProperty("own.p")).append(System.getProperty("own.p", "no"));
        System.getProperties().put("own.q", "3");
        s.append(System.getProperty("own.q"));
        System.getProperties().remove("own.q");
        java.util.Properties before = System.getProperties();
        String separator = System.getProperty("path.separator");
        try {
            System.setProperties(new java.util.Properties());
            s.append(System.getProperty("path.separator"));
        } finally {
            System.setProperties(before);
        }
        for (String key : new String[] {null, ""}) {
            try {
                s.append(System.getProperty(key));
            } catch (RuntimeException e) {
                s.append(' ').append(e);
            }
        }
        return s.append(separator.equals(System.getProperty("path.separator"))).toString();
    }

    /** What is asked of a SecureRandom beside random bytes. */
    public static Object seeds() {
        java.security.SecureRandom r = new java.security.SecureRandom();
        r.setSeed(5);
        r.setSeed(new byte[] {1, 2});
        String refused = "";
        try {
            r.generateSeed(-1);
        } catch (IllegalArgumentException e) {
            refused = e.toString();
        }
        return r.generateSeed(5).length + " " + java.security.SecureRandom.getSeed(3).length + " " + r.getAlgorithm() + " " + refused;
    }

    interface Joins extends java.io.Serializable {
        String join(int a, String b);
    }

    /** Lambdas and method references written to a stream and read again. */
    public static Object serializedLambdas() throws Exception {
        long n = 1L << 40;
        String text = "x";
        byte small = 3;
        Joins[] all = {(a, b) -> a + b, (a, b) -> a + b + n + text + small, Surroundings::joined, new Joined(4)::join};
        StringBuilder s = new StringBuilder();
        for (Joins j : all) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (java.io.ObjectOutputStream o = new java.io.ObjectOutputStream(out)) {
                o.writeObject(j);
            }
            Joins again = (Joins) new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(out.toByteArray())).readObject();
            s.append(again != j).append(again.join(1, "b")).append(' ');
        }
        return s.toString();
    }

    static String joined(int a, String b) {
        return b + a;
    }

    record Joined(int times) implements java.io.Serializable {
        String join(int a, String b) {
            return b.repeat(times) + a;
        }
    }

    public static Object arrayHandles() throws Throwable {
        String[] a = {"a", "b"};
        java.lang.invoke.MethodHandles.arrayElementSetter(String[].class).invoke(a, 1, "c");
        return a[1] + (String) java.lang.invoke.MethodHandles.arrayElementGetter(String[].class).invoke(a, 0);
    }

    public static Object holdsLockOfNull() {
        try {
            return Thread.holdsLock(null);
        } catch (NullPointerException e) {
            return "refused";
        }
    }

    public static Object checksums() {
        StringBuilder s = new StringBuilder();
        for (java.util.zip.Checksum c : new java.util.zip.Checksum[] {new java.util.zip.CRC32(), new java.util.zip.Adler32(), new java.util.zip.CRC32C()}) {
            s.append(c.getValue());
            c.update(200);
            s.append(' ').append(c.getValue());
            byte[] b = new byte[7000];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (i * 31);
            }
            c.update(b, 3, 6990);
            s.append(' ').append(c.getValue());
            c.update(java.nio.ByteBuffer.wrap(b, 10, 100));
            s.append(' ').append(c.getValue());
            c.reset();
            c.update("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            s.append(' ').append(c.getValue()).append('\n');
        }
        return s.toString();
    }
}
