package examples.files;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Callable;

/** Two threads with one open file: each moves the other's place in it, and may close it. */
public class SharedFile {
    /** One call on each thread: {@code pair} is their names. */
    public static String run(String pair) throws Exception {
        Files.writeString(Path.of("f"), "abcdef");
        RandomAccessFile file = new RandomAccessFile("f", "rw");
        FileChannel channel = file.getChannel();
        FileInputStream in = new FileInputStream("f");
        Map<String, Callable<Object>> calls = Map.of(
                "read", file::read,
                "seek", () -> {
                    file.seek(3);
                    return "";
                },
                "where", file::getFilePointer,
                "channel read", () -> {
                    ByteBuffer b = ByteBuffer.allocate(1);
                    channel.read(b);
                    return b.get(0);
                },
                "close", () -> {
                    file.close();
                    return "";
                },
                "is open", channel::isOpen,
                "stream read", in::read,
                "stream available", in::available,
                "truncate", () -> channel.truncate(1) == channel);
        String[] names = pair.split(",");
        Object[] got = new Object[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int n = i;
            threads[i] = new Thread(() -> {
                try {
                    got[n] = calls.get(names[n]).call();
                } catch (Exception e) {
                    got[n] = e.getClass().getSimpleName();
                }
            });
            threads[i].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return got[0] + "," + got[1];
    }

    /** What a stream and its channel share: closing one closes the other, and there is one channel. */
    public static String together() throws IOException {
        Files.writeString(Path.of("f"), "abcdef");
        FileInputStream in = new FileInputStream("f");
        FileChannel channel = in.getChannel();
        String s = "" + (channel == in.getChannel());
        in.close();
        s += " " + channel.isOpen() + " " + in.getFD().valid();
        RandomAccessFile file = new RandomAccessFile("f", "rw");
        file.getChannel().close();
        try {
            file.read();
        } catch (IOException e) {
            s += " " + e.getMessage();
        }
        return s;
    }
}
