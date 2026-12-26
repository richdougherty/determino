// flags: ; seconds: 60
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;

/** Which names a file may have, by {@code java.io} and by {@code java.nio.file}, and what the directory then says it is called. */
public class Names {
    public static void main(String[] args) throws IOException {
        System.out.println("separator " + File.separator + ", path separator " + File.pathSeparator + ", default charset "
                + java.nio.charset.Charset.defaultCharset() + ", file names " + System.getProperty("sun.jnu.encoding"));
        List<String> names = List.of("plain", "Case", "two words", " before", "after ", "dot.", "..dots", "a:b", "a*b", "a?b", "a|b", "a<b",
                "a\"b", "a\\b", "a\nb", "a\tb", "CON", "con.txt", "NUL", "COM1", "aux.c", "\u00e9 as one", "e\u0301 as two", "\u4e2d", "\ud83d\ude00",
                "x".repeat(255), "x".repeat(256), "\u4e2d".repeat(85), "\u4e2d".repeat(86));
        for (String name : names) {
            System.out.println(shown(name) + ": Files " + nio(name) + "; File " + io(name));
        }
        Path dir = Files.createTempDirectory("names");
        Files.writeString(dir.resolve("Abc"), "1");
        System.out.println("Abc is there: abc exists " + Files.exists(dir.resolve("abc")) + ", equals as a Path "
                + dir.resolve("abc").equals(dir.resolve("Abc")) + ", as a File "
                + new File("abc").equals(new File("Abc")));
        for (int length : new int[] {200, 259, 260, 1000, 4000, 5000}) {
            Path deep = Files.createTempDirectory("deep");
            String how;
            try {
                while (deep.toString().length() < length) {
                    deep = deep.resolve("d".repeat(Math.max(1, Math.min(100, length - deep.toString().length() - 1))));
                    Files.createDirectory(deep);
                }
                how = "ok";
            } catch (IOException | InvalidPathException e) {
                how = said(e);
            }
            System.out.println("a path of " + length + " characters: " + how);
        }
    }

    private static String nio(String name) throws IOException {
        Path dir = Files.createTempDirectory("names");
        try {
            Files.write(dir.resolve(name), new byte[] {1});
        } catch (IOException | InvalidPathException e) {
            return said(e);
        }
        return listed(dir, name);
    }

    private static String io(String name) throws IOException {
        Path dir = Files.createTempDirectory("names");
        try (var out = new java.io.FileOutputStream(new File(dir.toFile(), name))) {
            out.write(1);
        } catch (IOException e) {
            return said(e);
        }
        return listed(dir, name);
    }

    private static String listed(Path dir, String name) {
        String[] there = dir.toFile().list();
        return there.length == 1 && there[0].equals(name) ? "ok" : "ok, listed as " + String.join(", ", List.of(there).stream().map(Names::shown).toList());
    }

    private static String said(Exception e) {
        return e.getClass().getSimpleName();
    }

    /** In ASCII, so that no console's charset matters. */
    private static String shown(String name) {
        StringBuilder s = new StringBuilder("\"");
        name.chars().limit(24).forEach(c -> s.append(c >= ' ' && c < 127 ? "" + (char) c : String.format("\\u%04x", c)));
        return s.append('"') + (name.length() > 24 ? " (" + name.length() + " chars, " + name.getBytes(StandardCharsets.UTF_8).length + " bytes)" : "");
    }
}
