import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/// What the variables of a system say of the language and the letters: for the properties, what is printed, the arguments,
/// and the names of files. Each time in a JVM of its own.
public class OfTheLocale {
    static final String LETTERS = "\u00e4\u20ac";

    static String ascii(String s) {
        var all = new StringBuilder();
        s.chars().forEach(c -> all.append(c < 128 ? "" + (char) c : String.format("\\u%04x", c)));
        return all.toString();
    }

    static void starts(List<String> variables, String word) throws Exception {
        System.out.println("== " + String.join(" ", variables));
        var command = ProcessHandle.current().info().command().get();
        var start = new ProcessBuilder(command, "-cp", System.getProperty("java.class.path"), "OfTheLocale", word);
        start.environment().keySet().removeIf(n -> n.startsWith("LC_") || n.equals("LANG") || n.endsWith("_OPTIONS"));
        for (String v : variables) start.environment().put(v.split("=")[0], v.split("=")[1]);
        var child = start.redirectErrorStream(true).start();
        System.out.println(ascii(new String(child.getInputStream().readAllBytes(), "ISO-8859-1")).strip());
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            starts(List.of("LC_ALL=C"), LETTERS);
            starts(List.of("LANG=C.UTF-8"), LETTERS);
            starts(List.of("LANG=C.UTF-8", "LC_CTYPE=C"), LETTERS);
            starts(List.of("LC_CTYPE=C.UTF-8"), LETTERS);
            return;
        }
        for (String p : new String[] {"native.encoding", "sun.jnu.encoding", "file.encoding", "user.language", "user.country"}) {
            System.out.print(System.getProperty(p) + " ");
        }
        System.out.println(Locale.getDefault() + " " + Locale.getDefault(Locale.Category.FORMAT));
        System.out.println(Charset.defaultCharset() + " " + LETTERS + " " + ascii(args[0]));
        File directory = Files.createTempDirectory("letters").toFile();
        File file = new File(directory, "a" + LETTERS);
        try (var out = new FileOutputStream(file)) {
            out.write(1);
        } catch (IOException e) {
            System.out.println(ascii(e.toString()));
        }
        System.out.println(file.exists() + " " + ascii(Arrays.toString(directory.list())));
        try {
            Path.of("a" + LETTERS);
            System.out.println("a path");
        } catch (InvalidPathException e) {
            System.out.println(ascii(e.getMessage()));
        }
        System.out.println(file.delete() + " " + directory.delete());
    }
}
