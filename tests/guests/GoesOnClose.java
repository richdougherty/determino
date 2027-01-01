import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.concurrent.TimeUnit;

/** A file of two names is opened by the second of them, to be deleted when it is closed. */
public class GoesOnClose {
    public static void main(String[] args) throws Exception {
        Path d = Files.createTempDirectory("goes");
        Path other = d.resolve("a-name");
        Path opened = d.resolve("the-opened-one");
        Files.writeString(other, "text");
        Files.createLink(opened, other);
        try (WatchService watch = d.getFileSystem().newWatchService()) {
            d.register(watch, StandardWatchEventKinds.ENTRY_DELETE);
            try (FileChannel c = FileChannel.open(opened, StandardOpenOption.READ, StandardOpenOption.DELETE_ON_CLOSE)) {
                System.out.println("of size " + c.size());
            }
            System.out.println("the opened name: " + Files.exists(opened) + ", the other: " + Files.exists(other));
            WatchKey key = watch.poll(20, TimeUnit.SECONDS);
            for (WatchEvent<?> e : key == null ? new java.util.ArrayList<WatchEvent<?>>() : key.pollEvents()) {
                System.out.println("told: " + e.kind() + " " + e.context());
            }
        }
        System.out.println("it reads " + Files.readString(other));
    }
}
