import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** What the JDK makes of the many ways to write a file's name on this system. */
public class Names {
    interface Asks {
        Object it() throws Exception;
    }

    static String ask(Asks a) {
        try {
            return shown(String.valueOf(a.it()));
        } catch (Exception e) {
            return e.getClass().getSimpleName();
        }
    }

    static Path dir;

    /** Without what differs from machine to machine, and with only ASCII. */
    static String shown(String s) {
        String at = dir == null ? "" : dir.toString();
        if (!at.isEmpty()) {
            s = s.replace(at, "DIR").replace(at.replace('\\', '/'), "DIR");
        }
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            b.append(c < 32 || c > 126 ? String.format("\\u%04x", (int) c) : String.valueOf(c));
        }
        return b.toString();
    }

    static String read(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path given = Files.createTempDirectory("names").toRealPath();
        dir = given;
        System.out.println(System.getProperty("os.name") + " " + System.getProperty("os.version") + " java " + System.getProperty("java.version"));
        Path base = Files.createDirectory(given.resolve("base"));
        Files.writeString(given.resolve("outside.txt"), "outside");
        Files.writeString(base.resolve("sample.txt"), "sample");
        Files.writeString(base.resolve("longer-name.html"), "longer");
        Files.createDirectory(base.resolve("sub"));
        Files.writeString(base.resolve("sub").resolve("inner.txt"), "inner");
        Files.createDirectory(base.resolve("UP-DIR"));
        Files.writeString(base.resolve("UP-DIR").resolve("page.xml"), "page");
        Files.writeString(base.resolve("stra\u00dfe.txt"), "street");
        Files.writeString(base.resolve("caf\u00e9.txt"), "coffee");
        Path beside = Files.createDirectory(given.resolve("base-other"));
        Files.writeString(beside.resolve("other.txt"), "other");

        System.out.println("listed " + shown(new TreeSet<>(List.of(base.toFile().list())).toString()));
        Path jar = given.resolve("classes.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("sample.txt"));
            out.write("sample".getBytes());
        }
        String abs = given.resolve("outside.txt").toString(), slashes = abs.replace('\\', '/');
        String noDrive = slashes.replaceFirst("^[A-Za-z]:", "");
        String drive = abs.length() > 1 && abs.charAt(1) == ':' ? abs.substring(0, 1) : "C";
        String[] names = {"sample.txt", "SAMPLE.TXT", "Sample.txt", "sample.txt.", "sample.txt ", "sample.txt. . ", "sample.txt...", " sample.txt",
            "sample.txt::$DATA", "sample.txt::$data", "sample.txt:", "sample.txt::", "sample.txt:other", "sample.txt:$DATA", "sample.txt/", "sample.txt\\",
            "sample.txt/.", "sample.txt\\.", "sample.txt/..", "sample.txt//", "./sample.txt", ".\\sample.txt", "//sample.txt", "\\sample.txt", "/sample.txt",
            "sample.txt\0", "sample.txt\0.png", "sample.txt%20", "sample.txt\t", "sample.txt\n", "sample.txt\u00a0", "sample.txt\u200d", "sam\u200dple.txt",
            "\ufeffsample.txt", "sample.txt?", "sample.tx?", "sample.*", "sample.<", "sample\".txt",
            "\u017fample.txt", "\uff53ample.txt", "sample\uff0etxt", "sub\uff0finner.txt", "sub\u2215inner.txt", "sub\u2216inner.txt", "sub\u00a5inner.txt",
            "SAMPLE~1.TXT", "LONGER~1.HTM", "longer~1.htm", "longer-name.HTML", "longer-name.html.", "longer-name.html ", "longer-name.htm",
            "sub/inner.txt", "sub\\inner.txt", "SUB/INNER.TXT", "sub./inner.txt", "sub /inner.txt", "sub.../inner.txt", "sub::$INDEX_ALLOCATION/inner.txt",
            "sub:$I30:$INDEX_ALLOCATION/inner.txt", "sub::$INDEX_ALLOCATION", "sub\\.\\inner.txt", "sub/./inner.txt",
            "up-dir/page.xml", "UP-DIR./page.xml", "UP-DIR /page.xml", "UP-DIR\\page.xml", "UP-DIR~1/page.xml", "UP-DIR::$INDEX_ALLOCATION/page.xml", "UP-D\u0131R/page.xml",
            "../outside.txt", "..\\outside.txt", "sub/../../outside.txt", "sub\\..\\..\\outside.txt", "sub/..\\..\\outside.txt", "missing/../sample.txt",
            "missing\\..\\sample.txt", "missing/../../outside.txt", "sample.txt/../../outside.txt", "sample.txt\\..\\..\\outside.txt", ".../outside.txt", "...\\outside.txt", ".. /outside.txt", ".. \\outside.txt",
            "..../outside.txt", "../base-other/other.txt", "..\\base-other\\other.txt",
            abs, slashes, noDrive, "/" + slashes, "//" + slashes, drive + ":sample.txt", drive + ":", drive + ":..", drive + ":outside.txt",
            "\\\\?\\" + abs, "//?/" + slashes, "\\\\.\\" + abs, "//./" + slashes, "\\\\localhost\\" + drive + "$" + noDrive.replace('/', '\\'),
            "//localhost/" + drive + "$" + noDrive, "file:" + slashes, "file:///" + slashes,
            "NUL", "nul", "NUL.txt", "nul:", "CON", "con.txt", "AUX", "aux.html", "PRN", "COM1", "COM1.txt", "com1:", "COM\u00b9", "LPT1", "CONIN$", "CONOUT$", "CLOCK$",
            "sub/nul", "sub/nul.txt", "missing/nul", "\\\\.\\NUL", "\\\\.\\C:", "\\\\.\\PhysicalDrive0", "\\\\.\\pipe\\none",
            "stra\u00dfe.txt", "strasse.txt", "STRASSE.TXT", "stra\u1e9ee.txt", "caf\u00e9.txt", "cafe\u0301.txt", "CAF\u00c9.TXT", "CAFE\u0301.TXT",
            "", ".", "..", " ", "...", "~", "%2e%2e/outside.txt", "\ud800", "a\ud800b"};
        try (URLClassLoader files = new URLClassLoader(new URL[] {base.toUri().toURL()}, null);
             URLClassLoader jars = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            for (String name : names) {
                System.out.println("== \"" + shown(name) + "\"");
                System.out.println("  Path.of            " + ask(() -> Path.of(name)) + "  absolute " + ask(() -> Path.of(name).isAbsolute())
                    + "  names " + ask(() -> Path.of(name).getNameCount()) + "  last " + ask(() -> Path.of(name).getFileName()) + "  File.getName " + ask(() -> new File(name).getName()));
                System.out.println("  resolve            " + ask(() -> base.resolve(name)) + "  normal " + ask(() -> base.resolve(name).normalize())
                    + "  inside " + ask(() -> base.resolve(name).normalize().startsWith(base)));
                System.out.println("  Files              exists " + ask(() -> Files.exists(base.resolve(name))) + "  file " + ask(() -> Files.isRegularFile(base.resolve(name)))
                    + "  hidden " + ask(() -> Files.isHidden(base.resolve(name))) + "  size " + ask(() -> Files.size(base.resolve(name))) + "  read " + (device(name) ? "-" : ask(() -> read(Files.readAllBytes(base.resolve(name)))))
                    + "  real " + ask(() -> base.resolve(name).toRealPath()) + "  itself " + ask(() -> base.resolve(name).toRealPath(LinkOption.NOFOLLOW_LINKS)));
                File f = new File(base.toFile(), name);
                System.out.println("  File               " + shown(f.getPath()) + "  exists " + f.exists() + "  file " + f.isFile() + "  length " + f.length()
                    + "  read " + (device(name) ? "-" : ask(() -> {
                        try (var in = new java.io.FileInputStream(f)) {
                            return read(in.readAllBytes());
                        }
                    })) + "  canonical " + ask(f::getCanonicalPath) + "  inside " + ask(() -> f.getCanonicalPath().startsWith(base + File.separator)));
                System.out.println("  class path         " + ask(() -> files.getResource(name)) + "  read " + (device(name) ? "-" : ask(() -> {
                    try (var in = files.getResourceAsStream(name)) {
                        return in == null ? "null" : read(in.readAllBytes());
                    }
                })) + "  jar " + ask(() -> jars.getResource(name) != null));
            }
        }
        System.out.println("== made");
        Path made = Files.createDirectory(given.resolve("made"));
        for (String name : new String[] {"a.", "b ", "c:d", "e::$DATA", "NUL", "nul.txt", "com1", "g\\h", "i\0j", "k?", "l|m", "n\u200d", "caf\u00e9", "cafe\u0301", "STRASSE", "stra\u00dfe", "x".repeat(255), "x".repeat(256), "\u00e9".repeat(200)}) {
            System.out.println("  " + (name.length() > 40 ? name.length() + " " : "") + shown(name.substring(0, Math.min(name.length(), 40))) + ": "
                + ask(() -> Files.writeString(made.resolve(name), "1", java.nio.file.StandardOpenOption.CREATE_NEW).getFileName().toString().length()) + "  listed " + shown(short_(new TreeSet<>(List.of(made.toFile().list())).toString())));
        }
    }

    static String short_(String s) {
        return s.replace("x".repeat(255), "x*255").replace("\u00e9".repeat(200), "e*200");
    }

    /** One that would wait for somebody to type. */
    static boolean device(String name) {
        String n = name.toUpperCase();
        return n.startsWith("CON") || n.startsWith("AUX") || n.startsWith("COM") || n.contains("PHYSICALDRIVE") || n.contains("PIPE") || n.startsWith("\\\\.\\C:");
    }
}
