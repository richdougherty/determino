import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Two threads with one file, one of them in the middle of a read or a write while the other goes on. */
public class Midway {
    static final Path FILE = Path.of("/shared.txt");

    interface Does {
        String it() throws IOException;
    }

    static Thread starts(int n, Does does, String[] said) {
        Thread t = new Thread(() -> {
            try {
                said[n] = does.it();
            } catch (IOException e) {
                said[n] = e.toString();
            }
        });
        t.start();
        return t;
    }

    static String write(FileChannel c, String text, long at) throws IOException {
        return "wrote " + c.write(ByteBuffer.wrap(text.getBytes()), at);
    }

    static String read(FileChannel c, int most) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(most);
        int n = c.read(b, 0);
        return n < 0 ? "the end" : new String(b.array(), 0, n);
    }

    static String next(FileInputStream in) throws IOException {
        byte[] b = new byte[4];
        int n = in.read(b);
        return n < 0 ? "the end" : new String(b, 0, n);
    }

    public static void main(String[] args) throws Exception {
        String part = args[0];
        Files.writeString(FILE, part.equals("grows") ? "" : "aaaaaaaaaaaa");
        try (FileChannel one = FileChannel.open(FILE, StandardOpenOption.READ, StandardOpenOption.WRITE);
                FileChannel two = FileChannel.open(FILE, StandardOpenOption.READ, StandardOpenOption.WRITE);
                FileChannel end = FileChannel.open(FILE, StandardOpenOption.APPEND);
                FileInputStream in = new FileInputStream(FILE.toFile())) {
            Does first = () -> write(one, "bbbbbbbbbbbb", 0);
            Does second = switch (part) {
                case "over" -> () -> read(two, 12);
                case "grows" -> {
                    first = () -> "wrote " + end.write(ByteBuffer.wrap("bbbbbbbbbbbbbbbbbbbb".getBytes()));
                    yield () -> two.size() + " " + read(two, 100);
                }
                case "both" -> () -> write(two, "cccccccccccc", 0);
                case "shared" -> {
                    first = () -> next(in);
                    yield first;
                }
                case "exits" -> () -> {
                    Runtime.getRuntime().halt(3);
                    return "";
                };
                case "deleted" -> () -> {
                    Files.delete(FILE);
                    return "deleted";
                };
                default -> () -> {
                    two.force(true);
                    return "safe";
                };
            };
            String[] said = new String[2];
            Thread a = starts(0, first, said), b = starts(1, second, said);
            a.join();
            b.join();
            System.out.println(said[0] + " | " + said[1] + " | " + read(two, 100));
        }
    }
}
