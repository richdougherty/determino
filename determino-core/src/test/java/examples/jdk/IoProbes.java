package examples.jdk;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import java.util.zip.*;
import java.util.jar.*;

/** I/O, NIO and networking. One probe per run: {@code args[0]} names it. */
public class IoProbes {
    interface C { Object call() throws Exception; }

    static String tidy(String m) {
        String s = m.replace('\n', '|').replaceAll("0x[0-9a-f]+", "0xH").replaceAll("@[0-9a-f]+", "@H");
        return s.substring(0, Math.min(600, s.length()));
    }

    static void p(String name, C c) throws Exception {
        try {
            System.out.println(name + "=" + tidy(String.valueOf(c.call())));
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            System.out.println(name + "=THREW " + t.getClass().getSimpleName() + (m == null || m.isBlank() ? "" : ": " + tidy(m)));
        }
    }

    static String r(C c) throws Exception {
        try {
            return String.valueOf(c.call());
        } catch (Throwable t) {
            return "THREW " + t.getClass().getSimpleName();
        }
    }

    static final Path HOME = Path.of(System.getProperty("user.home"));

    public static void main(String[] a) throws Exception {
        switch (a[0]) {
            case "io.streams" -> p("streams", () -> {
                byte[] data = "hello world".getBytes(StandardCharsets.UTF_8);
                ByteArrayInputStream in = new ByteArrayInputStream(data);
                BufferedInputStream bis = new BufferedInputStream(new ByteArrayInputStream(data), 4);
                bis.mark(10);
                bis.read();
                bis.reset();
                PushbackInputStream pb = new PushbackInputStream(new ByteArrayInputStream(new byte[] {1, 2, 3}), 1);
                int first = pb.read();
                pb.unread(first);
                DataOutputStream dos = new DataOutputStream(new ByteArrayOutputStream());
                ByteArrayOutputStream dab = new ByteArrayOutputStream();
                DataOutputStream d = new DataOutputStream(dab);
                d.writeInt(258);
                d.writeUTF("hi");
                d.writeDouble(1.5);
                DataInputStream di = new DataInputStream(new ByteArrayInputStream(dab.toByteArray()));
                SequenceInputStream seq = new SequenceInputStream(Collections.enumeration(List.of(new ByteArrayInputStream(new byte[] {7}), new ByteArrayInputStream(new byte[] {8}))));
                return in.read() + "|" + bis.read() + "|" + pb.read() + "|" + di.readInt() + "|" + di.readUTF() + "|" + di.readDouble() + "|" + seq.read() + seq.read() + "|" + (in.readAllBytes().length == 0);
            });
            case "io.readers" -> p("readers", () -> {
                String s = "line1\nline2\n";
                BufferedReader br = new BufferedReader(new StringReader(s));
                CharArrayWriter cw = new CharArrayWriter();
                PrintWriter pw = new PrintWriter(cw);
                pw.printf(Locale.US, "%s=%d%n", "x", 1);
                pw.flush();
                StringWriter sw = new StringWriter();
                new StringReader("abc").transferTo(sw);
                InputStreamReader isr = new InputStreamReader(new ByteArrayInputStream("é".getBytes(StandardCharsets.ISO_8859_1)), StandardCharsets.ISO_8859_1);
                Stream<String> lines = new BufferedReader(new StringReader(s)).lines();
                return br.readLine() + "|" + br.readLine() + "|" + (br.readLine() == null) + "|" + cw.toString().trim() + "|" + sw + "|" + (char) isr.read() + "|" + lines.count() + "|" + new BufferedReader(new StringReader("ab")).read() + "|" + (int) new StringReader("x").skip(1) + "|" + (new PushbackReader(new StringReader("q"), 1).read() == 'q');
            });
            case "io.fileApi" -> p("fileApi", () -> {
                File dir = new File(HOME.toFile(), "probe");
                boolean made = dir.mkdirs();
                File f = new File(dir, "f.txt");
                try (FileWriter w = new FileWriter(f)) { w.write("abc"); }
                File renamed = new File(dir, "g.txt");
                boolean rn = f.renameTo(renamed);
                String[] listed = dir.list();
                boolean canonical = renamed.getCanonicalPath().startsWith("/home/guest/probe");
                boolean del = renamed.delete();
                boolean dirDel = dir.delete();
                return made + "|" + rn + "|" + Arrays.toString(listed) + "|" + renamed.length() + "|" + canonical + "|" + del + "|" + dirDel + "|" + (new File("/nope").exists() == false) + "|" + new File("a/../b").getPath() + "|" + (new File("/").isDirectory()) + "|" + File.createTempFile("t", ".tmp").getName().startsWith("t") + "|" + new File(HOME.toFile(), "probe").exists();
            });
            case "io.fileStreams" -> p("fileStreams", () -> {
                Path f = HOME.resolve("fs.bin");
                try (FileOutputStream out = new FileOutputStream(f.toFile())) { out.write(new byte[] {1, 2, 3, 4}); out.write(9); }
                byte[] all;
                try (FileInputStream in = new FileInputStream(f.toFile())) { all = in.readAllBytes(); }
                boolean eof;
                int skipped;
                try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "rw")) {
                    skipped = (int) raf.skipBytes(1);
                    raf.seek(3);
                    raf.write(7);
                    raf.writeUTF("u");
                    eof = raf.read() == -1;
                    raf.seek(0);
                    raf.writeChar('c');
                }
                long len = Files.size(f);
                try (FileReader fr = new FileReader(f.toFile())) { int c = fr.read(); len += c == 'c' ? 0 : 1000; }
                return Arrays.toString(all) + "|" + skipped + "|" + eof + "|" + len + "|" + Arrays.toString(Files.readAllBytes(f));
            });
            case "io.exceptions" -> p("exceptions", () -> {
                StringBuilder sb = new StringBuilder();
                try { new FileInputStream("/no/such/file"); } catch (IOException e) { sb.append(e.getClass().getSimpleName()).append(':').append(e.getMessage()).append(' '); }
                try { Files.readAllBytes(Path.of("/no/such/file")); } catch (IOException e) { sb.append(e.getClass().getSimpleName()).append(' '); }
                try { Files.readString(HOME.resolve("fs.bin"), StandardCharsets.ISO_8859_1); } catch (Exception e) { sb.append(e.getClass().getSimpleName()).append(' '); }
                try { new FileInputStream(HOME.toFile()); } catch (IOException e) { sb.append(e.getClass().getSimpleName()).append(' '); }
                try { new FileOutputStream("/no/such/dir/x"); } catch (IOException e) { sb.append(e.getClass().getSimpleName()).append(' '); }
                try (DataInputStream di = new DataInputStream(new ByteArrayInputStream(new byte[1]))) { di.readInt(); } catch (EOFException e) { sb.append(e.getClass().getSimpleName()).append(' '); }
                try { new FileReader("/no/such/file"); } catch (IOException e) { sb.append(e.getClass().getSimpleName()).append(' '); }
                try (InputStream in = new FileInputStream("/dev/null")) { in.close(); in.read(); } catch (IOException e) { sb.append(e.getClass().getSimpleName()).append(' '); }
                return sb.toString().trim();
            });
            case "nio.buffers" -> p("buffers", () -> {
                ByteBuffer b = ByteBuffer.allocate(8);
                b.putInt(0x01020304);
                b.put((byte) 5);
                b.flip();
                int i = b.getInt();
                ByteBuffer little = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
                little.putInt(0x01020304);
                little.flip();
                byte firstLittle = little.get();
                CharBuffer cb = CharBuffer.wrap("hi");
                ByteBuffer encoded = StandardCharsets.UTF_8.encode(cb);
                CharBuffer decoded = StandardCharsets.UTF_8.decode(encoded);
                ByteBuffer direct = ByteBuffer.allocateDirect(4);
                direct.putInt(7);
                direct.flip();
                ByteBuffer slice = b.slice(1, 2);
                ByteBuffer dup = b.duplicate();
                ByteBuffer ro = b.asReadOnlyBuffer();
                boolean roThrows = r(() -> { ro.put((byte) 1); return "put"; }).startsWith("THREW");
                b.compact();
                return Integer.toHexString(i) + "|" + firstLittle + "|" + decoded + "|" + direct.getInt() + "|" + (slice.capacity() == 2) + "|" + (dup != b) + "|" + roThrows + "|" + b.position() + "|" + b.limit() + "|" + r(() -> { ByteBuffer u = ByteBuffer.allocate(1); u.put((byte) 1); u.put((byte) 2); return "ok"; });
            });
            case "nio.charset" -> p("charset", () -> {
                Charset utf8 = Charset.forName("UTF-8");
                CharsetDecoder dec = utf8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
                String strict = r(() -> dec.decode(ByteBuffer.wrap(new byte[] {(byte) 0xc3, (byte) 0x28})).toString());
                CharsetDecoder lenient = utf8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE);
                String replaced = lenient.decode(ByteBuffer.wrap(new byte[] {(byte) 0xc3, (byte) 0x28})).toString();
                return utf8.name() + "|" + Charset.isSupported("ISO-8859-1") + "|" + Charset.availableCharsets().containsKey("UTF-16") + "|" + strict.startsWith("THREW") + "|" + ((int) replaced.charAt(0)) + "|" + new String(new byte[] {(byte) 0xe9}, StandardCharsets.ISO_8859_1).equals(String.valueOf((char) 0xe9)) + "|" + utf8.aliases().size() + "|" + (Charset.defaultCharset() == StandardCharsets.UTF_8) + "|" + utf8.newEncoder().canEncode("a") + "|" + StandardCharsets.US_ASCII.newEncoder().canEncode("é");
            });
            case "nio.files" -> p("files", () -> {
                Path d = HOME.resolve("nt");
                Files.createDirectories(d.resolve("a/b"));
                Files.writeString(d.resolve("a/b/c.txt"), "c");
                Files.writeString(d.resolve("a/x.txt"), "xx");
                Files.writeString(d.resolve("top.txt"), "t");
                List<String> walked = new ArrayList<>();
                Files.walkFileTree(d, new SimpleFileVisitor<>() {
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes at) { walked.add("+" + dir.getFileName()); return FileVisitResult.CONTINUE; }
                    public FileVisitResult visitFile(Path file, BasicFileAttributes at) { walked.add(file.getFileName().toString()); return FileVisitResult.CONTINUE; }
                });
                BasicFileAttributes at = Files.readAttributes(d.resolve("top.txt"), BasicFileAttributes.class);
                Files.copy(d.resolve("top.txt"), d.resolve("copy.txt"), StandardCopyOption.REPLACE_EXISTING);
                Files.move(d.resolve("copy.txt"), d.resolve("moved.txt"), StandardCopyOption.ATOMIC_MOVE);
                List<Path> globs;
                try (Stream<Path> g = Files.find(d, 3, (path, attrs) -> path.getFileName().toString().endsWith(".txt"))) { globs = g.sorted().toList(); }
                DirectoryStream<Path> ds = Files.newDirectoryStream(d.resolve("a"), "*.txt");
                List<String> dsNames = new ArrayList<>();
                for (Path x : ds) dsNames.add(x.getFileName().toString());
                FileTime t = Files.getLastModifiedTime(d.resolve("moved.txt"));
                Files.setLastModifiedTime(d.resolve("moved.txt"), FileTime.fromMillis(123456789L));
                long sizeAfter = Files.size(d.resolve("moved.txt"));
                boolean same = Files.isSameFile(d.resolve("moved.txt"), d.resolve("moved.txt"));
                boolean deletedDir = r(() -> Files.deleteIfExists(d.resolve("a"))).startsWith("THREW");
                Path tmpd = Files.createTempDirectory(d, "tmp");
                Object store = "skipped";
                Object owner = "skipped";
                Object perms = "skipped";
                Object symlink = "skipped";
                return String.join(",", walked) + "|" + at.isDirectory() + "|" + at.size() + "|" + globs.size() + "|" + dsNames + "|" + (t != null) + "|" + sizeAfter + "|" + same + "|" + deletedDir + "|" + (tmpd.getFileName().toString().startsWith("tmp")) + "|" + store + "|" + owner + "|" + perms + "|" + Files.exists(d.resolve("a/x.txt")) + "|" + Files.isDirectory(d.resolve("a/b")) + "|" + r(() -> Files.isSymbolicLink(d.resolve("link"))) + "|" + (Files.readAllLines(d.resolve("a/x.txt")).get(0));
            });
            case "nio.channels" -> p("channels", () -> {
                Path f = HOME.resolve("ch.bin");
                try (FileChannel ch = FileChannel.open(f, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ)) {
                    ch.write(ByteBuffer.wrap("hello".getBytes()));
                    ch.position(1);
                    ByteBuffer one = ByteBuffer.allocate(1);
                    ch.read(one);
                    one.flip();
                    MappedByteBuffer mapped;
                    String mappedResult;
                    try { mapped = ch.map(FileChannel.MapMode.READ_WRITE, 0, 5); mapped.put(0, (byte) 'H'); mappedResult = "mapped"; } catch (Exception e) { mappedResult = e.getClass().getSimpleName(); }
                    FileLock lock = ch.lock();
                    boolean locked = lock.isValid();
                    lock.release();
                    ch.truncate(4);
                    long transferred;
                    try (FileChannel other = FileChannel.open(HOME.resolve("ch2.bin"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) { ch.position(0); transferred = ch.transferTo(0, 2, other); }
                    return one.get(0) + "|" + mappedResult + "|" + locked + "|" + ch.size() + "|" + transferred + "|" + Files.readString(HOME.resolve("ch2.bin")) + "|" + ch.read(ByteBuffer.allocate(1), 10) + "|" + (ch.isOpen());
                }
            });
            case "nio.async" -> p("async", () -> {
                Path f = HOME.resolve("async.txt");
                Files.writeString(f, "async data");
                AsynchronousFileChannel ch = AsynchronousFileChannel.open(f, StandardOpenOption.READ);
                ByteBuffer buf = ByteBuffer.allocate(5);
                Future<Integer> read = ch.read(buf, 0);
                int n = read.get(1, TimeUnit.SECONDS);
                buf.flip();
                ch.close();
                AsynchronousChannelGroup group = AsynchronousChannelGroup.withFixedThreadPool(1, r -> new Thread(r, "async"));
                group.shutdown();
                return n + "|" + StandardCharsets.UTF_8.decode(buf) + "|" + group.isShutdown();
            });
            // Refused as the service is made, on every host (HostCalls). Without that, macOS's PollingWatchService,
            // plain Java, would be refused only at register, where it reads the host's disk.
            case "nio.watch" -> p("watch", () -> r(() -> {
                Path dir = Files.createDirectories(HOME.resolve("watched"));
                WatchService ws = FileSystems.getDefault().newWatchService();
                dir.register(ws, StandardWatchEventKinds.ENTRY_CREATE);
                return ws.getClass().getSimpleName();
            }));
            case "nio.zipfs" -> p("zipfs", () -> {
                Path zip = HOME.resolve("z.zip");
                try (ZipOutputStream zo = new ZipOutputStream(Files.newOutputStream(zip))) { zo.putNextEntry(new ZipEntry("dir/e.txt")); zo.write("ze".getBytes()); zo.closeEntry(); }
                return r(() -> {
                    FileSystem fs = FileSystems.getFileSystem(URI.create("jar:" + zip.toUri()));
                    return "cached";
                }) + "|" + r(() -> {
                    Map<String, String> env = Map.of("readonly", "true");
                    FileSystem fs = FileSystems.newFileSystem(URI.create("jar:" + zip.toUri()), env);
                    String out = Files.readString(fs.getPath("dir/e.txt"));
                    fs.close();
                    return out;
                });
            });
            case "net.addresses" -> p("addresses", () -> {
                InetAddress lo = InetAddress.getByName(null);
                InetAddress byName = InetAddress.getByName("localhost");
                byte[] b = {127, 0, 0, 1};
                InetAddress byBytes = InetAddress.getByAddress(b);
                InetAddress local = InetAddress.getLocalHost();
                return lo.getHostAddress() + "|" + lo.isLoopbackAddress() + "|" + byName.getHostName() + "|" + byBytes.getHostAddress() + "|" + local.getHostName() + "|" + (InetAddress.getByName("example.com").getAddress().length == 4) + "|" + InetAddress.getAllByName("localhost").length + "|" + r(() -> InetAddress.getByName("no.such.host.invalid")) + "|" + InetSocketAddress.createUnresolved("h.invalid", 80).isUnresolved() + "|" + new InetSocketAddress("localhost", 0).getPort() + "|" + r(() -> InetAddress.getByName("localhost").getCanonicalHostName()) + "|" + (InetAddress.getLoopbackAddress().isLoopbackAddress()) + "|" + (InetAddress.getByName("::1").getAddress().length == 16) + "|" + InetAddress.getByName("10.0.0.1").isSiteLocalAddress() + "|" + (InetAddress.getByName("224.0.0.1").isMulticastAddress());
            });
            case "net.interfaces" -> p("interfaces", () -> {
                List<String> names = new ArrayList<>();
                for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) { names.add(ni.getName() + (ni.isLoopback() ? ":lo" : "") + (ni.isUp() ? ":up" : ":down") + "/" + ni.getMTU()); }
                return String.join(",", names.stream().sorted().toList()) + "|" + NetworkInterface.getByName("lo").isLoopback() + "|" + r(() -> NetworkInterface.getByName("lo").getHardwareAddress()) + "|" + (NetworkInterface.getByInetAddress(InetAddress.getByName("127.0.0.1")) != null);
            });
            case "net.serverTimeouts" -> p("serverTimeouts", () -> {
                try (ServerSocket ss = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
                    ss.setSoTimeout(30);
                    long t0 = System.nanoTime();
                    String r1 = r(() -> ss.accept());
                    long acceptMs = (System.nanoTime() - t0) / 1_000_000;
                    int port = ss.getLocalPort();
                    try (Socket c = new Socket("localhost", port)) {
                        c.setSoTimeout(30);
                        long t1 = System.nanoTime();
                        String r2 = r(() -> c.getInputStream().read());
                        long readMs = (System.nanoTime() - t1) / 1_000_000;
                        c.setTcpNoDelay(true);
                        c.setKeepAlive(true);
                        c.setSendBufferSize(8192);
                        return r1 + "@" + acceptMs + "|" + r2 + "@" + readMs + "|" + c.getTcpNoDelay() + "|" + (c.getSendBufferSize() > 0) + "|" + (c.getLocalPort() > 0) + "|" + c.getLocalAddress().isLoopbackAddress() + "|" + (c.getInetAddress().getHostName().length() > 0);
                    }
                }
            });
            case "net.connectFailures" -> p("connectFailures", () -> {
                int closedPort;
                try (ServerSocket ss = new ServerSocket(0)) { closedPort = ss.getLocalPort(); }
                String refused = r(() -> new Socket("localhost", closedPort));
                String timeout = r(() -> { Socket s = new Socket(); s.connect(new InetSocketAddress("10.255.255.1", 9), 40); return "connected"; });
                String unknown = r(() -> new Socket("no.such.host.invalid", 80));
                String badPort = r(() -> new Socket("localhost", 70000));
                return refused + "|" + timeout + "|" + unknown + "|" + badPort;
            });
            case "net.http" -> p("http", () -> r(() -> new URI("http://example.com/").toURL().openStream()));
            case "net.https" -> p("https", () -> r(() -> new URI("https://example.com/").toURL().openStream()));
            case "net.httpClient" -> p("httpClient", () -> {
                Object client = r(() -> java.net.http.HttpClient.newHttpClient());
                String body = r(() -> java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(URI.create("http://localhost:1/")).build(), java.net.http.HttpResponse.BodyHandlers.ofString()));
                return client + "|" + body;
            });
            case "net.datagram" -> p("datagram", () -> {
                try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress()); DatagramSocket client = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
                    server.setSoTimeout(500);
                    client.send(new DatagramPacket("ping".getBytes(), 4, InetAddress.getLoopbackAddress(), server.getLocalPort()));
                    byte[] buf = new byte[16];
                    DatagramPacket got = new DatagramPacket(buf, 16);
                    server.receive(got);
                    client.setSoTimeout(500);
                    String timeout = r(() -> { client.receive(new DatagramPacket(new byte[1], 1)); return "got"; });
                    return new String(got.getData(), 0, got.getLength()) + "|" + got.getPort() + "|" + timeout + "|" + (server.getLocalPort() > 0) + "|" + client.isConnected() + "|" + (server.getBroadcast());
                }
            });
            case "net.channel" -> p("channel", () -> {
                try (ServerSocketChannel ss = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
                    ss.configureBlocking(false);
                    Selector sel = Selector.open();
                    ss.register(sel, SelectionKey.OP_ACCEPT);
                    try (SocketChannel c = SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), ss.socket().getLocalPort()))) {
                        c.configureBlocking(true);
                        int ready = sel.selectNow();
                        SocketChannel accepted = ss.accept();
                        ByteBuffer buf = ByteBuffer.wrap("chan".getBytes());
                        while (buf.hasRemaining()) c.write(buf);
                        ByteBuffer in = ByteBuffer.allocate(4);
                        while (in.hasRemaining()) accepted.read(in);
                        in.flip();
                        Selector sel2 = Selector.open();
                        c.register(sel2, SelectionKey.OP_READ);
                        int ready2 = sel2.select(10);
                        return ready + "|" + StandardCharsets.UTF_8.decode(in) + "|" + ready2 + "|" + (accepted != null) + "|" + (c.isConnected()) + "|" + c.getRemoteAddress().getClass().getSimpleName();
                    }
                }
            });
            case "net.options" -> p("options", () -> {
                try (Socket s = new Socket()) {
                    s.setSoLinger(true, 5);
                    boolean before = s.getKeepAlive();
                    s.setKeepAlive(!before);
                    return s.getSoLinger() + "|" + (s.getKeepAlive() != before) + "|" + (s.getOption(java.net.StandardSocketOptions.SO_RCVBUF) > 0) + "|" + (s.getReceiveBufferSize() > 0) + "|" + r(() -> s.getRemoteSocketAddress()) + "|" + s.getTrafficClass();
                }
            });
            case "zip.inMemory" -> p("inMemory", () -> {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (ZipOutputStream zo = new ZipOutputStream(bos)) {
                    ZipEntry e = new ZipEntry("a.txt");
                    e.setTime(1_700_000_000_000L);
                    e.setComment("c");
                    zo.putNextEntry(e);
                    zo.write("aaa".getBytes());
                    zo.closeEntry();
                    zo.putNextEntry(new ZipEntry("b.bin"));
                    zo.write(new byte[] {1, 2, 3});
                    zo.closeEntry();
                }
                StringBuilder sb = new StringBuilder();
                try (ZipInputStream zi = new ZipInputStream(new ByteArrayInputStream(bos.toByteArray()))) {
                    for (ZipEntry e; (e = zi.getNextEntry()) != null; ) { sb.append(e.getName()).append(':').append(zi.readAllBytes().length).append(':').append(e.getTime() > 0).append(' '); }
                }
                CRC32 crc = new CRC32();
                CheckedOutputStream cos = new CheckedOutputStream(bos, crc);
                cos.write(1);
                Deflater def = new Deflater(Deflater.BEST_COMPRESSION);
                def.setInput("repeated repeated repeated".getBytes());
                def.finish();
                byte[] out = new byte[64];
                int n = def.deflate(out);
                Inflater inf = new Inflater();
                inf.setInput(out, 0, n);
                byte[] back = new byte[64];
                int m = inf.inflate(back);
                return sb.toString().trim() + "|" + (crc.getValue() != 0) + "|" + (n < 26) + "|" + m + "|" + new String(back, 0, m);
            });
            case "zip.gzip" -> p("gzip", () -> {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (GZIPOutputStream gz = new GZIPOutputStream(bos)) { gz.write("gz data gz data gz data".getBytes()); }
                try (GZIPInputStream gi = new GZIPInputStream(new ByteArrayInputStream(bos.toByteArray()))) { return gi.readAllBytes().length + "|" + (bos.size() < 30); }
            });
            case "zip.zipFile" -> p("zipFile", () -> {
                Path zip = HOME.resolve("zf.zip");
                try (ZipOutputStream zo = new ZipOutputStream(Files.newOutputStream(zip))) { zo.putNextEntry(new ZipEntry("e.txt")); zo.write("zipfile".getBytes()); zo.closeEntry(); }
                return r(() -> {
                    try (ZipFile zf = new ZipFile(zip.toFile())) {
                        InputStream in = zf.getInputStream(zf.getEntry("e.txt"));
                        return "entries=" + zf.size() + " " + new String(in.readAllBytes());
                    }
                });
            });
            case "zip.jar" -> p("jar", () -> {
                Path jar = HOME.resolve("j.jar");
                Manifest mf = new Manifest();
                mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
                mf.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "i.P2");
                try (JarOutputStream jo = new JarOutputStream(Files.newOutputStream(jar), mf)) { jo.putNextEntry(new JarEntry("pkg/X.class")); jo.write(new byte[] {(byte) 0xca}); jo.closeEntry(); }
                String viaStream = r(() -> {
                    try (JarInputStream ji = new JarInputStream(Files.newInputStream(jar))) { Manifest m = ji.getManifest(); return m.getMainAttributes().getValue(Attributes.Name.MAIN_CLASS) + ":" + ji.getNextEntry().getName(); }
                });
                String viaFile = r(() -> {
                    try (JarFile jf = new JarFile(jar.toFile())) { return jf.getManifest().getMainAttributes().getValue(Attributes.Name.MANIFEST_VERSION) + ":" + jf.stream().count(); }
                });
                return viaStream + "|" + viaFile;
            });
            case "io.pipes" -> p("pipes", () -> {
                PipedOutputStream out = new PipedOutputStream();
                PipedInputStream in = new PipedInputStream(out, 4);
                int[] got = {0};
                Thread reader = new Thread(() -> { try { got[0] = in.read(); } catch (IOException e) {} });
                reader.start();
                out.write(42);
                out.flush();
                reader.join();
                out.close();
                String eof = r(() -> in.read());
                return got[0] + "|" + eof;
            });
            case "io.console" -> p("console", () -> r(() -> System.console()));
            case "io.stdin" -> p("stdin", () -> {
                byte[] buf = new byte[4];
                int n = System.in.read(buf);
                return n + "|" + Arrays.toString(Arrays.copyOf(buf, Math.max(0, n)));
            });
            default -> System.out.println("unknown probe " + a[0]);
        }
    }
}
