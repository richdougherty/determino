import java.io.*;
import java.nio.file.*;
import java.util.*;

/** What a system answers for paths through links, for letters in either case, and (on Windows) which short names it gives. */
class Links {
    static Path root;

    static String say(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.replace(root.toString(), "ROOT").toCharArray()) b.append(c < 32 || c > 126 ? String.format("\\u%04x", (int) c) : "" + c);
        return b.toString();
    }

    interface Asks { Object ask() throws Exception; }

    static String of(Asks asks) {
        try { return say("" + asks.ask()); } catch (Throwable e) { return e.getClass().getSimpleName(); }
    }

    static void path(String name) {
        File file = new File(root.toFile(), "in" + File.separator + name);
        System.out.println(say(name) + ": canonical " + of(file::getCanonicalPath) + "  exists " + file.exists()
            + "  real " + of(() -> file.toPath().toRealPath()) + "  itself " + of(() -> file.toPath().toRealPath(LinkOption.NOFOLLOW_LINKS))
            + "  link " + of(() -> Files.isSymbolicLink(file.toPath())) + "  target " + of(() -> Files.readSymbolicLink(file.toPath())));
    }

    public static void main(String[] args) throws Exception {
        System.out.println(System.getProperty("os.name") + " " + System.getProperty("os.version") + " java " + System.getProperty("java.version"));
        root = Files.createTempDirectory("links").toRealPath();
        Path in = Files.createDirectories(root.resolve("in"));
        Files.createDirectories(in.resolve("dir/below"));
        Files.writeString(root.resolve("file.txt"), "text");
        Files.writeString(in.resolve("dir/inner.txt"), "text");
        for (String[] link : new String[][] {{"up", ".."}, {"here", "."}, {"here/up2", ".."}, {"todir", "dir"}, {"tofile", "../file.txt"}, {"tofull", root.toString()}, {"tonone", "none"}, {"dir/two", "../.."},
                {"loop1", "loop2"}, {"loop2", "loop1"}, {"slash", "../"}, {"back", "..\\"}, {"mid", "dir/../.."}, {"backmid", "dir\\below"}})
            System.out.println("link " + link[0] + " -> " + say(link[1]) + ": " + of(() -> { Files.createSymbolicLink(in.resolve(link[0]), Path.of(link[1])); return "made"; }));
        if (File.separatorChar == '\\') {
            Process made = new ProcessBuilder("cmd", "/c", "mklink", "/J", in.resolve("joined").toString(), root.toString()).redirectErrorStream(true).start();
            made.getInputStream().readAllBytes();
            System.out.println("junction: " + made.waitFor());
        }
        for (String name : new String[] {"up", "up/file.txt", "up/new.txt", "UP/file.txt", "UP/new.txt", "here", "here/dir/inner.txt", "up2/file.txt", "here/up2/file.txt", "todir", "todir/inner.txt", "todir/../dir", "todir/new", "tofile", "TOFILE",
                "tofull/file.txt", "tofull/new.txt", "tonone", "tonone/x", "dir/two/file.txt", "dir/two/new/x", "loop1", "loop1/x", "slash/file.txt", "back/file.txt", "mid/file.txt", "backmid", "backmid/x", "joined", "joined/file.txt", "joined/new.txt", "up/in/up/file.txt"})
            path(name);
        cases();
        if (File.separatorChar == '\\') shorts();
    }

    /** For each letter with another case, whether a file named with one is there under the other. Only those unlike a plain comparison are printed. */
    static void cases() throws Exception {
        Path dir = Files.createDirectory(root.resolve("cases"));
        StringBuilder same = new StringBuilder(), apart = new StringBuilder();
        int count = 0;
        for (int c = 0x80; c < 0x20000; c++) {
            if (c >= 0xd800 && c < 0xe000 || !Character.isDefined(c)) continue;
            TreeSet<String> others = new TreeSet<>();
            String self = Character.toString(c);
            for (String o : new String[] {Character.toString(Character.toUpperCase(c)), Character.toString(Character.toLowerCase(c)), Character.toString(Character.toLowerCase(Character.toUpperCase(c))), Character.toString(Character.toTitleCase(c)), self.toUpperCase(Locale.ROOT), self.toLowerCase(Locale.ROOT)})
                if (!o.equals(self)) others.add(o);
            if (others.isEmpty()) continue;
            Path made = dir.resolve("x" + self + "y");
            try { Files.writeString(made, ""); } catch (IOException | InvalidPathException e) { apart.append(' ').append(say(self)).append("!"); continue; }
            for (String o : others) {
                count++;
                boolean there;
                try { there = Files.exists(dir.resolve("x" + o + "y")); } catch (InvalidPathException e) { there = false; }
                boolean plain = o.codePointCount(0, o.length()) == 1 && Character.toUpperCase(o.codePointAt(0)) == Character.toUpperCase(c);
                if (there && !plain) same.append(' ').append(say(self)).append('=').append(say(o));
                if (!there && plain) apart.append(' ').append(say(self)).append('/').append(say(o));
            }
            Files.delete(made);
        }
        System.out.println("letters: " + count + " pairs");
        System.out.println("one file though the upper cases differ:" + same);
        System.out.println("two files though the upper cases are the same:" + apart);
        for (String[] two : new String[][] {{"k", "\u212a"}, {"s", "\u017f"}, {"i", "\u0131"}, {"i", "\u0130"}, {"\u00e5", "\u212b"}, {"\u00b5", "\u03bc"}, {"\u00df", "ss"}, {"\u00e9", "e\u0301"}, {"\ufb01", "fi"}, {"A", "\uff21"}, {"\u03c3", "\u03c2"}, {"a", "a\u200d"}, {"a", "a\u00ad"}, {"a", "a\ufeff"}}) {
            Path made = dir.resolve("x" + two[0]);
            Files.writeString(made, "");
            System.out.println(say(two[0]) + " and " + say(two[1]) + ": " + (Files.exists(dir.resolve("x" + two[1])) ? "one file" : "two files"));
            Files.delete(made);
        }
    }

    static void shorts() throws Exception {
        Path dir = Files.createDirectory(root.resolve("shorts"));
        for (String name : new String[] {"longer-name.html", "longer-name2.html", "longer-name3.html", "longer-name4.html", "longer-name5.html", "longer-name6.html", ".hidden", ".git", ".gitignore", "WEB-INF", "META-INF", "with space.txt", "a+b,c;d=e[f].txt", "UPPER.TXT", "Mixed.Txt",
                "two.dots.txt", "noextension-at-all", "short.html", "caf\u00e9.txt", "\u4e2d\u6587.txt", "a.b.c", "x.properties", "..leading", "trailing~1", "LONGER~9.HTM", "12345678.123", "123456789.123", "web.config", "application.properties", "application.yml", "id_rsa", "authorized_keys", "~a", "a~b.html"})
            try { Files.writeString(dir.resolve(name), ""); } catch (IOException e) { System.out.println(say(name) + ": " + e.getClass().getSimpleName()); }
        Process list = new ProcessBuilder("cmd", "/u", "/c", "dir", "/x", "/a", "/on", dir.toString()).redirectErrorStream(true).start();
        for (String line : new String(list.getInputStream().readAllBytes(), "UTF-16LE").split("\r?\n")) if (line.matches("^\\d\\d/.*")) System.out.println("short " + say(line.substring(20)));
    }
}
