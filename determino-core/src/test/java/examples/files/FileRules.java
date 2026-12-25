package examples.files;

import static java.nio.file.StandardOpenOption.*;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import java.util.zip.*;

/**
 * Rules of files, channels and sockets that have one answer: the JVM's on Linux, which {@code FileRulesTest} asks for. Each
 * works in a new directory, whose name is taken out of what it returns.
 */
public class FileRules {
    interface B {
        Object run() throws Throwable;
    }

    static Path d;

    static String t(B b) {
        String s;
        try {
            s = String.valueOf(b.run());
        } catch (Throwable e) {
            s = e.getClass().getSimpleName() + ":" + e.getMessage();
        }
        return (d == null ? s : s.replace(d.toString(), "D")) + ";";
    }

    static B r(Callable<Object> c) {
        return c::call;
    }

    static void dir() throws IOException {
        d = Files.createTempDirectory("x");
    }

    static String ls(Path p) throws IOException {
        try (Stream<Path> s = Files.walk(p)) {
            return s.map(q -> p.relativize(q).toString() + (Files.isDirectory(q) ? "/" : ""))
                    .sorted()
                    .toList()
                    .toString();
        }
    }

    public static String openOptions() throws Exception {
        dir();
        Path f = d.resolve("f");
        return t(() -> Files.readString(f))
                + t(() -> Files.writeString(f, "ab", WRITE))
                + t(() -> Files.writeString(f, "ab", CREATE_NEW))
                + t(() -> Files.writeString(f, "ab", CREATE_NEW))
                + t(() -> Files.writeString(f, "X", WRITE))
                + Files.readString(f)
                + t(() -> Files.writeString(f, "c", APPEND))
                + Files.readString(f)
                + t(() -> Files.writeString(f, "z", CREATE))
                + Files.readString(f)
                + t(() -> Files.writeString(f, "q"))
                + Files.readString(f)
                + t(() -> Files.newByteChannel(f, READ, APPEND))
                + t(() -> Files.newByteChannel(f, APPEND, TRUNCATE_EXISTING))
                + t(() -> Files.newInputStream(f, WRITE))
                + t(() -> Files.newOutputStream(f, READ));
    }

    public static String directories() throws Exception {
        dir();
        Path a = d.resolve("a/b/c");
        return t(() -> Files.createDirectory(a))
                + t(() -> Files.createDirectories(a))
                + t(() -> Files.createDirectories(a))
                + t(() -> Files.createDirectory(a))
                + t(() -> {
                    Files.delete(d.resolve("a"));
                    return 1;
                })
                + ls(d)
                + t(() -> Files.readString(a))
                + t(() -> Files.writeString(a, "x"))
                + t(() -> Files.newDirectoryStream(d.resolve("n")))
                + t(() -> Files.list(Files.writeString(d.resolve("f"), "")).count())
                + t(() -> Files.createDirectories(d.resolve("f/x")))
                + t(() -> Files.createDirectories(d.resolve("f")))
                + t(() -> Files.writeString(d.resolve("f/x"), "x"))
                + t(() -> Files.writeString(d.resolve("no/x"), "x"));
    }

    public static String throughAFile() throws Exception {
        dir();
        Path f = Files.writeString(d.resolve("f"), "1"), x = f.resolve("x"), y = x.resolve("y");
        return t(() -> Files.readString(x))
                + t(() -> Files.newInputStream(x))
                + t(() -> Files.newOutputStream(x))
                + t(() -> Files.createDirectory(x))
                + t(() -> Files.createFile(x))
                + t(() -> Files.size(x))
                + t(() -> Files.getLastModifiedTime(x))
                + t(() -> Files.list(x))
                + t(() -> Files.exists(x))
                + t(() -> Files.copy(x, y))
                + t(() -> Files.copy(f, x))
                + t(() -> Files.move(f, y))
                + t(() -> Files.move(f, d.resolve("no/x")))
                + t(() -> new FileInputStream(x.toFile()))
                + t(() -> new FileOutputStream(x.toFile()))
                + t(() -> new RandomAccessFile(x.toFile(), "rw"))
                + t(() -> x.toFile().createNewFile())
                + x.toFile().mkdirs()
                + x.toFile().exists()
                + t(() -> Files.newByteChannel(x));
    }

    public static String uris() {
        StringBuilder s = new StringBuilder("/");
        for (char c = 32; c < 127; c++) {
            s.append(c);
        }
        return Path.of(s.toString()).toUri() + " " + new File(s.toString()).toURI()
                + Path.of(URI.create("file:///a%20b")) + Path.of("/").toUri();
    }

    public static String emptyWrites() throws Exception {
        dir();
        File f = d.resolve("f").toFile();
        FileOutputStream o = new FileOutputStream(f);
        o.close();
        FileInputStream i = new FileInputStream(f);
        i.close();
        RandomAccessFile r = new RandomAccessFile(f, "rw");
        r.close();
        return t(() -> {
                    o.write(new byte[0]);
                    return 1;
                })
                + t(() -> i.read(new byte[0]))
                + t(() -> r.read(new byte[0]))
                + t(() -> {
                    r.write(new byte[0]);
                    return 1;
                })
                + t(() -> r.length())
                + t(() -> r.getFilePointer());
    }

    public static String noName() {
        File e = new File("");
        return e.exists() + "" + e.isDirectory() + (e.list() == null)
                + e.getAbsoluteFile().isDirectory();
    }

    public static String badTransfers() throws Exception {
        dir();
        Path a = Files.writeString(d.resolve("a"), "abcdef");
        try (FileChannel x = FileChannel.open(a);
                FileChannel y = FileChannel.open(d.resolve("b"), CREATE, WRITE, READ)) {
            return x.transferTo(2, 100, y) + "" + y.position() + x.position() + y.transferFrom(x, 1, 2) + x.position()
                    + x.transferTo(9, 1, y) + t(() -> x.transferTo(-1, 1, y)) + t(() -> x.transferTo(0, -1, y))
                    + t(() -> y.transferFrom(x, -1, 1)) + t(() -> y.transferFrom(x, 0, -1))
                    + t(() -> y.transferTo(0, 1, x)) + x.transferTo(0, 0, y);
        }
    }

    public static String deleting() throws Exception {
        dir();
        Path f = Files.writeString(d.resolve("f"), "1"), g = Files.createDirectory(d.resolve("g"));
        Files.writeString(g.resolve("h"), "2");
        return t(() -> {
                    Files.delete(g);
                    return 1;
                })
                + t(() -> Files.deleteIfExists(g))
                + t(() -> {
                    Files.delete(d.resolve("n"));
                    return 1;
                })
                + t(() -> Files.deleteIfExists(d.resolve("n")))
                + t(() -> Files.deleteIfExists(f))
                + g.toFile().delete()
                + new File(d.toFile(), "n").delete()
                + ls(d);
    }

    public static String copyMove() throws Exception {
        dir();
        Path f = Files.writeString(d.resolve("f"), "1"),
                g = Files.writeString(d.resolve("g"), "2"),
                s = Files.createDirectory(d.resolve("s"));
        Files.writeString(s.resolve("i"), "3");
        return t(() -> Files.copy(f, g))
                + t(() -> Files.copy(f, g, StandardCopyOption.REPLACE_EXISTING))
                + Files.readString(g)
                + t(() -> Files.copy(s, d.resolve("s2")))
                + t(() -> Files.copy(f, s, StandardCopyOption.REPLACE_EXISTING))
                + t(() -> Files.move(f, g))
                + t(() -> Files.move(f, s, StandardCopyOption.REPLACE_EXISTING))
                + t(() -> Files.move(s, d.resolve("s3")))
                + t(() -> Files.move(f, d.resolve("s3/f"), StandardCopyOption.ATOMIC_MOVE))
                + t(() -> Files.move(d.resolve("s3"), d.resolve("s3/in")))
                + t(() -> Files.copy(f, f))
                + t(() -> Files.move(g, g))
                + t(() -> Files.move(d.resolve("n"), g))
                + t(() -> Files.copy(g, d.resolve("k"), StandardCopyOption.ATOMIC_MOVE))
                + ls(d);
    }

    public static String renameFile() throws Exception {
        dir();
        File f = Files.writeString(d.resolve("f"), "1").toFile(),
                g = Files.writeString(d.resolve("g"), "2").toFile();
        File s = new File(d.toFile(), "s");
        s.mkdir();
        return "" + f.renameTo(g) + f.exists() + Files.readString(g.toPath()) + g.renameTo(s)
                + new File(d.toFile(), "zz").renameTo(g) + s.renameTo(g) + s.mkdir() + new File(s, "a/b").mkdir()
                + new File(s, "a/b").mkdirs() + Arrays.toString(s.list()) + s.length() / 1000000 + g.length()
                + new File("").exists() + t(() -> new File(d.toFile(), "no/x").createNewFile()) + g.createNewFile()
                + Arrays.toString(g.list());
    }

    public static String attributes() throws Exception {
        dir();
        Path f = Files.writeString(d.resolve("f"), "123");
        Files.setLastModifiedTime(f, FileTime.fromMillis(12345678));
        var a = Files.readAttributes(f, BasicFileAttributes.class);
        return a.size() + "" + a.lastModifiedTime() + a.isRegularFile() + a.isDirectory() + a.isOther()
                + f.toFile().lastModified()
                + t(() -> Files.size(d.resolve("n"))) + t(() -> Files.getLastModifiedTime(d.resolve("n")))
                + f.toFile().setLastModified(5000) + Files.getLastModifiedTime(f) + Files.isHidden(d.resolve(".h"));
    }

    public static String randomAccess() throws Exception {
        dir();
        File f = d.resolve("r").toFile();
        String s = t(() -> new RandomAccessFile(f, "r")) + t(() -> new RandomAccessFile(f, "x"));
        try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
            r.writeInt(7);
            r.seek(10);
            r.write(1);
            s += r.length() + " " + r.getFilePointer();
            r.seek(2);
            s += r.readShort() + "" + r.read();
            r.setLength(3);
            s += r.getFilePointer() + " " + r.length() + t(() -> r.read())
                    + t(() -> {
                        r.readInt();
                        return 1;
                    })
                    + t(() -> {
                        r.seek(-1);
                        return 1;
                    })
                    + t(() -> {
                        r.setLength(-1);
                        return 1;
                    })
                    + r.skipBytes(100) + r.getFilePointer();
            r.seek(50);
            s += r.read() + "" + r.length();
        }
        return s + Arrays.toString(Files.readAllBytes(f.toPath()));
    }

    public static String closedStreams() throws Exception {
        dir();
        Path f = Files.writeString(d.resolve("f"), "123");
        FileInputStream i = new FileInputStream(f.toFile());
        int av = i.available();
        i.close();
        i.close();
        FileOutputStream o = new FileOutputStream(f.toFile(), true);
        o.close();
        FileChannel c = FileChannel.open(f);
        c.close();
        Reader r = new FileReader(f.toFile());
        r.close();
        return av
                + t(() -> i.read())
                + t(() -> i.available())
                + t(() -> {
                    o.write(1);
                    return 1;
                })
                + t(() -> c.size())
                + t(() -> r.read())
                + t(() -> {
                    o.write(new byte[0]);
                    return 1;
                });
    }

    public static String channels() throws Exception {
        dir();
        Path f = d.resolve("f");
        String s = "";
        try (FileChannel c = FileChannel.open(f, CREATE, READ, WRITE)) {
            s += c.write(ByteBuffer.wrap("hello".getBytes())) + "" + c.position() + c.size()
                    + c.write(ByteBuffer.wrap("J".getBytes()), 0) + c.position()
                    + c.write(ByteBuffer.wrap("!".getBytes()), 7) + c.size();
            ByteBuffer b = ByteBuffer.allocate(20);
            s += c.read(b) + "" + c.read(b, 0) + c.read(b, 100) + c.read(ByteBuffer.allocate(0))
                    + Arrays.toString(Arrays.copyOf(b.array(), 12));
            c.position(20);
            s += c.read(ByteBuffer.allocate(1)) + "" + c.size() + c.truncate(4).position() + c.size()
                    + t(() -> c.position(-1)) + t(() -> c.read(ByteBuffer.allocate(1), -1)) + t(() -> c.truncate(-1))
                    + c.isOpen() + t(() -> c.read(ByteBuffer.allocate(1).asReadOnlyBuffer()));
            var k = c.lock();
            s += k.isValid() + "" + k.isShared() + t(() -> c.tryLock());
            k.release();
            s += k.isValid();
        }
        try (FileChannel c = FileChannel.open(f, READ)) {
            s += t(() -> c.write(ByteBuffer.allocate(1))) + t(() -> c.truncate(0)) + t(() -> c.tryLock());
        }
        try (FileChannel c = FileChannel.open(f, APPEND)) {
            s += c.position()
                    + t(() -> c.read(ByteBuffer.allocate(1)))
                    + c.write(ByteBuffer.wrap("z".getBytes()))
                    + c.position();
        }
        return s + Files.readString(f);
    }

    public static String mapped() throws Exception {
        dir();
        Path f = Files.writeString(d.resolve("f"), "abcdef");
        try (FileChannel c = FileChannel.open(f, READ, WRITE)) {
            MappedByteBuffer m = c.map(FileChannel.MapMode.READ_WRITE, 1, 3);
            m.put(0, (byte) 'X');
            m.force();
            MappedByteBuffer p = c.map(FileChannel.MapMode.PRIVATE, 0, 6);
            p.put(0, (byte) 'P');
            String s = Files.readString(f)
                    + (char) p.get(1)
                    + m.capacity()
                    + m.isDirect()
                    + t(() -> c.map(FileChannel.MapMode.READ_ONLY, 0, 2).put((byte) 1));
            MappedByteBuffer g = c.map(FileChannel.MapMode.READ_WRITE, 0, 9);
            return s + c.size() + g.get(8) + t(() -> c.map(FileChannel.MapMode.READ_ONLY, -1, 2));
        }
    }

    public static String walking() throws Exception {
        dir();
        Files.createDirectories(d.resolve("b/c"));
        Files.writeString(d.resolve("a"), "1");
        Files.writeString(d.resolve("b/z"), "1");
        Files.writeString(d.resolve("b/c/y"), "1");
        StringBuilder s = new StringBuilder();
        try (var st = Files.newDirectoryStream(d, "{a,b*}")) {
            var l = new TreeSet<String>();
            st.forEach(p -> l.add(p.getFileName().toString()));
            s.append(l);
            s.append(t(() -> st.iterator()));
        }
        try (var f = Files.find(d, 2, (p, q) -> q.isRegularFile())) {
            s.append(f.map(p -> d.relativize(p).toString()).sorted().toList());
        }
        int[] n = new int[4];
        Files.walkFileTree(d, new SimpleFileVisitor<>() {
            public FileVisitResult preVisitDirectory(Path p, BasicFileAttributes a) {
                n[0]++;
                return p.endsWith("c") ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            public FileVisitResult visitFile(Path p, BasicFileAttributes a) {
                n[1]++;
                return FileVisitResult.CONTINUE;
            }

            public FileVisitResult postVisitDirectory(Path p, IOException e) {
                n[2]++;
                return FileVisitResult.CONTINUE;
            }

            public FileVisitResult visitFileFailed(Path p, IOException e) {
                n[3]++;
                return FileVisitResult.CONTINUE;
            }
        });
        return s + Arrays.toString(n) + t(() -> Files.walk(d.resolve("n")));
    }

    public static String paths() throws Exception {
        Path p = Path.of("a/../b/./c");
        return p.normalize() + " " + p.getNameCount() + p.subpath(1, 3)
                + p.toAbsolutePath().isAbsolute() + Path.of("/a/b").relativize(Path.of("/a/c/d"))
                + Path.of("/x").resolve("/y") + Path.of("a").resolveSibling("b")
                + Path.of("").toAbsolutePath().equals(Path.of(System.getProperty("user.dir")))
                + t(() -> Path.of("a\0b")) + new File("a//b/").getPath()
                + new File("a/../b").getCanonicalFile().getName() + new File("/a", "b").toURI()
                + Path.of("/a b").toUri() + t(() -> Path.of(URI.create("http://x")))
                + t(() -> FileSystems.getDefault()
                        .getPathMatcher("glob:*.{java,c}")
                        .matches(Path.of("x.c")));
    }

    public static String charsets() throws Exception {
        dir();
        Path f = d.resolve("f");
        Files.write(f, new byte[] {(byte) 0xff, 65, 10});
        return t(() -> Files.readString(f))
                + t(() -> Files.readAllLines(f))
                + t(() -> new BufferedReader(new FileReader(f.toFile()))
                        .readLine()
                        .length())
                + t(() -> Files.readString(f, StandardCharsets.ISO_8859_1).length())
                + t(() -> Files.writeString(f, "\u00e9", StandardCharsets.US_ASCII))
                + t(() -> Files.lines(Files.write(f, List.of("a", "b"))).toList())
                + Charset.defaultCharset();
    }

    public static String scannerPrint() throws Exception {
        dir();
        File f = d.resolve("p").toFile();
        try (PrintWriter w = new PrintWriter(f)) {
            w.printf("%d %s%n", 4, "x");
            w.println(2.5);
        }
        try (Scanner s = new Scanner(f)) {
            return s.nextInt() + s.next() + s.nextDouble() + s.hasNext();
        }
    }

    public static String sockets() throws Exception {
        try (ServerSocket ss = new ServerSocket(0)) {
            Socket c = new Socket("localhost", ss.getLocalPort());
            Socket s = ss.accept();
            c.getOutputStream().write("abc".getBytes());
            byte[] b = new byte[10];
            int n = 0;
            while (n < 3) n += s.getInputStream().read(b, n, 10 - n);
            s.setSoTimeout(1);
            String r = n + "" + t(() -> s.getInputStream().read());
            c.shutdownOutput();
            r += s.getInputStream().read()
                    + t(() -> {
                        c.getOutputStream().write(1);
                        return 1;
                    })
                    + c.isOutputShutdown()
                    + c.isInputShutdown()
                    + c.isConnected()
                    + c.isBound()
                    + c.isClosed();
            s.close();
            r += s.isClosed() + "" + s.isConnected() + c.getInputStream().read() + t(() -> s.getInputStream())
                    + t(() -> s.getOutputStream())
                    + t(() -> {
                        s.setSoTimeout(1);
                        return 1;
                    });
            c.close();
            return r
                    + t(() -> {
                        c.getInputStream();
                        return 1;
                    })
                    + c.getPort() / 100000
                    + ss.isBound();
        }
    }

    public static String nioSockets() throws Exception {
        try (ServerSocketChannel ss = ServerSocketChannel.open()) {
            ss.bind(new InetSocketAddress("localhost", 0));
            ss.configureBlocking(false);
            String r = "" + ss.accept();
            SocketChannel c = SocketChannel.open();
            r += t(() -> c.read(ByteBuffer.allocate(1))) + c.isConnected() + c.connect(ss.getLocalAddress());
            ss.configureBlocking(true);
            SocketChannel s = ss.accept();
            s.configureBlocking(false);
            r += s.read(ByteBuffer.allocate(4)) + "" + t(() -> c.connect(ss.getLocalAddress()));
            c.write(ByteBuffer.wrap(new byte[] {1, 2}));
            Selector q = Selector.open();
            var k = s.register(q, SelectionKey.OP_READ);
            r += q.select() + "" + k.isReadable() + k.interestOps() + q.keys().size();
            ByteBuffer b = ByteBuffer.allocate(4);
            r += s.read(b) + "" + q.selectNow() + q.selectedKeys().size();
            q.selectedKeys().clear();
            r += q.selectNow() + "" + q.select(1);
            c.close();
            r += q.select() + "" + s.read(b);
            k.cancel();
            r += k.isValid() + "" + q.keys().size() + q.selectNow() + q.keys().size() + t(() -> c.write(b))
                    + t(() -> s.register(q, SelectionKey.OP_ACCEPT));
            q.close();
            return r
                    + t(() -> q.select())
                    + t(() -> {
                        s.configureBlocking(true);
                        return s.isBlocking();
                    });
        }
    }

    public static String datagrams() throws Exception {
        try (DatagramSocket a = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                DatagramSocket b = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            a.send(new DatagramPacket(new byte[] {1, 2, 3}, 3, b.getLocalSocketAddress()));
            DatagramPacket p = new DatagramPacket(new byte[2], 2);
            b.receive(p);
            String s = p.getLength() + "" + (p.getPort() == a.getLocalPort()) + a.isConnected();
            b.setSoTimeout(1);
            s += t(() -> {
                b.receive(p);
                return 1;
            });
            b.close();
            return s
                    + t(() -> {
                        b.receive(p);
                        return 1;
                    })
                    + b.getLocalPort()
                    + t(() -> {
                        a.send(new DatagramPacket(new byte[1], 1));
                        return 1;
                    });
        }
    }

    public static String addresses() throws Exception {
        return InetAddress.getByName("127.0.0.1") + "" + InetAddress.getByName("::1") + InetAddress.getLoopbackAddress()
                + InetAddress.getByAddress(new byte[] {10, 0, 0, 1}) + t(() -> InetAddress.getByAddress(new byte[3]))
                + t(() -> InetAddress.getByName("no.invalid")) + new InetSocketAddress("no.invalid", 5).isUnresolved()
                + InetSocketAddress.createUnresolved("h", 1)
                + InetAddress.getByName("127.0.0.1").isLoopbackAddress() + t(() -> InetAddress.getByName("1.2.3.4.5"))
                + new InetSocketAddress(8);
    }

    public static String pipes() throws Exception {
        PipedInputStream i = new PipedInputStream(4);
        PipedOutputStream o = new PipedOutputStream(i);
        o.write(1);
        String s = i.available() + t(() -> new PipedInputStream().read()) + t(() -> new PipedOutputStream(i));
        o.close();
        s += i.read() + "" + i.read();
        Pipe p = Pipe.open();
        p.sink().write(ByteBuffer.wrap(new byte[] {5}));
        ByteBuffer b = ByteBuffer.allocate(3);
        s += p.source().read(b);
        p.sink().close();
        return s + p.source().read(b);
    }

    public static String serial() throws Exception {
        dir();
        File f = d.resolve("s").toFile();
        try (ObjectOutputStream o = new ObjectOutputStream(new FileOutputStream(f))) {
            o.writeObject(new ArrayList<>(List.of("a", 1)));
        }
        try (ObjectInputStream i = new ObjectInputStream(new FileInputStream(f))) {
            return i.readObject() + t(() -> i.readObject());
        }
    }

    public static String async() throws Exception {
        dir();
        Path f = d.resolve("f");
        try (AsynchronousFileChannel c = AsynchronousFileChannel.open(f, CREATE, READ, WRITE)) {
            int w = c.write(ByteBuffer.wrap("abc".getBytes()), 1).get();
            ByteBuffer b = ByteBuffer.allocate(9);
            return w + "" + c.read(b, 0).get() + c.size()
                    + c.read(ByteBuffer.allocate(1), 50).get() + t(() -> c.read(b, -1)) + Arrays.toString(b.array());
        }
    }

    /** Every call on a path that goes on through a file, where some say no such file and some "Not a directory". */
    public static String everyCallThroughAFile() throws Exception {
        dir();
        Path f = Files.writeString(d.resolve("f"), "1"), x = f.resolve("x"), y = x.resolve("y"), g = d.resolve("g");
        File xf = x.toFile();
        return t(() -> Files.size(x))
                + t(() -> Files.size(y))
                + t(() -> Files.readAttributes(x, BasicFileAttributes.class))
                + t(() -> Files.getLastModifiedTime(x))
                + t(() -> Files.setLastModifiedTime(x, FileTime.fromMillis(0)))
                + t(() -> Files.exists(x))
                + t(() -> Files.notExists(x))
                + t(() -> Files.notExists(d.resolve("no")))
                + t(() -> Files.notExists(d.resolve("no/x")))
                + t(() -> Files.isDirectory(x))
                + t(() -> Files.isReadable(x))
                + t(() -> Files.readAllBytes(x))
                + t(() -> Files.writeString(x, ""))
                + t(() -> Files.createFile(x))
                + t(() -> Files.createDirectory(x))
                + t(() -> Files.createDirectory(y))
                + t(() -> Files.createDirectories(x))
                + t(() -> Files.createDirectories(y))
                + t(() -> {
                    Files.delete(x);
                    return "";
                })
                + t(() -> Files.deleteIfExists(x))
                + t(() -> Files.deleteIfExists(d.resolve("no/x")))
                + t(() -> x.toRealPath())
                + t(() -> d.resolve("no/x").toRealPath())
                + t(() -> Files.newDirectoryStream(x))
                + t(() -> Files.list(x))
                + t(() -> Files.walk(x).count())
                + t(() -> Files.copy(x, g))
                + t(() -> Files.copy(f, x))
                + t(() -> Files.copy(f, x, StandardCopyOption.REPLACE_EXISTING))
                + t(() -> Files.move(x, g))
                + t(() -> Files.move(f, x))
                + t(() -> Files.move(f, x, StandardCopyOption.REPLACE_EXISTING))
                + t(() -> Files.isSameFile(f, x))
                + t(() -> FileChannel.open(x, READ))
                + t(() -> FileChannel.open(x, WRITE, CREATE))
                + t(() -> new FileInputStream(xf))
                + t(() -> new FileOutputStream(xf))
                + t(() -> new RandomAccessFile(xf, "r"))
                + t(() -> new RandomAccessFile(xf, "rw"))
                + t(() -> xf.createNewFile())
                + t(() -> xf.getCanonicalFile())
                + xf.exists()
                + xf.length()
                + xf.mkdirs()
                + xf.delete()
                + xf.renameTo(g.toFile())
                + Arrays.toString(xf.list());
    }
}
