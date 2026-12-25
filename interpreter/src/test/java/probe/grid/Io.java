package probe.grid;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.CopyOption;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Files, by one thread and with nothing going wrong but what the program asks for: each way to open, read, write, copy,
 * move, delete and list, on each kind of name (missing, a file, an empty file, a directory, one with files, under a
 * file, under nothing). One line for each cell; every cell begins with the same few files.
 *
 * <p>The conditions are from the javadoc of java.io.File, FileInputStream, FileOutputStream, RandomAccessFile,
 * java.nio.file.Files, StandardOpenOption, StandardCopyOption and FileChannel. Not here, as a JVM's answer goes by the
 * machine or the user that runs it: permissions, owners, times that the system sets, the space of a disk, symbolic links
 * where a system has none, the order of a directory's names (they are sorted here).
 */
public class Io {
    private static final Path BASE = Path.of(System.getProperty("java.io.tmpdir"), "io-grid");
    private static final String[] NAMES = {"missing", "file", "empty", "dir", "full", "file/under", "missing/under", "", "dir/../file", "full/."};

    private interface Cell {
        Object run(Path p) throws Exception;
    }

    private static StringBuilder out;

    private static void clear(Path p) throws IOException {
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            for (Path in : names(p)) {
                clear(in);
            }
        }
        Files.deleteIfExists(p);
    }

    private static List<Path> names(Path directory) throws IOException {
        try (Stream<Path> all = Files.list(directory)) {
            return all.sorted().collect(Collectors.toList());
        }
    }

    private static void begin() throws IOException {
        clear(BASE);
        Files.createDirectory(BASE);
        Files.write(BASE.resolve("file"), "content".getBytes());
        Files.createFile(BASE.resolve("empty"));
        Files.createDirectory(BASE.resolve("dir"));
        Files.createDirectory(BASE.resolve("full"));
        Files.write(BASE.resolve("full").resolve("a"), "aa".getBytes());
        Files.createDirectory(BASE.resolve("full").resolve("b"));
    }

    /** What there is afterwards: each name, a file's with what is in it. */
    private static String left(Path p) throws IOException {
        StringBuilder b = new StringBuilder();
        for (Path in : names(p)) {
            b.append(b.length() == 0 ? "" : " ").append(in.getFileName());
            b.append(Files.isDirectory(in) ? "[" + left(in) + "]" : "=" + text(Files.readAllBytes(in)));
        }
        return b.toString();
    }

    private static String text(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) {
            s.append(x >= ' ' && x < 127 ? "" + (char) x : "<" + x + ">");
        }
        return s.toString();
    }

    private static void line(String name, Cell cell, Path p) throws IOException {
        String said;
        try {
            Object o = cell.run(p);
            said = o instanceof Object[] all ? Arrays.deepToString(all) : o instanceof byte[] b ? text(b) : String.valueOf(o);
        } catch (Exception | Error e) {
            said = e.getClass().getName() + ": " + e.getMessage() + (e instanceof FileSystemException f ? " / " + f.getFile() + " / " + f.getOtherFile() + " / " + f.getReason() : "")
                    + (e.getSuppressed().length > 0 ? " and " + e.getSuppressed()[0] : "");
        }
        out.append((name + " -> " + said).replace(BASE.toString(), "~")).append('\n');
    }

    /** The cell on each kind of name, with what it leaves behind where that is no longer what was there. */
    private static void each(String name, Cell cell) throws IOException {
        for (String n : NAMES) {
            begin();
            String before = left(BASE);
            line(name + " " + (n.isEmpty() ? "the base" : n), cell, n.isEmpty() ? BASE : Path.of(BASE + "/" + n));
            String after = Files.isDirectory(BASE) ? left(BASE) : "(gone)";
            if (!after.equals(before)) {
                out.append("    leaves ").append(after).append('\n');
            }
        }
    }

    private static void one(String name, Cell cell) throws IOException {
        begin();
        line(name, cell, BASE);
    }

    public static Object run(String part) throws Exception {
        out = new StringBuilder();
        switch (part) {
            case "file" -> file();
            case "names" -> paths();
            case "files" -> files();
            case "open" -> open();
            case "copies" -> copies();
            case "streams" -> streams();
            case "random" -> random();
            case "channels" -> channels();
            case "closed" -> closed();
            default -> throw new IllegalArgumentException(part);
        }
        clear(BASE);
        return out.toString();
    }

    // ---- java.io.File ----

    private static void file() throws IOException {
        Map<String, Cell> all = new LinkedHashMap<>();
        all.put("exists", p -> p.toFile().exists());
        all.put("isFile", p -> p.toFile().isFile());
        all.put("isDirectory", p -> p.toFile().isDirectory());
        all.put("isHidden", p -> p.toFile().isHidden());
        all.put("length", p -> p.toFile().isDirectory() ? "a directory's" : p.toFile().length());
        all.put("lastModified", p -> p.toFile().lastModified() > 0);
        all.put("canRead", p -> p.toFile().canRead());
        all.put("canWrite", p -> p.toFile().canWrite());
        all.put("canExecute", p -> p.toFile().canExecute());
        all.put("delete", p -> p.toFile().delete());
        all.put("mkdir", p -> p.toFile().mkdir());
        all.put("mkdirs", p -> p.toFile().mkdirs());
        all.put("createNewFile", p -> p.toFile().createNewFile());
        all.put("list", p -> sorted(p.toFile().list()));
        all.put("list by name", p -> sorted(p.toFile().list((d, n) -> n.equals("a"))));
        all.put("listFiles", p -> sorted(p.toFile().listFiles()));
        all.put("listFiles that are files", p -> sorted(p.toFile().listFiles(File::isFile)));
        all.put("renameTo a new name", p -> p.toFile().renameTo(new File(BASE.toFile(), "new")));
        all.put("renameTo a file", p -> p.toFile().renameTo(new File(BASE.toFile(), "empty")));
        all.put("renameTo a directory", p -> p.toFile().renameTo(new File(BASE.toFile(), "dir")));
        all.put("renameTo a full directory", p -> p.toFile().renameTo(new File(BASE.toFile(), "full")));
        all.put("getCanonicalPath", p -> new File(BASE + "/" + BASE.relativize(p)).getCanonicalPath());
        all.put("setLastModified", p -> p.toFile().setLastModified(5000) + " " + (p.toFile().exists() ? p.toFile().lastModified() : 0));
        all.put("toPath and back", p -> p.toFile().toPath().toFile().equals(p.toFile()));
        for (Map.Entry<String, Cell> e : all.entrySet()) {
            each("File." + e.getKey(), e.getValue());
        }
    }

    private static Object sorted(Object[] names) {
        if (names == null) {
            return null;
        }
        Arrays.sort(names);
        return names;
    }

    private static void paths() throws IOException {
        for (String n : new String[] {"", ".", "..", "/", "//", "a", "a/", "a//b", "/a/b/../c", "a/./b", "../a", "a/b.txt", ".hidden", "a b", "/a/.."}) {
            File f = new File(n);
            line("File '" + n + "'", p -> f.getPath() + "|" + f.getName() + "|" + f.getParent() + "|" + f.isAbsolute() + "|" + f.hashCode(), null);
            Path q = Path.of(n);
            line("Path '" + n + "'", p -> q + "|" + q.getFileName() + "|" + q.getParent() + "|" + q.getRoot() + "|" + q.getNameCount() + "|" + q.normalize() + "|" + q.isAbsolute(), null);
            for (String m : new String[] {"", "x", "../x", "/x", "a"}) {
                line("  with '" + m + "'", p -> new File(f, m) + "|" + q.resolve(m) + "|" + q.resolveSibling(m) + "|" + q.startsWith(m) + "|" + q.endsWith(m) + "|" + q.compareTo(Path.of(m)), null);
                line("  relativize", p -> q.relativize(Path.of(m)), null);
            }
            line("  subpath", p -> q.subpath(0, 2), null);
            line("  names", p -> {
                List<String> l = new ArrayList<>();
                q.forEach(x -> l.add(x.toString()));
                return l;
            }, null);
        }
        line("a zero in a File", p -> new File("a\0b").exists() + " " + new File("a\0b").createNewFile(), null);
        line("a zero in a Path", p -> Path.of("a\0b"), null);
        line("no path", p -> new File((String) null), null);
        line("a stream of a zero", p -> new FileInputStream("a\0b"), null);
    }

    // ---- java.nio.file.Files ----

    private static void files() throws IOException {
        Map<String, Cell> all = new LinkedHashMap<>();
        all.put("exists", p -> Files.exists(p) + " " + Files.notExists(p));
        all.put("isRegularFile", p -> Files.isRegularFile(p) + " " + Files.isDirectory(p) + " " + Files.isSymbolicLink(p));
        all.put("isReadable", p -> Files.isReadable(p) + " " + Files.isWritable(p) + " " + Files.isHidden(p));
        all.put("size", p -> Files.isDirectory(p) ? "a directory's" : Files.size(p));
        all.put("createFile", p -> Files.createFile(p));
        all.put("createDirectory", p -> Files.createDirectory(p));
        all.put("createDirectories", p -> Files.createDirectories(p));
        all.put("delete", p -> {
            Files.delete(p);
            return "deleted";
        });
        all.put("deleteIfExists", p -> Files.deleteIfExists(p));
        all.put("list", p -> names(p));
        all.put("newDirectoryStream", p -> {
            List<String> l = new ArrayList<>();
            try (var s = Files.newDirectoryStream(p, "a*")) {
                s.forEach(x -> l.add(x.getFileName().toString()));
            }
            return l;
        });
        all.put("walk", p -> {
            try (Stream<Path> s = Files.walk(p)) {
                return s.map(Path::toString).sorted().collect(Collectors.toList());
            }
        });
        all.put("find", p -> {
            try (Stream<Path> s = Files.find(p, 1, (x, a) -> a.isRegularFile())) {
                return s.map(Path::toString).sorted().collect(Collectors.toList());
            }
        });
        all.put("readAllBytes", p -> Files.readAllBytes(p));
        all.put("readString", p -> Files.readString(p));
        all.put("readAllLines", p -> Files.readAllLines(p));
        all.put("lines", p -> {
            try (Stream<String> s = Files.lines(p)) {
                return s.collect(Collectors.toList());
            }
        });
        all.put("write", p -> Files.write(p, "new".getBytes()));
        all.put("writeString", p -> Files.writeString(p, "a\u00e9"));
        all.put("write lines", p -> Files.write(p, List.of("a", "b")));
        all.put("newBufferedReader", p -> {
            try (var r = Files.newBufferedReader(p)) {
                return r.readLine() + " " + r.readLine();
            }
        });
        all.put("toRealPath", p -> p.toRealPath());
        all.put("isSameFile", p -> Files.isSameFile(p, BASE.resolve("file")));
        all.put("isSameFile as itself", p -> Files.isSameFile(p, p));
        all.put("mismatch", p -> Files.mismatch(p, BASE.resolve("file")));
        all.put("getAttribute", p -> Files.getAttribute(p, "isDirectory"));
        all.put("readAttributes", p -> {
            var a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class);
            return a.isRegularFile() + " " + a.isDirectory() + " " + a.isSymbolicLink() + " " + a.isOther();
        });
        all.put("setLastModifiedTime", p -> Files.getLastModifiedTime(Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.fromMillis(5000))));
        all.put("createTempFile", p -> Files.size(Files.createTempFile(p, "x", ".y")));
        for (Map.Entry<String, Cell> e : all.entrySet()) {
            if (e.getKey().equals("createTempFile")) {
                for (String n : new String[] {"dir", "missing", "file"}) {
                    begin();
                    try {
                        e.getValue().run(BASE.resolve(n));
                        out.append("createTempFile ").append(n).append(" made\n");
                    } catch (Exception x) {
                        out.append("createTempFile ").append(n).append(' ').append(x.getClass().getName()).append('\n');
                    }
                }
            } else {
                each("Files." + e.getKey(), e.getValue());
            }
        }
    }

    /** Every set of at most three options, on a file, an empty name and a directory: what opens, and where a write goes. */
    private static void open() throws IOException {
        StandardOpenOption[] some = {StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.APPEND, StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.CREATE, StandardOpenOption.CREATE_NEW, StandardOpenOption.DELETE_ON_CLOSE};
        for (int set = 0; set < 1 << some.length; set++) {
            if (Integer.bitCount(set) > 3) {
                continue;
            }
            List<OpenOption> options = new ArrayList<>();
            for (int i = 0; i < some.length; i++) {
                if ((set >> i & 1) != 0) {
                    options.add(some[i]);
                }
            }
            for (String n : new String[] {"file", "missing", "dir"}) {
                begin();
                line("open " + n + " " + options, p -> {
                    try (FileChannel c = FileChannel.open(p.resolve(n), options.toArray(new OpenOption[0]))) {
                        StringBuilder b = new StringBuilder("size " + (n.equals("dir") ? "of a directory" : c.size()) + " at " + c.position());
                        try {
                            b.append(", wrote ").append(c.write(ByteBuffer.wrap("XY".getBytes()))).append(" at ").append(c.position());
                        } catch (Exception e) {
                            b.append(", write: ").append(e);
                        }
                        try {
                            ByteBuffer in = ByteBuffer.allocate(4);
                            b.append(", read ").append(c.read(in, 0)).append(' ').append(text(Arrays.copyOf(in.array(), in.position())));
                        } catch (Exception e) {
                            b.append(", read: ").append(e);
                        }
                        return b;
                    }
                }, BASE);
                out.append("    leaves ").append(left(BASE)).append('\n');
            }
        }
        for (OpenOption o : some) {
            each("newOutputStream " + o, p -> {
                try (OutputStream s = Files.newOutputStream(p, o)) {
                    s.write('Z');
                    return "written";
                }
            });
            each("newInputStream " + o, p -> {
                try (InputStream s = Files.newInputStream(p, o)) {
                    return s.readAllBytes();
                }
            });
        }
    }

    private static void copies() throws IOException {
        CopyOption[][] some = {{}, {StandardCopyOption.REPLACE_EXISTING}, {StandardCopyOption.ATOMIC_MOVE}, {StandardCopyOption.COPY_ATTRIBUTES},
            {StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES}, {StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE}};
        for (CopyOption[] options : some) {
            for (String to : new String[] {"new", "file", "empty", "dir", "full", "missing/x"}) {
                each("copy to " + to + " " + Arrays.toString(options), p -> Files.copy(p, BASE.resolve(to), options));
                each("move to " + to + " " + Arrays.toString(options), p -> Files.move(p, BASE.resolve(to), options));
            }
        }
        each("copy from a stream", p -> Files.copy(new java.io.ByteArrayInputStream(new byte[] {'1', '2'}), p));
        each("copy from a stream, replacing", p -> Files.copy(new java.io.ByteArrayInputStream(new byte[] {'1', '2'}), p, StandardCopyOption.REPLACE_EXISTING));
        each("copy to a stream", p -> Files.copy(p, OutputStream.nullOutputStream()));
        each("move into itself", p -> Files.move(p, p));
        each("move under itself", p -> Files.move(p, p.resolve("x")));
    }

    // ---- streams, RandomAccessFile, FileChannel ----

    private static void streams() throws IOException {
        each("FileInputStream", p -> {
            try (FileInputStream in = new FileInputStream(p.toFile())) {
                return in.available() + " " + in.read() + " " + in.skip(2) + " " + in.available() + " " + in.read(new byte[0]) + " " + text(in.readNBytes(2)) + " " + in.skip(-2) + " "
                        + text(in.readAllBytes()) + " " + in.read() + " " + in.read(new byte[3]) + " " + in.read(new byte[0]) + " " + in.skip(10) + " " + in.available();
            }
        });
        each("FileOutputStream", p -> {
            try (FileOutputStream s = new FileOutputStream(p.toFile())) {
                s.write("abc".getBytes(), 1, 2);
                s.write(new byte[0]);
                s.write(0x141);
                return s.getChannel().position() + " " + s.getChannel().size();
            }
        });
        each("FileOutputStream that appends", p -> {
            try (FileOutputStream s = new FileOutputStream(p.toFile(), true)) {
                long at = s.getChannel().position();
                s.write("abc".getBytes());
                return at + " " + s.getChannel().position();
            }
        });
        each("FileWriter and FileReader", p -> {
            try (java.io.FileWriter w = new java.io.FileWriter(p.toFile(), java.nio.charset.StandardCharsets.UTF_8)) {
                w.write("a\u00e9\u4e2d\ud83d\ude00\ud83d");
            }
            try (java.io.FileReader r = new java.io.FileReader(p.toFile(), java.nio.charset.StandardCharsets.UTF_8)) {
                char[] c = new char[20];
                int n = r.read(c);
                return n + " " + new String(c, 0, n).chars().mapToObj(Integer::toHexString).collect(Collectors.toList());
            }
        });
        one("bounds", b -> {
            List<String> said = new ArrayList<>();
            try (FileInputStream in = new FileInputStream(b.resolve("file").toFile()); FileOutputStream s = new FileOutputStream(b.resolve("empty").toFile())) {
                for (int[] c : new int[][] {{-1, 1}, {0, 4}, {3, 1}, {4, 0}, {2, -1}, {3, 0}, {Integer.MAX_VALUE, 1}}) {
                    for (boolean read : new boolean[] {true, false}) {
                        try {
                            if (read) {
                                said.add("" + in.read(new byte[3], c[0], c[1]));
                            } else {
                                s.write(new byte[3], c[0], c[1]);
                                said.add("ok");
                            }
                        } catch (Exception e) {
                            said.add(e.toString());
                        }
                    }
                }
            }
            return said;
        });
        one("two streams on one file", b -> {
            File f = b.resolve("file").toFile();
            try (FileInputStream x = new FileInputStream(f); FileInputStream y = new FileInputStream(f); FileInputStream shares = new FileInputStream(x.getFD()); FileOutputStream s = new FileOutputStream(f, true)) {
                String t = "" + (char) x.read() + (char) x.read() + (char) y.read() + (char) shares.read() + (char) x.read();
                s.write('!');
                return t + " " + text(x.readAllBytes()) + " " + text(y.readAllBytes()) + " " + text(shares.readAllBytes());
            }
        });
        one("a file deleted while it is open", b -> {
            Path f = b.resolve("file");
            try (FileInputStream in = new FileInputStream(f.toFile()); FileOutputStream s = new FileOutputStream(f.toFile(), true)) {
                in.read();
                Files.delete(f);
                s.write('!');
                Files.writeString(f, "other");
                return text(in.readAllBytes()) + " " + Files.readString(f);
            }
        });
        one("a file moved while it is open", b -> {
            Path f = b.resolve("file");
            try (FileOutputStream s = new FileOutputStream(f.toFile(), true)) {
                Files.move(f, b.resolve("moved"));
                s.write('!');
                return Files.exists(f) + " " + Files.readString(b.resolve("moved"));
            }
        });
        one("written to by another while it is truncated", b -> {
            Path f = b.resolve("file");
            try (FileOutputStream s = new FileOutputStream(f.toFile())) {
                s.write("12345".getBytes());
                new FileOutputStream(f.toFile()).close();
                s.write('6');
                return Files.readAllBytes(f);
            }
        });
    }

    private static void random() throws IOException {
        for (String mode : new String[] {"r", "rw", "rws", "rwd", "w", ""}) {
            each("RandomAccessFile " + mode, p -> {
                try (RandomAccessFile f = new RandomAccessFile(p.toFile(), mode)) {
                    StringBuilder b = new StringBuilder(f.length() + " " + f.getFilePointer() + " " + f.read());
                    f.seek(3);
                    b.append(' ').append(f.read()).append(' ').append(f.skipBytes(2)).append(' ').append(f.skipBytes(-1)).append(' ').append(f.getFilePointer());
                    f.seek(10);
                    b.append(' ').append(f.read()).append(' ').append(f.length());
                    f.writeInt(0x41424344);
                    b.append(' ').append(f.length()).append(' ').append(f.getFilePointer());
                    f.setLength(12);
                    b.append(' ').append(f.length()).append(' ').append(f.getFilePointer());
                    f.setLength(5);
                    b.append(' ').append(f.length()).append(' ').append(f.getFilePointer());
                    f.write('!');
                    return b.append(' ').append(f.length());
                }
            });
        }
        one("typed values", b -> {
            try (RandomAccessFile f = new RandomAccessFile(b.resolve("new").toFile(), "rw")) {
                f.writeBoolean(true);
                f.writeByte(-2);
                f.writeShort(-3);
                f.writeChar('\u4e2d');
                f.writeInt(Integer.MIN_VALUE);
                f.writeLong(Long.MAX_VALUE);
                f.writeFloat(Float.NaN);
                f.writeDouble(-0.0);
                f.writeUTF("\0a\u00e9");
                f.writeBytes("l1\r\nl2\rl3\nl4");
                f.seek(0);
                return f.readBoolean() + " " + f.readUnsignedByte() + " " + f.readUnsignedShort() + " " + f.readChar() + " " + f.readInt() + " " + f.readLong() + " " + f.readFloat() + " " + f.readDouble()
                        + " " + f.readUTF().length() + " " + f.readLine() + "," + f.readLine() + "," + f.readLine() + "," + f.readLine() + "," + f.readLine();
            }
        });
        for (Cell c : new Cell[] {b -> {
            try (RandomAccessFile f = new RandomAccessFile(b.resolve("file").toFile(), "rw")) {
                f.seek(-1);
                return "sought";
            }
        }, b -> {
            try (RandomAccessFile f = new RandomAccessFile(b.resolve("file").toFile(), "rw")) {
                f.setLength(-1);
                return "set";
            }
        }, b -> {
            try (RandomAccessFile f = new RandomAccessFile(b.resolve("file").toFile(), "r")) {
                f.seek(5);
                f.readFully(new byte[3]);
                return "read";
            }
        }, b -> {
            try (RandomAccessFile f = new RandomAccessFile(b.resolve("file").toFile(), "r")) {
                f.setLength(3);
                return "set";
            }
        }}) {
            one("refused", c);
        }
    }

    private static void channels() throws IOException {
        Map<String, Cell> all = new LinkedHashMap<>();
        OpenOption[] both = {StandardOpenOption.READ, StandardOpenOption.WRITE};
        interface On {
            Object run(FileChannel c) throws Exception;
        }
        Map<String, On> ons = new LinkedHashMap<>();
        ons.put("position past the end", c -> c.position(20).position() + " " + c.size() + " " + c.read(ByteBuffer.allocate(1)) + " " + c.write(ByteBuffer.wrap(new byte[] {'x'})) + " " + c.size());
        ons.put("position -1", c -> c.position(-1));
        ons.put("truncate shorter", c -> c.position(6).truncate(3).position() + " " + c.size());
        ons.put("truncate longer", c -> c.position(2).truncate(100).position() + " " + c.size());
        ons.put("truncate, position past the size", c -> c.position(50).truncate(20).position() + " " + c.size());
        ons.put("truncate -1", c -> c.truncate(-1));
        ons.put("read at", c -> {
            ByteBuffer b = ByteBuffer.allocate(4);
            return c.read(b, 5) + " " + b.position() + " " + c.position() + " " + c.read(b, 5) + " " + c.read(b, 7) + " " + c.read(b, 100);
        });
        ons.put("read at -1", c -> c.read(ByteBuffer.allocate(1), -1));
        ons.put("write at", c -> c.write(ByteBuffer.wrap("--".getBytes()), 9) + " " + c.position() + " " + c.size());
        ons.put("write at -1", c -> c.write(ByteBuffer.allocate(1), -1));
        ons.put("read into nothing", c -> c.read(ByteBuffer.allocate(0)) + " " + c.position(7).read(ByteBuffer.allocate(0)) + " " + c.read(ByteBuffer.allocate(1)));
        ons.put("read into a read-only buffer", c -> c.read(ByteBuffer.allocate(3).asReadOnlyBuffer()));
        ons.put("write from a read-only buffer", c -> c.write(ByteBuffer.wrap("ro".getBytes()).asReadOnlyBuffer()) + " " + c.position());
        ons.put("read into several", c -> {
            ByteBuffer[] bs = {ByteBuffer.allocate(2), ByteBuffer.allocate(0), ByteBuffer.allocate(3), ByteBuffer.allocate(9)};
            long n = c.read(bs);
            return n + " " + bs[0].position() + bs[1].position() + bs[2].position() + bs[3].position() + " " + c.read(bs);
        });
        ons.put("write from several", c -> c.write(new ByteBuffer[] {ByteBuffer.wrap("12".getBytes()), ByteBuffer.allocate(0), ByteBuffer.wrap("345".getBytes())}, 0, 3) + " " + c.position());
        ons.put("several, out of bounds", c -> c.read(new ByteBuffer[] {ByteBuffer.allocate(1)}, 1, 1));
        ons.put("transferTo itself's end", c -> c.transferTo(2, 3, java.nio.channels.Channels.newChannel(OutputStream.nullOutputStream())) + " " + c.position() + " "
                + c.transferTo(9, 3, java.nio.channels.Channels.newChannel(OutputStream.nullOutputStream())));
        ons.put("transferTo -1", c -> c.transferTo(-1, 3, java.nio.channels.Channels.newChannel(OutputStream.nullOutputStream())));
        ons.put("transferFrom", c -> c.transferFrom(java.nio.channels.Channels.newChannel(new java.io.ByteArrayInputStream("12345".getBytes())), 5, 4) + " " + c.position() + " " + c.size());
        ons.put("transferFrom past the end", c -> c.transferFrom(java.nio.channels.Channels.newChannel(new java.io.ByteArrayInputStream("12345".getBytes())), 9, 4) + " " + c.size());
        ons.put("force", c -> {
            c.force(true);
            c.force(false);
            return "forced";
        });
        for (Map.Entry<String, On> e : ons.entrySet()) {
            for (OpenOption[] how : new OpenOption[][] {both, {StandardOpenOption.READ}, {StandardOpenOption.WRITE}, {StandardOpenOption.APPEND}}) {
                begin();
                line(e.getKey() + " " + Arrays.toString(how), b -> {
                    try (FileChannel c = FileChannel.open(b.resolve("file"), how)) {
                        return e.getValue().run(c);
                    }
                }, BASE);
                out.append("    file is ").append(text(Files.readAllBytes(BASE.resolve("file")))).append('\n');
            }
        }
    }

    /** Each call on something that is closed. */
    private static void closed() throws IOException {
        Map<String, Cell> all = new LinkedHashMap<>();
        all.put("FileInputStream.read", b -> closedInput(b).read());
        all.put("FileInputStream.read nothing", b -> closedInput(b).read(new byte[0]));
        all.put("FileInputStream.available", b -> closedInput(b).available());
        all.put("FileInputStream.skip", b -> closedInput(b).skip(1));
        all.put("FileInputStream.getFD", b -> closedInput(b).getFD().valid());
        all.put("FileInputStream.getChannel", b -> closedInput(b).getChannel().isOpen());
        all.put("FileInputStream.close", b -> {
            closedInput(b).close();
            return "again";
        });
        all.put("a stream whose channel is closed", b -> {
            FileInputStream in = new FileInputStream(b.resolve("file").toFile());
            in.getChannel().close();
            return in.getFD().valid() + " " + in.read();
        });
        all.put("a channel whose stream is closed", b -> {
            FileInputStream in = new FileInputStream(b.resolve("file").toFile());
            FileChannel c = in.getChannel();
            in.close();
            return c.isOpen() + " " + c.read(ByteBuffer.allocate(1));
        });
        all.put("a shared descriptor", b -> {
            FileInputStream in = new FileInputStream(b.resolve("file").toFile());
            FileInputStream too = new FileInputStream(in.getFD());
            in.close();
            return too.getFD().valid() + " " + too.read();
        });
        all.put("FileOutputStream.write", b -> {
            FileOutputStream s = new FileOutputStream(b.resolve("file").toFile());
            s.close();
            s.write(1);
            return "written";
        });
        all.put("FileOutputStream.flush", b -> {
            FileOutputStream s = new FileOutputStream(b.resolve("file").toFile());
            s.close();
            s.flush();
            return "flushed";
        });
        all.put("FileDescriptor.sync", b -> {
            FileOutputStream s = new FileOutputStream(b.resolve("file").toFile());
            s.close();
            s.getFD().sync();
            return "synced";
        });
        all.put("RandomAccessFile.length", b -> {
            RandomAccessFile f = new RandomAccessFile(b.resolve("file").toFile(), "rw");
            f.close();
            return f.length();
        });
        all.put("RandomAccessFile.seek", b -> {
            RandomAccessFile f = new RandomAccessFile(b.resolve("file").toFile(), "rw");
            f.close();
            f.seek(0);
            return "sought";
        });
        all.put("FileChannel.size", b -> closedChannel(b).size());
        all.put("FileChannel.position", b -> closedChannel(b).position());
        all.put("FileChannel.position -1", b -> closedChannel(b).position(-1));
        all.put("FileChannel.read", b -> closedChannel(b).read(ByteBuffer.allocate(1)));
        all.put("FileChannel.write", b -> closedChannel(b).write(ByteBuffer.allocate(1)));
        all.put("FileChannel.truncate", b -> closedChannel(b).truncate(1));
        all.put("FileChannel.lock", b -> closedChannel(b).tryLock());
        all.put("FileChannel.close", b -> {
            closedChannel(b).close();
            return "again";
        });
        all.put("a file system's list", b -> {
            Stream<Path> s = Files.list(b);
            s.close();
            return s.count();
        });
        all.put("a directory stream", b -> {
            var s = Files.newDirectoryStream(b);
            s.close();
            return s.iterator().hasNext();
        });
        all.put("a directory stream, twice", b -> {
            try (var s = Files.newDirectoryStream(b)) {
                s.iterator();
                return s.iterator();
            }
        });
        for (Map.Entry<String, Cell> e : all.entrySet()) {
            one(e.getKey(), e.getValue());
        }
    }

    private static FileInputStream closedInput(Path b) throws IOException {
        FileInputStream in = new FileInputStream(b.resolve("file").toFile());
        in.close();
        return in;
    }

    private static FileChannel closedChannel(Path b) throws IOException {
        FileChannel c = FileChannel.open(b.resolve("file"), StandardOpenOption.READ, StandardOpenOption.WRITE);
        c.close();
        return c;
    }
}
