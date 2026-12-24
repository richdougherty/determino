package examples.jdk;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Locale;

/** The file stand-ins' contracts: streams, RandomAccessFile, FileChannel. */
public class FileContracts {
    interface C { Object call() throws Exception; }

    interface V { void run() throws Exception; }

    static String r(V c) throws Exception {
        try {
            c.run();
            return "ok";
        } catch (Throwable t) {
            return "!" + t.getClass().getSimpleName();
        }
    }

    static String r(C c) throws Exception {
        try {
            Object o = c.call();
            return o == null ? "null" : String.valueOf(o);
        } catch (Throwable t) {
            return "!" + t.getClass().getSimpleName();
        }
    }

    static final Path HOME = Path.of(System.getProperty("user.home"));

    public static void main(String[] a) throws Exception {
        switch (a[0]) {
            case "fileInputStream" -> {
                Path f = Files.writeString(HOME.resolve("fis.txt"), "hello");
                InputStream in = new FileInputStream(f.toFile());
                int first = in.read();
                long skipped = in.skip(10);
                int eof = in.read();
                in.close();
                System.out.println("fis=" + (char) first + "|" + skipped + "|" + eof + "|" + r((V) in::close) + "|" + r(() -> in.read()) + "|" + r(() -> in.read(new byte[1])) + "|" + r(() -> in.available()) + "|" + r(() -> in.skip(1)) + "|" + r(() -> new FileInputStream(HOME.resolve("nope").toFile())) + "|" + r(() -> new FileInputStream((FileDescriptor) null)) + "|" + r(() -> new FileInputStream((String) null)));
            }
            case "fileInputStream2" -> {
                Files.writeString(HOME.resolve("fis2.txt"), "abcdef");
                try (FileInputStream in = new FileInputStream(HOME.resolve("fis2.txt").toFile())) {
                    byte[] all = in.readAllBytes();
                    in.getChannel().position(0);
                    byte[] some = in.readNBytes(2);
                    in.getChannel().position(0);
                    long transferred = in.transferTo(OutputStream.nullOutputStream());
                    int available = new FileInputStream(HOME.resolve("fis2.txt").toFile()).available();
                    byte[] shortBuf = in.readNBytes(1);
                    System.out.println("fis2=" + all.length + "|" + some.length + "|" + transferred + "|" + available + "|" + shortBuf.length);
                }
            }
            case "fileOutputStream" -> {
                Path f = HOME.resolve("fos.txt");
                Files.deleteIfExists(f);
                try (FileOutputStream out = new FileOutputStream(f.toFile())) {
                    out.write('a');
                    out.write("bc".getBytes(StandardCharsets.US_ASCII));
                    out.write(new byte[] {1, 2, 3}, 1, 1);
                }
                try (FileOutputStream append = new FileOutputStream(f.toFile(), true)) {
                    append.write('d');
                }
                try (FileOutputStream fresh = new FileOutputStream(f.toFile())) {
                    fresh.write('x');
                }
                FileOutputStream closed = new FileOutputStream(f.toFile(), true);
                closed.close();
                System.out.println("fos=" + Files.readString(f) + "|" + r(() -> closed.write(1)) + "|" + r(() -> closed.getChannel().getClass().getSimpleName()) + "|" + r(() -> new FileOutputStream(HOME.resolve("no/such/dir/x").toFile())) + "|" + r(() -> new FileOutputStream(HOME.resolve("readonly.txt").toFile()).getClass().getSimpleName()) + "|" + r(() -> new FileOutputStream((String) null)));
            }
            case "readOnly" -> {
                Path ro = Files.createFile(HOME.resolve("readonly.txt"));
                System.out.println("readonly=" + r(() -> { try (FileOutputStream out = new FileOutputStream(ro.toFile(), false)) { out.write(1); } return "wrote"; }) + "|" + Files.size(ro) + "|" + r(() -> { try (RandomAccessFile raf = new RandomAccessFile(ro.toFile(), "rw")) { raf.write(1); } return "wrote"; }));
            }
            case "buffered" -> {
                byte[] data = new byte[20];
                for (int i = 0; i < data.length; i++) data[i] = (byte) i;
                BufferedInputStream in = new BufferedInputStream(new ByteArrayInputStream(data), 4);
                int a0 = in.read();
                in.mark(10);
                int b = in.read();
                int c = in.read();
                in.reset();
                int d = in.read();
                boolean supported = in.markSupported();
                in.mark(1);
                long skipped = in.skip(6);
                String reset = r(in::reset);
                int available = in.available();
                System.out.println("buffered=" + a0 + "|" + b + c + "|" + d + "|" + supported + "|" + skipped + "|" + reset + "|" + (available > 0) + "|" + r(() -> { in.mark(-1); in.read(); return "x"; }) + "|" + r(() -> in.reset()));
            }
            case "readers" -> {
                Files.writeString(HOME.resolve("r.txt"), "line one\nline two\nno end");
                try (BufferedReader br = new BufferedReader(new FileReader(HOME.resolve("r.txt").toFile()), 4)) {
                    String l1 = br.readLine();
                    br.mark(5);
                    String l2 = br.readLine();
                    br.reset();
                    String l2again = br.readLine();
                    String l3 = br.readLine();
                    String l4 = br.readLine();
                    int charsRead = br.read();
                    System.out.println("readers=" + l1 + "|" + l2 + "|" + l2again + "|" + l3 + "|" + l4 + "|" + charsRead + "|" + r(br::readLine) + "|" + r(() -> { br.close(); return "x"; }) + "|" + r(br::readLine));
                }
            }
            case "raf" -> {
                Path f = Files.write(HOME.resolve("raf.bin"), new byte[] {1, 2, 3, 4, 5});
                try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "rw")) {
                    raf.seek(1);
                    int b = raf.read();
                    long pointer = raf.getFilePointer();
                    raf.seek(100);
                    int eof = raf.read();
                    raf.writeInt(0x01020304);
                    long length = raf.length();
                    raf.setLength(3);
                    raf.seek(0);
                    int first = raf.read();
                    raf.seek(0);
                    raf.write(9);
                    raf.seek(0);
                    int written = raf.read();
                    System.out.println("raf=" + b + "|" + pointer + "|" + eof + "|" + length + "|" + raf.length() + "|" + first + "|" + written + "|" + r(raf::readUTF) + "|" + r(() -> raf.seek(-1)) + "|" + r(() -> raf.setLength(-1)) + "|" + r(() -> new RandomAccessFile(HOME.resolve("nope").toFile(), "r")) + "|" + r(() -> new RandomAccessFile(f.toFile(), "x")));
                }
            }
            case "rafClosed" -> {
                Path f = Files.write(HOME.resolve("raf2.bin"), new byte[] {1});
                RandomAccessFile raf = new RandomAccessFile(f.toFile(), "r");
                raf.close();
                System.out.println("rafClosed=" + r(() -> raf.read()) + "|" + r(() -> raf.seek(0)) + "|" + r(() -> raf.length()) + "|" + r((V) raf::close) + "|" + r(() -> raf.getFilePointer()) + "|" + r(() -> raf.write(1)) + "|" + r(() -> raf.readFully(new byte[1])) + "|" + r(() -> raf.readLine()));
            }
            case "fileChannel" -> {
                Path f = Files.write(HOME.resolve("fc.bin"), new byte[] {1, 2, 3, 4});
                try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                    long size = ch.size();
                    ByteBuffer buf = ByteBuffer.allocate(2);
                    int n = ch.read(buf);
                    long position = ch.position();
                    ch.position(10);
                    int eof = ch.read(ByteBuffer.allocate(1));
                    buf.clear();
                    int wrote = ch.write(ByteBuffer.wrap(new byte[] {7, 8}));
                    long sizeAfter = ch.size();
                    ch.truncate(5);
                    int at = ch.read(ByteBuffer.allocate(1), 4);
                    ch.position(0);
                    ByteBuffer big = ByteBuffer.allocate(100);
                    int first = ch.read(big);
                    ch.position(3);
                    String negative = r(() -> ch.read(ByteBuffer.allocate(1), -1));
                    System.out.println("fc=" + size + "|" + n + "|" + position + "|" + eof + "|" + wrote + "|" + sizeAfter + "|" + at + "|" + first + "|" + negative);
                }
            }
            case "fileChannelClosed" -> {
                Path f = Files.write(HOME.resolve("fc2.bin"), new byte[] {1});
                FileChannel ch = FileChannel.open(f, StandardOpenOption.READ);
                ch.close();
                System.out.println("fcClosed=" + ch.isOpen() + "|" + r(() -> ch.read(ByteBuffer.allocate(1))) + "|" + r(() -> ch.position(0)) + "|" + r(ch::size) + "|" + r(ch::close) + "|" + r(() -> ch.truncate(0)) + "|" + r(() -> ch.lock()) + "|" + r(() -> ch.write(ByteBuffer.allocate(1))) + "|" + r(() -> ch.transferTo(0, 1, FileChannel.open(HOME.resolve("fc3.bin"), StandardOpenOption.CREATE, StandardOpenOption.WRITE))));
            }
            case "fileLock" -> {
                Path f = Files.write(HOME.resolve("lock.bin"), new byte[] {1});
                try (FileChannel ch = FileChannel.open(f, StandardOpenOption.WRITE); FileChannel other = FileChannel.open(f, StandardOpenOption.WRITE)) {
                    FileLock lock = ch.lock(0, 2, false);
                    String shared = r(() -> other.lock(0, 2, false));
                    String tryLock = String.valueOf(other.tryLock(0, 2, false));
                    String overlapping = String.valueOf(other.tryLock(1, 1, true));
                    String disjoint = String.valueOf(other.tryLock(5, 1, true) != null);
                    boolean valid = lock.isValid();
                    lock.release();
                    FileLock again = other.lock(0, 2, false);
                    String releaseTwice = r(lock::release);
                    System.out.println("lock=" + shared + "|" + tryLock + "|" + overlapping + "|" + disjoint + "|" + valid + "|" + (again != null) + "|" + releaseTwice + "|" + r(() -> ch.lock(-1, 1, false)));
                }
            }
            case "printStreams" -> {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                PrintStream ps = new PrintStream(bos, true, "UTF-8");
                ps.println("line");
                ps.printf(Locale.forLanguageTag("en-NZ"), "%,d|%.2f%n", 1234567, 3.14159);
                ps.print(true);
                ps.println();
                ps.format("%s", (Object) null);
                ps.append('x');
                ps.write('y');
                String text = bos.toString(StandardCharsets.UTF_8).replace("\n", "|").replace("\r", "");
                PrintWriter pw = new PrintWriter(new StringWriter());
                pw.println("p");
                pw.printf("%d", 5);
                boolean errored = pw.checkError();
                System.out.println("print=" + text + "|" + !errored + "|" + ps.checkError() + "|" + r(() -> { ps.append((CharSequence) null); return "appended"; }) + "|" + r(() -> ps.printf((String) null, 1)));
            }
            case "byteStreams" -> {
                ByteArrayInputStream in = new ByteArrayInputStream(new byte[] {1, 2, 3});
                int firstByte = in.read();
                long skipped = in.skip(5);
                int eof = in.read();
                in.reset();
                int b = in.read();
                int available = in.available();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                out.write(new byte[] {9, 8});
                out.write(7);
                out.write("ab".getBytes(StandardCharsets.US_ASCII));
                byte[] got = out.toByteArray();
                out.reset();
                int size = out.size();
                String to = out.toString();
                out.close();
                String afterClose = r(() -> out.write(1));
                DataOutputStream d = new DataOutputStream(new ByteArrayOutputStream());
                String writeUtfNull = r(() -> d.writeUTF(null));
                System.out.println("bytes=" + firstByte + "|" + skipped + "|" + eof + "|" + b + "|" + available + "|" + (got[0] == 9 && got[3] == 98) + "|" + size + "|" + to.isEmpty() + "|" + afterClose + "|" + writeUtfNull);
            }
            default -> System.out.println("unknown probe " + a[0]);
        }
    }
}
