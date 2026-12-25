package examples.memory;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.Pipe;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** An array of the program's that a file or a connection is written from, or read into, while another thread uses it. */
public class ArraysAndFiles {
    private static final Path FILE = Path.of("/data.bin");

    /** The ways of {@link #writtenThenRead} and {@link #readThenHandedOver}. */
    public static final String[] WAYS = {"Files", "stream", "RandomAccessFile", "FileChannel", "Socket", "Pipe"};

    private interface Out {
        void write(byte[] b) throws Exception;
    }

    private interface In {
        void read(byte[] b) throws Exception;
    }

    private record Ends(Out out, In in) {}

    private static Ends ends(String way) throws Exception {
        Files.write(FILE, new byte[0]);
        switch (way) {
            case "Files" -> {
                return new Ends(b -> Files.write(FILE, b), b -> {
                    try (InputStream in = Files.newInputStream(FILE)) {
                        in.read(b);
                    }
                });
            }
            case "stream" -> {
                OutputStream out = new FileOutputStream(FILE.toFile());
                InputStream in = new FileInputStream(FILE.toFile());
                return new Ends(out::write, in::read);
            }
            case "RandomAccessFile" -> {
                RandomAccessFile file = new RandomAccessFile(FILE.toFile(), "rw");
                return new Ends(file::write, b -> {
                    file.seek(0);
                    file.read(b);
                });
            }
            case "FileChannel" -> {
                FileChannel file = FileChannel.open(FILE, StandardOpenOption.READ, StandardOpenOption.WRITE);
                return new Ends(b -> file.write(ByteBuffer.wrap(b)), b -> file.read(ByteBuffer.wrap(b), 0));
            }
            case "Socket" -> {
                ServerSocket server = new ServerSocket(8080);
                Socket a = new Socket(InetAddress.getLoopbackAddress(), 8080), b = server.accept();
                return new Ends(a.getOutputStream()::write, b.getInputStream()::read);
            }
            case "Pipe" -> {
                Pipe pipe = Pipe.open();
                return new Ends(b -> pipe.sink().write(ByteBuffer.wrap(b)), b -> pipe.source().read(ByteBuffer.wrap(b)));
            }
            default -> throw new IllegalArgumentException(way);
        }
    }

    /** What was written of an array that another thread stores to, then what it holds: never "1 0". */
    public static String writtenThenRead(String way) throws Exception {
        Ends ends = ends(way);
        byte[] b = {0}, back = {9};
        Thread t = new Thread(() -> b[0] = 1);
        t.start();
        ends.out().write(b);
        int then = b[0];
        ends.in().read(back);
        t.join();
        return back[0] + " " + then;
    }

    private static volatile boolean ready;

    /** What another thread finds in an array filled by a read before it was told of it: "5", or "-" if it looked before. */
    public static String readThenHandedOver(String way) throws Exception {
        ready = false;
        Ends ends = ends(way);
        ends.out().write(new byte[] {5});
        byte[] b = {0};
        String[] found = {"-"};
        Thread t = new Thread(() -> {
            if (ready) {
                found[0] = "" + b[0];
            }
        });
        t.start();
        ends.in().read(b);
        ready = true;
        t.join();
        return found[0];
    }

    /** What is written of an array just stored to, and what is read of one just filled: "3 3". */
    public static String oneThread(String way) throws Exception {
        Ends ends = ends(way);
        byte[] b = {0};
        b[0] = 3;
        ends.out().write(b);
        b[0] = 4;
        ends.in().read(b);
        int first = b[0];
        return first + " " + b[0];
    }

    /** What the JDK reads of an array through what is made over it, then what the array holds: never "1 0". */
    public static String readThrough(String view) throws InterruptedException {
        byte[] b = {0};
        ByteBuffer buffer = ByteBuffer.wrap(b);
        ByteArrayInputStream stream = new ByteArrayInputStream(b);
        Thread t = new Thread(() -> b[0] = 1);
        t.start();
        int read = switch (view) {
            case "ByteBuffer.get" -> buffer.get(0);
            case "ByteBuffer.hashCode" -> buffer.hashCode() - 31;
            case "Objects.hashCode" -> Objects.hashCode(buffer) - 31;
            case "ByteBuffer.put" -> ByteBuffer.allocate(1).put(buffer).get(0);
            case "Charset.decode" -> StandardCharsets.ISO_8859_1.decode(buffer).get(0);
            case "ByteArrayInputStream.read" -> stream.read();
            default -> throw new IllegalArgumentException(view);
        };
        int then = b[0];
        t.join();
        return read + " " + then;
    }

    /** The same of {@code Arrays.asList}'s list, hashed by its own method, or by {@code Objects.hashCode}. */
    public static String hashedThenRead(boolean byObjects) throws InterruptedException {
        Integer[] a = {0};
        List<Integer> list = Arrays.asList(a);
        Thread t = new Thread(() -> a[0] = 1);
        t.start();
        int read = (byObjects ? Objects.hashCode(list) : list.hashCode()) - 31;
        int then = a[0];
        t.join();
        return read + " " + then;
    }
}
