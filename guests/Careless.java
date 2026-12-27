import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** Reads its state, and saves a new one beside it that takes its place. It doesn't wait until that is on the disk. */
public class Careless {
    static final Path STATE = Path.of("/data/state"), BESIDE = Path.of("/data/beside");

    static void run(boolean careful) throws IOException {
        System.out.println("read " + Files.readString(STATE).replace('\0', '0'));
        try (FileChannel out = FileChannel.open(BESIDE, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            out.write(ByteBuffer.wrap("new".getBytes()));
            if (careful) out.force(true);
        }
        Files.move(BESIDE, STATE, StandardCopyOption.ATOMIC_MOVE);
        System.out.println("saved");
    }

    public static void main(String[] args) throws IOException {
        run(false);
    }
}

class Careful {
    public static void main(String[] args) throws IOException {
        Careless.run(true);
    }
}
