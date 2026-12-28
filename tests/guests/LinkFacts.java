import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.stream.Collectors;

/** Symbolic links to files, directories, each other and nothing: what each call does with the link and what with its target. */
public class LinkFacts {
    interface Step { Object run() throws Exception; }

    static Path at;

    static String plain(Object o) {
        return String.valueOf(o).replace(at.toString(), "AT");
    }

    static void say(String what, Step s) {
        String told;
        try {
            told = plain(s.run());
        } catch (Throwable e) {
            told = e.getClass().getName() + " \"" + plain(e.getMessage()) + "\"";
        }
        System.out.println("  " + what + ": " + told);
    }

    static String about(Path p, LinkOption... how) throws Exception {
        BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, how);
        // That of a link with a whole path is told without the directory's.
        long size = a.isSymbolicLink() && a.size() > at.toString().length() ? a.size() - at.toString().length() : a.size();
        return (a.isSymbolicLink() ? "link" : a.isDirectory() ? "directory" : a.isRegularFile() ? "file" : "other") + " " + size
                + (a.fileKey() == null ? "" : " keyed");
    }

    static void link(String name, String to) {
        say(name + " -> " + plain(to), () -> Files.createSymbolicLink(at.resolve(name), Path.of(to)));
    }

    public static void main(String[] args) throws Exception {
        at = Files.createTempDirectory("links").toRealPath();
        System.out.println(System.getProperty("os.name"));
        Files.writeString(at.resolve("file"), "text");
        Files.createDirectory(at.resolve("dir"));
        Files.writeString(at.resolve("dir").resolve("in"), "inner");
        link("f", "file"); link("d", "dir"); link("n", "nothing"); link("o", "o"); link("two", "f"); link("abs", at.resolve("file").toString());
        link("up", "dir" + File.separator + ".." + File.separator + "file"); link("slash", "dir/in"); link("f", "file"); link("late", "later");
        Files.createDirectory(at.resolve("later")); Files.writeString(at.resolve("later").resolve("x"), "x");
        for (String n : new String[] {"f", "d", "n", "o", "two", "abs", "up", "slash", "late", "d" + File.separator + "in", "late" + File.separator + "x"}) {
            Path p = at.resolve(n);
            System.out.println(n);
            say("exists, not following", () -> Files.exists(p) + " " + Files.exists(p, LinkOption.NOFOLLOW_LINKS) + " " + Files.notExists(p));
            say("File", () -> p.toFile().exists() + " " + p.toFile().isFile() + " " + p.toFile().isDirectory() + " " + p.toFile().length() + " " + p.toFile().getCanonicalPath());
            say("attributes", () -> about(p));
            say("attributes of the link", () -> about(p, LinkOption.NOFOLLOW_LINKS));
            say("is", () -> Files.isSymbolicLink(p) + " " + Files.isDirectory(p) + " " + Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) + " " + Files.isRegularFile(p));
            say("target", () -> Files.readSymbolicLink(p));
            say("real", () -> p.toRealPath());
            say("real, not following", () -> p.toRealPath(LinkOption.NOFOLLOW_LINKS));
            say("read", () -> Files.readString(p));
            say("listed", () -> { try (var l = Files.list(p)) { return l.map(q -> q.getFileName().toString()).sorted().collect(Collectors.toList()); } });
            say("the same as file", () -> Files.isSameFile(p, at.resolve("file")));
        }
        System.out.println("Changes");
        say("written through f", () -> { Files.writeString(at.resolve("f"), "more text"); return Files.readString(at.resolve("file")) + ", f is " + about(at.resolve("f"), LinkOption.NOFOLLOW_LINKS); });
        say("written through n", () -> { Files.writeString(at.resolve("n"), "made"); return Files.exists(at.resolve("nothing")) + " " + about(at.resolve("n")); });
        say("made new where a link is", () -> Files.writeString(at.resolve("f"), "x", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
        say("opened, not following", () -> { try (FileChannel c = FileChannel.open(at.resolve("f"), java.util.Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) { return c.size(); } });
        say("a stream through o", () -> { try (var s = new FileOutputStream(at.resolve("o").toFile())) { return "opened"; } });
        say("a directory where a link is", () -> Files.createDirectory(at.resolve("d")));
        say("directories through a link", () -> Files.createDirectories(at.resolve("d").resolve("a").resolve("b")));
        say("createDirectories of a link to one", () -> Files.createDirectories(at.resolve("d")));
        say("a hard link to a link", () -> { Files.createLink(at.resolve("hard"), at.resolve("f")); return about(at.resolve("hard"), LinkOption.NOFOLLOW_LINKS); });
        say("copy of f", () -> { Files.copy(at.resolve("f"), at.resolve("c1")); return about(at.resolve("c1"), LinkOption.NOFOLLOW_LINKS); });
        say("copy of the link f", () -> { Files.copy(at.resolve("f"), at.resolve("c2"), LinkOption.NOFOLLOW_LINKS); return about(at.resolve("c2"), LinkOption.NOFOLLOW_LINKS) + " to " + Files.readSymbolicLink(at.resolve("c2")); });
        say("copy of d", () -> { Files.copy(at.resolve("d"), at.resolve("c3")); return about(at.resolve("c3"), LinkOption.NOFOLLOW_LINKS); });
        say("move of f", () -> { Files.move(at.resolve("f"), at.resolve("m")); return about(at.resolve("m"), LinkOption.NOFOLLOW_LINKS) + ", " + Files.readString(at.resolve("m")); });
        say("move of d", () -> { Files.move(at.resolve("d"), at.resolve("md")); return about(at.resolve("md"), LinkOption.NOFOLLOW_LINKS); });
        say("a file moved over a link", () -> { Files.writeString(at.resolve("t"), "t"); Files.move(at.resolve("t"), at.resolve("m"), StandardCopyOption.REPLACE_EXISTING); return about(at.resolve("m"), LinkOption.NOFOLLOW_LINKS) + ", file is still " + Files.readString(at.resolve("file")); });
        say("a file moved over a link at once", () -> { Files.writeString(at.resolve("t"), "t"); Files.move(at.resolve("t"), at.resolve("two"), StandardCopyOption.ATOMIC_MOVE); return about(at.resolve("two"), LinkOption.NOFOLLOW_LINKS); });
        say("File.renameTo of a link", () -> at.resolve("abs").toFile().renameTo(at.resolve("abs2").toFile()) + " " + Files.isSymbolicLink(at.resolve("abs2")));
        say("times of the link", () -> { Files.getFileAttributeView(at.resolve("abs2"), BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).setTimes(FileTime.fromMillis(5000), null, null); return Files.getLastModifiedTime(at.resolve("abs2"), LinkOption.NOFOLLOW_LINKS) + " " + Files.getLastModifiedTime(at.resolve("abs2")).equals(FileTime.fromMillis(5000)); });
        say("delete of a link to a file", () -> { Files.delete(at.resolve("abs2")); return Files.exists(at.resolve("file")); });
        say("delete of a link to a directory", () -> { Files.delete(at.resolve("md")); return Files.exists(at.resolve("dir").resolve("in")); });
        say("File.delete of a link to a directory", () -> at.resolve("late").toFile().delete() + " " + Files.exists(at.resolve("later").resolve("x")));
        say("delete of a link to nothing", () -> { Files.delete(at.resolve("o")); return Files.exists(at.resolve("o"), LinkOption.NOFOLLOW_LINKS); });
        link("w", "dir");
        say("walk", () -> { try (var w = Files.walk(at)) { return w.map(q -> at.relativize(q).toString().replace('\\', '/')).sorted().collect(Collectors.toList()); } });
        say("walk, following", () -> { try (var w = Files.walk(at, FileVisitOption.FOLLOW_LINKS)) { return w.map(q -> at.relativize(q).toString().replace('\\', '/')).sorted().collect(Collectors.toList()); } });
        System.out.println("A mapped file that is made shorter");
        Path big = at.resolve("big");
        Files.write(big, new byte[100_000]);
        try (RandomAccessFile f = new RandomAccessFile(big.toFile(), "rw")) {
            var b = f.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, 100_000);
            say("setLength", () -> { f.setLength(100); return f.length(); });
            say("a load within its last page", () -> b.get(200));
            say("a load behind", () -> b.get(90_000));
            say("a store behind", () -> b.put(90_000, (byte) 1) == b);
            say("force", () -> { b.force(); return "goes well"; });
            say("delete", () -> { Files.delete(big); return "goes well"; });
        }
    }
}
