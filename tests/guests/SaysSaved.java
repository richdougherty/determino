import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Says that it has saved something: after `force`, or without. */
public class SaysSaved {
    static void open() throws IOException {
        FileChannel.open(Path.of("/orders"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).close();
    }

    static void save(String order, boolean force) throws IOException {
        try (var file = FileChannel.open(Path.of("/orders"), StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            file.write(ByteBuffer.wrap(order.getBytes()));
            if (force) {
                file.force(true);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        open();
        try (var directory = FileChannel.open(Path.of("/"))) {
            directory.force(true);
        }
        if (!args[0].equals("other")) {
            for (String order : new String[] {"tea", "milk"}) {
                save(order, args[0].equals("synced"));
                // The output is one write.
                System.out.write((order + " saved\n").getBytes());
            }
            return;
        }
        Thread writer = new Thread(() -> {
            try {
                save("tea", false);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        writer.start();
        writer.join();
        System.out.println("done");
    }
}
