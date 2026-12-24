package examples.io;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;

/** What {@code java.nio.file.Files} does with less usual options and files: a line each, the same in a run and on a JVM. */
public final class FilesAsTheJdk {
    private FilesAsTheJdk() {}

    private static String tried(Callable<Object> c) {
        try {
            return String.valueOf(c.call());
        } catch (Exception e) {
            return e.getClass().getSimpleName();
        }
    }

    /** With an empty directory of its own to work in. */
    public static String all(String directory) throws Exception {
        Path d = Path.of(directory);
        StringBuilder s = new StringBuilder();
        // Writing: whether it makes the file, and what it leaves of one that is there.
        Path w = d.resolve("w");
        s.append("write to none: ").append(tried(() -> Files.writeString(w, "x", StandardOpenOption.WRITE)));
        s.append(' ').append(tried(() -> Files.writeString(w, "x", StandardOpenOption.APPEND)));
        s.append(' ').append(Files.exists(w));
        for (StandardOpenOption o : List.of(
                StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.APPEND,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ)) {
            Files.writeString(w, "abcdef");
            s.append("\n").append(o).append(": ").append(tried(() -> {
                Files.writeString(w, "XY", o);
                return Files.readString(w);
            }));
            Files.writeString(w, "abcdef");
            s.append(' ').append(tried(() -> {
                try (OutputStream out = Files.newOutputStream(w, o)) {
                    out.write('X');
                    out.write('Y');
                }
                return Files.readString(w);
            }));
        }
        s.append("\nappend and truncate: ").append(tried(() -> Files.writeString(
                w, "x", StandardOpenOption.APPEND, StandardOpenOption.TRUNCATE_EXISTING)));
        // A directory where a file is meant.
        Path sub = Files.createDirectory(d.resolve("sub"));
        s.append("\nto a directory: ").append(tried(() -> Files.writeString(sub, "x")));
        s.append(' ').append(tried(() -> Files.newOutputStream(sub)));
        s.append(' ').append(Files.isDirectory(sub)).append(Files.isRegularFile(sub));
        // Text that isn't.
        Path t = Files.write(d.resolve("t"), new byte[] {'a', '\n', (byte) 0xff, '\n'});
        s.append("\nnot UTF-8: ").append(tried(() -> Files.readString(t)));
        s.append(' ').append(tried(() -> Files.readAllLines(t)));
        s.append(' ').append(tried(() -> Files.lines(t).count() + Files.lines(t).toList().size()));
        s.append(' ').append(tried(() -> Files.readString(t, StandardCharsets.ISO_8859_1).length()));
        s.append(' ').append(tried(() -> Files.writeString(t, "\u00e9", StandardCharsets.US_ASCII)));
        s.append(' ').append(tried(() -> Files.write(t, List.of("\ud800"))));
        s.append("\nlines to sort: ").append(tried(() -> {
            List<String> lines = Files.readAllLines(Files.write(t, List.of("b", "a")));
            Collections.sort(lines);
            return lines;
        }));
        // Copying.
        Path into = Files.writeString(sub.resolve("in"), "in");
        s.append("\ncopy a directory: ").append(tried(() -> Files.list(Files.copy(sub, d.resolve("copy"))).count()));
        s.append(' ').append(tried(() -> Files.copy(sub, d.resolve("copy"))));
        s.append(' ').append(tried(() -> Files.isRegularFile(
                Files.copy(into, d.resolve("copy"), StandardCopyOption.REPLACE_EXISTING))));
        s.append(' ').append(tried(() -> Files.copy(into, sub, StandardCopyOption.REPLACE_EXISTING)));
        s.append("\ncopy onto itself: ").append(tried(() -> Files.readString(Files.copy(into, into))));
        // Read only: whether it can be written isn't asked, as root may on a JVM; what is made next in its place can.
        Path r = Files.writeString(d.resolve("r"), "x");
        r.toFile().setReadOnly();
        Files.delete(r);
        s.append("\nin a read-only file's place: ").append(Files.readString(Files.writeString(r, "new")))
                .append(' ').append(Files.isWritable(r));
        Files.writeString(Path.of("/dev/null"), "x");
        s.append("\n/dev/null: ").append(Files.readAllBytes(Path.of("/dev/null")).length);
        s.append("\nviews: ").append(Files.getFileAttributeView(r, BasicFileAttributeView.class).name());
        s.append(' ').append(Files.getFileAttributeView(r, PosixFileAttributeView.class).name());
        s.append(' ').append(Files.getFileAttributeView(r, FileOwnerAttributeView.class).name());
        s.append("\nowner's name: ").append(Files.getOwner(r).toString().equals(Files.getOwner(r).getName()));
        return s.toString();
    }

    /** What a run's disk says that a JVM's needn't: its owner and store by name, a read-only file as root doesn't see it. */
    public static String own() throws Exception {
        Path r = Files.writeString(Path.of("/tmp/r"), "x");
        r.toFile().setReadOnly();
        return Files.getOwner(r) + ", " + Files.getFileStore(r) + ", " + Files.isWritable(r) + ", "
                + tried(() -> Files.writeString(r, "y")) + ", " + tried(() -> Files.newOutputStream(r));
    }

    /** Options in arrays made for the call, whose stores a store buffer may still hold. */
    public static String optionsJustStored() throws Exception {
        Path dir = Files.createTempDirectory("options");
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        Files.writeString(a, "1", StandardOpenOption.CREATE_NEW);
        Files.write(a, new byte[] {'2'}, StandardOpenOption.APPEND);
        Files.newOutputStream(b, StandardOpenOption.CREATE, StandardOpenOption.WRITE).close();
        Files.copy(a, b, StandardCopyOption.REPLACE_EXISTING);
        Files.move(b, a, StandardCopyOption.REPLACE_EXISTING);
        try (var c = Files.newByteChannel(a, StandardOpenOption.READ)) {
            return c.size() + " " + Files.readString(a);
        }
    }
}
