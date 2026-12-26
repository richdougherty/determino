import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.concurrent.Future;
import static java.nio.file.StandardOpenOption.*;

/** Locks on parts of a file, between processes: `holds` in one, `asks` in another. */
public class Ranges {
    static final Path FILE = Path.of("locked"), GO = Path.of("go");

    static void until(Path p) throws Exception {
        while (!Files.exists(p)) {
            Thread.sleep(1);
        }
    }

    static void step(String name) throws Exception {
        Files.createFile(Path.of(name));
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("holds")) {
            holds();
        } else if (args[0].equals("circle")) {
            circle(Integer.parseInt(args[1]));
        } else {
            asks();
        }
    }

    static void holds() throws Exception {
        Files.writeString(FILE, "0123456789");
        try (FileChannel c = FileChannel.open(FILE, READ, WRITE)) {
            FileLock some = c.lock(0, 4, false), shared = c.lock(6, 2, true);
            step("held");
            until(Path.of("asked"));
            // It loses what it has here on Linux and macOS, not on Windows.
            new FileInputStream("locked").close();
            step("closed");
            until(Path.of("asked2"));
            some.release();
            FileLock again = c.lock(0, 4, false);
            step("again");
            Thread.sleep(50);
            step("released");
            again.release();
            until(Path.of("waited"));
            again = c.lock(0, 4, false);
            step("third");
            until(Path.of("begun"));
            again.release();
            until(Path.of("done"));
        }
    }

    static String tries(FileChannel c, long from, long count, boolean shared) throws Exception {
        try (FileLock l = c.tryLock(from, count, shared)) {
            return l == null ? "no" : "yes";
        }
    }

    static String uses(FileChannel c, boolean writes, long at) {
        try {
            ByteBuffer b = ByteBuffer.wrap(new byte[] {'x'});
            return "" + (writes ? c.write(b, at) : c.read(b, at));
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    static void asks() throws Exception {
        until(Path.of("held"));
        try (FileChannel c = FileChannel.open(FILE, READ, WRITE)) {
            System.out.println(tries(c, 0, 1, true) + " " + tries(c, 3, 3, false) + " " + tries(c, 4, 2, false) + " "
                    + tries(c, 7, 9, true) + " " + tries(c, 7, 9, false) + " " + tries(c, 8, 9, false));
            System.out.println("read " + uses(c, false, 0) + ", " + uses(c, false, 6));
            System.out.println("write " + uses(c, true, 1) + ", " + uses(c, true, 6) + ", " + uses(c, true, 9));
            step("asked");
            until(Path.of("closed"));
            System.out.println("closed another: " + tries(c, 0, 1, false));
            step("asked2");
            until(Path.of("again"));
            try (FileLock l = c.lock(2, 1, true)) {
                System.out.println("waited: released " + Files.exists(Path.of("released")));
            }
            step("waited");
            until(Path.of("third"));
            try (AsynchronousFileChannel a = AsynchronousFileChannel.open(FILE, READ, WRITE)) {
                Future<FileLock> l = a.lock(0, 4, true);
                Thread.sleep(20);
                System.out.print("begun: " + l.isDone());
                step("begun");
                System.out.println(", then " + l.get().isShared());
            }
            step("done");
        }
    }

    /** Each has one byte and wants the other's. */
    static void circle(int mine) throws Exception {
        try (FileChannel c = FileChannel.open(FILE, READ, WRITE, CREATE)) {
            c.lock(mine, 1, false);
            step("circle" + mine);
            until(Path.of("circle" + (1 - mine)));
            try {
                c.lock(1 - mine, 1, false);
                System.out.println("has both");
            } catch (IOException e) {
                System.out.println(e);
            }
        }
    }
}
