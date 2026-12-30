package nz.rd.determino.world;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/** The way into the library. */
final class Native {
    static {
        load();
    }

    private Native() {}

    private static native String[] ask(long world, String what, String[] words);

    static List<String> answer(long world, String what, Object... words) {
        String[] texts = new String[words.length];
        for (int i = 0; i < words.length; i++) {
            texts[i] = String.valueOf(words[i]);
        }
        String[] answer = ask(world, what, texts);
        return switch (answer[0]) {
            case "yes" -> List.of(answer).subList(1, answer.length);
            case "native memory" -> throw new NativeMemoryException(answer[1]);
            case "not modelled" -> throw new NotModelledException(answer[1]);
            default -> throw new IllegalArgumentException(answer[1]);
        };
    }

    /**
     * The system property {@code determino.library} names the library file. If not set, the file is the one in the jar.
     */
    private static void load() {
        String file = System.getProperty("determino.library");
        if (file != null) {
            System.load(Path.of(file).toAbsolutePath().toString());
            return;
        }
        String name = System.mapLibraryName("determino_java");
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT).split(" ")[0];
        String resource = "/native/" + os + "-" + System.getProperty("os.arch") + "/" + name;
        try (InputStream in = Native.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new UnsatisfiedLinkError("no " + resource + " on the class path, and -Ddetermino.library is not set");
            }
            Path copy = Files.createTempFile("determino", name);
            copy.toFile().deleteOnExit();
            Files.copy(in, copy, StandardCopyOption.REPLACE_EXISTING);
            System.load(copy.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
