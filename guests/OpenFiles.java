import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** What a Java program sees of files that are open, and of odd names. OpenFiles DIR: works in a new directory of its own below DIR. */
public class OpenFiles {
    interface Body { Object run() throws Throwable; }
    interface Opener { Closeable open(Path p) throws Exception; }
    static Path root; static int count;

    static String t(Body b) {
        try { return String.valueOf(b.run()); } catch (Throwable e) {
            return e.getClass().getName() + ": " + String.valueOf(e.getMessage()).replace(root.toString(), "<dir>"); }
    }
    static void line(String what, Body b) { System.out.println("  " + what + ": " + t(b)); }
    static Path file(Path d, String name) throws IOException { return Files.writeString(d.resolve(name), "old-" + name); }

    static Map<String, Opener> openers() {
        Map<String, Opener> m = new LinkedHashMap<>();
        m.put("FileInputStream", p -> new FileInputStream(p.toFile()));
        m.put("FileOutputStream(append)", p -> new FileOutputStream(p.toFile(), true));
        m.put("RandomAccessFile rw", p -> new RandomAccessFile(p.toFile(), "rw"));
        m.put("Files.newInputStream", p -> Files.newInputStream(p));
        m.put("Files.newByteChannel READ", p -> Files.newByteChannel(p));
        m.put("Files.newByteChannel WRITE", p -> Files.newByteChannel(p, StandardOpenOption.WRITE));
        m.put("mapped, channel closed", p -> { try (FileChannel c = FileChannel.open(p)) { var b = c.map(FileChannel.MapMode.READ_ONLY, 0, c.size()); return () -> b.get(0); } });
        return m;
    }

    static void open(String name, Opener o) throws Exception {
        System.out.println("open with " + name);
        Map<String, java.util.function.Function<Path, Object>> ops = new LinkedHashMap<>();
        Map<String, Op> all = new LinkedHashMap<>();
        all.put("Files.delete", p -> { Files.delete(p); return "ok, exists " + Files.exists(p) + ", new file of that name " + t(() -> { Files.createFile(p); return "ok"; }) + ", its directory's delete " + t(() -> { Files.delete(p); Files.delete(p.getParent()); return "ok"; }); });
        all.put("File.delete", p -> p.toFile().delete() + ", exists " + Files.exists(p));
        all.put("Files.move to a new name", p -> { Files.move(p, p.resolveSibling("new")); return "ok, exists " + Files.exists(p); });
        all.put("File.renameTo a new name", p -> p.toFile().renameTo(p.resolveSibling("new").toFile()));
        all.put("Files.move another onto it, REPLACE_EXISTING", p -> { Files.move(file(p.getParent(), "other"), p, StandardCopyOption.REPLACE_EXISTING); return "ok, now " + Files.readString(p); });
        all.put("Files.move another onto it, ATOMIC_MOVE", p -> { Files.move(file(p.getParent(), "other"), p, StandardCopyOption.ATOMIC_MOVE); return "ok, now " + Files.readString(p); });
        all.put("File.renameTo another onto it", p -> file(p.getParent(), "other").toFile().renameTo(p.toFile()) + ", now " + Files.readString(p));
        all.put("Files.move its directory", p -> { Files.move(p.getParent(), p.getParent().resolveSibling("moved" + count)); return "ok"; });
        all.put("new FileOutputStream, truncating", p -> { new FileOutputStream(p.toFile()).close(); return "ok, size " + Files.size(p); });
        all.put("Files.writeString", p -> { Files.writeString(p, "x"); return "ok, size " + Files.size(p); });
        all.put("Files.delete, then read by the open one", p -> { Files.delete(p); return "deleted"; });
        for (var e : all.entrySet()) {
            Path d = Files.createDirectory(root.resolve("d" + count++)), p = file(d, "f");
            Closeable c = o.open(p);
            String s = t(() -> e.getValue().run(p));
            if (e.getKey().contains("then read")) s += "; read: " + t(() -> c instanceof InputStream i ? new String(i.readAllBytes()) : c instanceof RandomAccessFile r ? r.readLine() : c instanceof SeekableByteChannel b ? "size " + b.size() : "-");
            s += "; close: " + t(() -> { c.close(); return "ok"; }) + "; after it exists " + Files.exists(p);
            System.out.println("  " + e.getKey() + ": " + s);
        }
    }
    interface Op { Object run(Path p) throws Exception; }

    static void name(String shown, String n) throws Exception {
        Path d = Files.createDirectory(root.resolve("d" + count++));
        System.out.println("name " + shown);
        line("Path.of", () -> d.resolve(n).getFileName());
        line("Files.writeString", () -> { Files.writeString(d.resolve(n), "x"); return "ok"; });
        line("Files.exists, File.exists", () -> Files.exists(d.resolve(n)) + " " + new File(d.toFile(), n).exists());
        line("new FileOutputStream(File)", () -> { try (var o = new FileOutputStream(new File(d.toFile(), n + ""))) { o.write('y'); } return "ok"; });
        line("the directory then has", () -> Arrays.toString(d.toFile().list()));
        line("Files.delete", () -> { Files.delete(d.resolve(n)); return "ok"; });
    }

    public static void main(String[] a) throws Exception {
        root = Files.createTempDirectory(Path.of(a[0]).toAbsolutePath(), "of").toRealPath();
        for (var e : openers().entrySet()) open(e.getKey(), e.getValue());
        System.out.println("names that differ only in case");
        Path d = Files.createDirectory(root.resolve("case"));
        file(d, "Abc");
        line("Files.exists(abc)", () -> Files.exists(d.resolve("abc")));
        line("Files.createFile(abc)", () -> { Files.createFile(d.resolve("abc")); return "ok"; });
        line("Path Abc equals abc", () -> d.resolve("Abc").equals(d.resolve("abc")));
        line("File Abc equals abc", () -> new File("Abc").equals(new File("abc")));
        line("toRealPath(abc)", () -> d.resolve("abc").toRealPath().getFileName());
        line("Files.move(Abc, abc)", () -> { Files.move(d.resolve("Abc"), d.resolve("abc")); return Arrays.toString(d.toFile().list()); });
        line("the directory has", () -> Arrays.toString(d.toFile().list()));
        for (String n : new String[] {"CON", "NUL", "con.txt", "COM1", "end.", "end ", "a:b", "a*b", "a\\b", "é"}) name("\"" + n + "\"", n);
        System.out.println("long paths, the length in all");
        for (int len : new int[] {255, 259, 260, 300, 1000, 5000}) {
            Path p = Files.createDirectory(root.resolve("l" + len));
            StringBuilder b = new StringBuilder(p.toString());
            while (len - b.length() > 101) b.append(File.separator).append("n".repeat(99));
            Path deep = Path.of(b.toString()), f = deep.resolve("f".repeat(Math.max(1, len - b.length() - 1)));
            line(len + " Files.createDirectories, writeString", () -> { Files.createDirectories(deep); Files.writeString(f, "x"); return "ok, length " + f.toString().length(); });
            line(len + " File.mkdirs, FileOutputStream", () -> { File g = new File(f + "g"); g.getParentFile().mkdirs(); new FileOutputStream(g).close(); return "ok, length " + g.toString().length(); });
        }
        line("a name of 256 characters", () -> { Files.createFile(root.resolve("m".repeat(256))); return "ok"; });
        try (var s = Files.walk(root)) { int left = 0; for (Path p : s.sorted(Comparator.reverseOrder()).toList()) try { Files.delete(p); } catch (IOException e) { left++; } System.out.println("left over: " + left); }
    }
}
