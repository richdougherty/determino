// flags: ; seconds: 120
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** When a file's three times move (four, where there is a unix view), and what setting one does to the others. */
public class Times {
    interface Step { Object run() throws Exception; }

    static final Instant start = Instant.now();
    static Path file;
    static String was = "";

    /** A time of this run by its milliseconds from the start; another by its year or its distance. */
    static String word(FileTime t) {
        long ms = start.until(t.toInstant(), ChronoUnit.MILLIS);
        if (Math.abs(ms) < 100_000) return "+" + ms;
        return Math.abs(ms) < 200 * 3_600_000L ? Math.round(ms / 3_600_000d) + " h" : t.toString().replace("T00:00:00Z", "");
    }

    static String times(Path p) throws IOException {
        BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        String s = "created " + word(a.creationTime()) + ", changed " + word(a.lastModifiedTime()) + ", read " + word(a.lastAccessTime());
        try { return s + ", inode " + word((FileTime) Files.getAttribute(p, "unix:ctime", LinkOption.NOFOLLOW_LINKS)); } catch (UnsupportedOperationException e) { return s; }
    }

    static void say(String what, Step s) throws Exception {
        Thread.sleep(60);
        String told;
        long at = start.until(Instant.now(), ChronoUnit.MILLIS);
        try { Object o = s.run(); told = o == null ? "" : " " + o; } catch (Exception e) { told = " " + e.getClass().getSimpleName() + " \"" + e.getMessage() + "\""; }
        String now = times(file);
        System.out.println("  at +" + at + ", " + what + told + ": " + (now.equals(was) ? "as before" : now)); was = now;
    }

    static FileTime year(int y) { return FileTime.from(Instant.parse(y + "-01-01T00:00:00Z")); }
    static FileTime hours(int h) { return FileTime.from(start.minus(h, ChronoUnit.HOURS)); }
    static void set(FileTime change, FileTime access, FileTime birth) throws IOException { Files.getFileAttributeView(file, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).setTimes(change, access, birth); }
    static void read() throws IOException { Files.readAllBytes(file); }
    static void fresh(String title) throws IOException { System.out.println(title); file = Files.createTempFile("times", ""); Files.write(file, new byte[10_000]); was = times(file); System.out.println("  " + was); }

    public static void main(String[] args) throws Exception {
        System.out.println(System.getProperty("os.name") + ", " + Files.getFileStore(Files.createTempFile("times", "")));
        fresh("Reads and writes, a new file");
        say("read", () -> { read(); return null; }); say("read again", () -> { read(); return null; });
        say("written", () -> { Files.write(file, new byte[10_000]); return null; }); say("read", () -> { read(); return null; }); say("read again", () -> { read(); return null; });
        say("appended", () -> { Files.write(file, new byte[1], StandardOpenOption.APPEND); return null; });
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            say("opened, nothing read", () -> null); say("read at its end", () -> c.read(ByteBuffer.allocate(1), 1 << 20));
            say("one byte read by the channel", () -> c.read(ByteBuffer.allocate(1), 0)); say("nothing written", () -> c.write(ByteBuffer.allocate(0), 0)); say("one byte written", () -> c.write(ByteBuffer.allocate(1), 0));
            say("one byte read", () -> c.read(ByteBuffer.allocate(1), 0)); say("a transfer from it", () -> c.transferTo(0, 1, FileChannel.open(Files.createTempFile("times", ""), StandardOpenOption.WRITE)));
            var m = c.map(FileChannel.MapMode.READ_WRITE, 0, 4096); say("mapped", () -> null); say("read by the map", () -> m.get(5)); say("written by the map", () -> { m.put(5, (byte) 1); return null; }); say("the map forced", () -> { m.force(); return null; });
            say("cut to the same size", () -> { c.truncate(c.size()); return null; }); say("cut", () -> { c.truncate(5000); return null; });
        }
        say("closed", () -> null);
        say("copied from", () -> { Files.copy(file, file.resolveSibling(file.getFileName() + "copy"), StandardCopyOption.REPLACE_EXISTING); return null; });
        say("moved", () -> { file = Files.move(file, file.resolveSibling(file.getFileName() + "moved")); return null; });
        say("a second name", () -> { Files.createLink(file.resolveSibling(file.getFileName() + "second"), file); return null; });
        say("set read-only and back", () -> file.toFile().setReadOnly() + " " + file.toFile().setWritable(true));
        for (int[] h : new int[][] {{3, 5}, {5, 3}, {4, 4}, {50, 60}, {60, 50}}) {
            fresh("Changed " + h[0] + " hours ago, read " + h[1] + " hours ago");
            say("set so", () -> { set(hours(h[0]), hours(h[1]), null); return null; }); say("read", () -> { read(); return null; }); say("read again", () -> { read(); return null; });
        }
        fresh("Setting times");
        say("birth 2017", () -> { set(null, null, year(2017)); return null; }); say("change 2015", () -> { set(year(2015), null, null); return null; }); say("change 2020", () -> { set(year(2020), null, null); return null; });
        say("access 2010", () -> { set(null, year(2010), null); return null; }); say("access 2025", () -> { set(null, year(2025), null); return null; }); say("birth 2022, after the change", () -> { set(null, null, year(2022)); return null; });
        say("written", () -> { Files.write(file, new byte[1]); return null; }); say("change 1970", () -> { set(year(1970), null, null); return null; }); say("change 1960", () -> { set(year(1960), null, null); return null; });
        say("birth 1950", () -> { set(null, null, year(1950)); return null; }); say("change 2016, access 2018, birth 2019, in one call", () -> { set(year(2016), year(2018), year(2019)); return null; }); say("change 2300", () -> { set(year(2300), null, null); return null; });
        fresh("Setting the change first"); say("change 2015", () -> { set(year(2015), null, null); return null; }); say("change 2020", () -> { set(year(2020), null, null); return null; });
        fresh("Setting the access first"); say("access 2010", () -> { set(null, year(2010), null); return null; });
        fresh("Copied with its times"); say("change 2015, access 2016, birth 2014", () -> { set(year(2015), year(2016), year(2014)); return null; });
        say("the copy", () -> times(Files.copy(file, file.resolveSibling(file.getFileName() + "copy"), StandardCopyOption.COPY_ATTRIBUTES)));
        fresh("A directory"); file = Files.createTempDirectory("times"); say("new", () -> null); say("a file made in it", () -> { Files.createFile(file.resolve("a")); return null; });
        for (int i = 0; i < 2; i++) say("listed", () -> { try (var l = Files.list(file)) { return l.count(); } }); say("a file in it written", () -> { Files.write(file.resolve("a"), new byte[5]); return null; }); say("a file in it renamed", () -> { Files.move(file.resolve("a"), file.resolve("b")); return null; }); say("listed", () -> { try (var l = Files.list(file)) { return l.count(); } });
        say("a file in it deleted", () -> { Files.delete(file.resolve("b")); return null; });
        try {
            Path to = Files.createTempFile("times", "");
            fresh("A symbolic link"); file = Files.createSymbolicLink(file.resolveSibling(file.getFileName() + "link"), to); say("new", () -> null); say("read by it", () -> { Files.readAllBytes(file); return null; }); say("its text read", () -> { Files.readSymbolicLink(file); return null; });
            say("its own times set", () -> { set(year(2015), year(2016), year(2014)); return null; }); System.out.println("  what it leads to: " + times(to));
        } catch (IOException e) { System.out.println("  " + e); }
    }
}
