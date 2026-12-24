package examples.files;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;

/** Files that are renamed, deleted, replaced and written while they are open, by the thread that has them open or another. */
public class OpenFiles {
    private static String attempt(Callable<?> c) {
        try {
            return String.valueOf(c.call());
        } catch (Exception e) {
            return e.getClass().getSimpleName();
        }
    }

    /** What a program answers with {@code dir}, a fresh directory, to work in; the same on a JVM. */
    public static String alone(String program, String dir) throws Exception {
        Path f = Path.of(dir, "f"), g = Path.of(dir, "g");
        Files.writeString(f, "old");
        switch (program) {
            case "write to a deleted file" -> {
                try (FileOutputStream o = new FileOutputStream(f.toFile(), true)) {
                    Files.delete(f);
                    return attempt(() -> {
                        o.write('x');
                        o.getFD().sync();
                        return "written";
                    }) + " " + Files.exists(f);
                }
            }
            case "read a deleted file" -> {
                try (FileInputStream i = new FileInputStream(f.toFile())) {
                    i.read();
                    Files.delete(f);
                    return attempt(() -> i.available() + " " + new String(i.readAllBytes()));
                }
            }
            case "write to a renamed log" -> {
                try (FileOutputStream o = new FileOutputStream(f.toFile(), true)) {
                    o.write('1');
                    Files.move(f, g);
                    return attempt(() -> {
                        o.write('2');
                        return "written";
                    }) + " " + Files.readString(g) + " " + Files.exists(f);
                }
            }
            case "read a file another replaces" -> {
                try (FileInputStream i = new FileInputStream(f.toFile())) {
                    Files.writeString(g, "new!");
                    Files.move(g, f, StandardCopyOption.REPLACE_EXISTING);
                    return attempt(() -> new String(i.readAllBytes())) + " " + Files.readString(f);
                }
            }
            case "read a file a copy replaces" -> {
                try (FileInputStream i = new FileInputStream(f.toFile())) {
                    Files.writeString(g, "new!");
                    Files.copy(g, f, StandardCopyOption.REPLACE_EXISTING);
                    return attempt(() -> new String(i.readAllBytes())) + " " + Files.readString(f);
                }
            }
            case "read a file being written over" -> {
                try (FileInputStream i = new FileInputStream(f.toFile())) {
                    Files.writeString(f, "new!");
                    return attempt(() -> new String(i.readAllBytes())) + " " + Files.readString(f);
                }
            }
            case "write to a deleted file with another in its place" -> {
                try (FileOutputStream o = new FileOutputStream(f.toFile(), true)) {
                    Files.delete(f);
                    Files.writeString(f, "n");
                    return attempt(() -> {
                        o.write('x');
                        return "written";
                    }) + " " + Files.readString(f);
                }
            }
            case "a deleted RandomAccessFile" -> {
                try (RandomAccessFile o = new RandomAccessFile(f.toFile(), "rw")) {
                    Files.delete(f);
                    return attempt(() -> {
                        o.seek(1);
                        o.write('x');
                        o.seek(0);
                        return o.readLine() + " " + o.length();
                    });
                }
            }
            case "a channel to a deleted file" -> {
                try (FileChannel c = FileChannel.open(f, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                    Files.delete(f);
                    return attempt(() -> {
                        c.write(ByteBuffer.wrap("abc".getBytes()), 2);
                        int n = c.read(ByteBuffer.allocate(9), 0);
                        c.force(true);
                        c.truncate(1);
                        return n + " " + c.size();
                    });
                }
            }
            case "a file in a renamed directory" -> {
                Path d = Files.createDirectory(Path.of(dir, "d")), e = Path.of(dir, "e");
                try (FileOutputStream o = new FileOutputStream(d.resolve("x").toFile())) {
                    Files.move(d, e);
                    return attempt(() -> {
                        o.write('2');
                        return "written";
                    }) + " " + Files.readString(e.resolve("x"));
                }
            }
            case "delete on close" -> {
                try (FileChannel c =
                        FileChannel.open(f, StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE)) {
                    boolean there = Files.exists(f);
                    Files.writeString(f, "another");
                    c.close();
                    return there + " " + Files.exists(f);
                }
            }
            case "locks on a file and on the next at its path" -> {
                try (FileChannel a = FileChannel.open(f, StandardOpenOption.WRITE)) {
                    a.lock();
                    Files.delete(f);
                    try (FileChannel b =
                            FileChannel.open(f, StandardOpenOption.WRITE, StandardOpenOption.CREATE)) {
                        return attempt(() -> b.tryLock() != null);
                    }
                }
            }
            case "locks on one file under two names" -> {
                try (FileChannel a = FileChannel.open(f, StandardOpenOption.WRITE)) {
                    a.lock();
                    Files.move(f, g);
                    try (FileChannel b = FileChannel.open(g, StandardOpenOption.WRITE)) {
                        return attempt(() -> b.tryLock() != null);
                    }
                }
            }
            default -> throw new IllegalArgumentException(program);
        }
    }

    private static Thread started(Callable<?> c, String[] result, int i) {
        Thread t = new Thread(() -> result[i] = attempt(c));
        t.start();
        return t;
    }

    /** Two threads at one file, one with it open: what the second found. */
    public static String pair(String program) throws Exception {
        Path f = Path.of("/tmp/f"), g = Path.of("/tmp/g");
        Files.writeString(f, "old");
        FileOutputStream o = new FileOutputStream("/tmp/f", true);
        FileInputStream i = new FileInputStream("/tmp/f");
        if (program.startsWith("renamed")) {
            Files.move(f, g);
        }
        Callable<?> writes = () -> {
            o.write('1');
            o.write('2');
            return "";
        };
        Callable<?> reads = () -> "" + i.read() + i.read();
        Callable<?> one, two;
        switch (program) {
            case "write, readString" -> {
                one = writes;
                two = () -> Files.readString(f);
            }
            case "renamed, write, readString" -> {
                one = writes;
                two = () -> Files.readString(g);
            }
            case "write, size" -> {
                one = writes;
                two = () -> Files.size(f);
            }
            case "writeString, read" -> {
                one = () -> Files.writeString(f, "new");
                two = reads;
            }
            case "truncating open, read" -> {
                one = () -> new FileOutputStream("/tmp/f");
                two = reads;
            }
            case "writeString, readString" -> {
                one = () -> Files.writeString(f, "new");
                two = () -> Files.readString(f);
            }
            case "replacing copy, readString" -> {
                Files.writeString(g, "new");
                one = () -> Files.copy(g, f, StandardCopyOption.REPLACE_EXISTING);
                two = () -> Files.readString(f);
            }
            case "rename over it, readString" -> {
                Files.writeString(g, "new");
                one = () -> Files.move(g, f, StandardCopyOption.ATOMIC_MOVE);
                two = () -> Files.readString(f);
            }
            default -> throw new IllegalArgumentException(program);
        }
        String[] found = new String[2];
        Thread a = started(one, found, 0), b = started(two, found, 1);
        a.join();
        b.join();
        return found[1];
    }
}
