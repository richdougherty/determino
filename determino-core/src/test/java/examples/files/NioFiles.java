package examples.files;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.stream.Collectors;

/** java.nio.file.Files over the sandbox's files: what storage code (Ratis, for one) uses. */
public class NioFiles {
    static String read(Path p) throws IOException {
        try (InputStream in = Files.newInputStream(p)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static void write(Path p, String s, StandardOpenOption... o) throws IOException {
        try (OutputStream out = Files.newOutputStream(p, o)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void main(String[] args) throws Exception {
        Path d = Path.of("/data/a/b");
        Files.createDirectories(d);
        Files.createDirectories(d); // fine twice
        write(d.resolve("x"), "hello");
        write(d.resolve("x"), "hi"); // truncates
        System.out.println("x: " + read(d.resolve("x")));
        write(d.resolve("x"), " there", StandardOpenOption.APPEND);
        System.out.println("x: " + read(d.resolve("x")));
        try {
            write(d.resolve("x"), "no", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (FileAlreadyExistsException e) {
            System.out.println("create new: exists");
        }
        write(d.resolve("y.tmp"), "new");
        Files.move(d.resolve("y.tmp"), d.resolve("x"), StandardCopyOption.ATOMIC_MOVE);
        System.out.println("after move x: " + read(d.resolve("x")) + ", tmp " + Files.exists(d.resolve("y.tmp")));
        try {
            write(d.resolve("z"), "z");
            Files.move(d.resolve("z"), d.resolve("x"));
        } catch (FileAlreadyExistsException e) {
            System.out.println("move without replace: exists");
        }
        Files.createDirectory(Path.of("/data/c"));
        Files.move(Path.of("/data/a"), Path.of("/data/c/a2"), StandardCopyOption.REPLACE_EXISTING);
        System.out.println("list /data: " + Files.list(Path.of("/data")).map(p -> p.getFileName().toString()).collect(Collectors.toList()));
        System.out.println("list moved: " + Files.list(Path.of("/data/c/a2/b")).map(p -> p.getFileName().toString()).collect(Collectors.toList()));
        try {
            Files.delete(Path.of("/data/c"));
        } catch (DirectoryNotEmptyException e) {
            System.out.println("delete: not empty");
        }
        StringBuilder order = new StringBuilder();
        Files.walkFileTree(Path.of("/data"), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                order.append(file).append(' ');
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                order.append(dir).append(' ');
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
        System.out.println("walk: " + order.toString().trim());
        System.out.println("gone: " + !Files.exists(Path.of("/data")));
        try {
            Files.delete(Path.of("/data"));
        } catch (NoSuchFileException e) {
            System.out.println("delete: no such file");
        }
        Files.createDirectories(Path.of("/made"));
        Files.createFile(Path.of("/made/f"));
        System.out.println("createFile: " + Files.isRegularFile(Path.of("/made/f")) + " " + Files.size(Path.of("/made/f")));
        try {
            Files.createFile(Path.of("/made/f"));
        } catch (FileAlreadyExistsException e) {
            System.out.println("createFile again: exists");
        }
        try {
            Files.createFile(Path.of("/nowhere/f"));
        } catch (NoSuchFileException e) {
            System.out.println("createFile without its directory: no such file");
        }
        write(Path.of("/made/text"), "one\ntwo\n");
        try (java.io.BufferedReader r = Files.newBufferedReader(Path.of("/made/text"))) {
            System.out.println("newBufferedReader: " + r.readLine() + " " + r.readLine() + " " + r.readLine());
        }
        System.out.println("readString: " + Files.readString(Path.of("/made/text")).length());
        Files.setLastModifiedTime(Path.of("/made/f"), java.nio.file.attribute.FileTime.fromMillis(1234));
        System.out.println("lastModified: " + Files.getLastModifiedTime(Path.of("/made/f")).toMillis() + " " + Files.getLastModifiedTime(Path.of("/made/text")).toMillis());
    }
}
