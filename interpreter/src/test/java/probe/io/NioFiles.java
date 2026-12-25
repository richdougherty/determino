package probe.io;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** java.nio.file.Files: write, read, buffered reader and writer, directories, move, delete, a temporary file. */
public class NioFiles {
    public static Object run() throws Exception {
        StringBuilder s = new StringBuilder();
        Path d = Files.createDirectory(Path.of("d"));
        Path a = d.resolve("a.txt");
        Files.write(a, "one\ntwo\n".getBytes());
        s.append(new String(Files.readAllBytes(a)).replace('\n', '/')).append(' ').append(Files.size(a));
        try (BufferedWriter w = Files.newBufferedWriter(d.resolve("b.txt"))) {
            w.write("three");
            w.newLine();
        }
        try (BufferedReader r = Files.newBufferedReader(d.resolve("b.txt"))) {
            s.append(' ').append(r.readLine());
        }
        s.append(' ').append(Files.exists(a)).append(Files.isDirectory(d)).append(Files.exists(d.resolve("none")));
        Files.move(a, d.resolve("b.txt"), StandardCopyOption.ATOMIC_MOVE);
        s.append(' ').append(Files.readString(d.resolve("b.txt")).replace('\n', '/')).append(Files.exists(a));
        Files.move(d.resolve("b.txt"), d.resolve("c.txt"));
        try {
            Files.delete(a);
        } catch (NoSuchFileException e) {
            s.append(" gone:").append(e.getMessage());
        }
        try {
            Files.delete(d);
        } catch (java.nio.file.DirectoryNotEmptyException e) {
            s.append(" not-empty");
        }
        Path tmp = Files.createTempFile(d, "t", ".tmp");
        s.append(' ').append(tmp.getFileName());
        Files.delete(tmp);
        Files.delete(d.resolve("c.txt"));
        Files.delete(d);
        return s.append(' ').append(Files.exists(d)).toString();
    }
}
