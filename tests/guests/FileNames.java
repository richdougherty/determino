import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;

/** The same few files by many names: which open, and what each is called once it is resolved. */
class FileNames {
    static final String[] NAMES = {"sample.txt", "SAMPLE.TXT", "sample.txt.", "sample.txt...", "sample.txt::$DATA", "sample.txt:other",
        "sample.txt/", "sample.txt/.", "sample.txt/..", "sample.txt/../../outside.txt", "missing/../sample.txt", "missing/../../outside.txt",
        "\u017fample.txt", "sample.<", "sample\".txt", "LONGER~1.HTM", "longer~1.htm", "sub./inner.txt", "sub.../inner.txt",
        "sub::$INDEX_ALLOCATION/inner.txt", "sub:$I30:$INDEX_ALLOCATION/inner.txt", "UP-D\u0131R/page.xml", ".../outside.txt", "..\\outside.txt",
        "C:sample.txt", "NUL", "nul:", "sub/nul", "missing/nul", "strasse.txt", "CAF\u00c9.TXT", "cafe\u0301.txt"};

    static String dir;

    static String shown(String s) {
        StringBuilder out = new StringBuilder();
        s.replace(dir, "DIR").chars().forEach(c -> out.append(c < 127 ? String.valueOf((char) c) : String.format("\\u%04x", c)));
        return out.toString();
    }

    static String ask(Callable<Object> what) {
        try {
            return shown(String.valueOf(what.call()));
        } catch (Exception e) {
            return e.getClass().getSimpleName();
        }
    }

    public static void main(String[] args) throws IOException {
        Path given = Files.createTempDirectory("names").toRealPath();
        dir = given.toString();
        Path base = Files.createDirectory(given.resolve("base"));
        Files.writeString(given.resolve("outside.txt"), "outside");
        String[][] files = {{"sample.txt", "sample"}, {"longer-name.html", "longer"}, {"sub/inner.txt", "inner"}, {"UP-DIR/page.xml", "page"},
            {"stra\u00dfe.txt", "street"}, {"caf\u00e9.txt", "coffee"}};
        for (String[] file : files) {
            Files.createDirectories(base.resolve(file[0]).getParent());
            Files.writeString(base.resolve(file[0]), file[1]);
        }
        for (String name : NAMES) {
            File f = new File(base.toFile(), name);
            System.out.println(shown(name) + ": exists " + f.exists() + "  file " + f.isFile() + "  read " + ask(() -> {
                try (FileInputStream in = new FileInputStream(f)) {
                    return new String(in.readAllBytes());
                }
            }) + "  canonical " + ask(f::getCanonicalPath) + "  real " + ask(() -> base.resolve(name).toRealPath()));
        }
    }
}
