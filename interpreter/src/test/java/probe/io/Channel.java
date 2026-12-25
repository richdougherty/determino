package probe.io;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** A FileChannel (from a RandomAccessFile): write, write at a position, read back, size, truncate, force. */
public class Channel {
    public static Object run() throws Exception {
        try (RandomAccessFile f = new RandomAccessFile("c", "rw"); FileChannel ch = f.getChannel()) {
            int wrote = ch.write(ByteBuffer.wrap("hello world".getBytes()));
            ch.write(ByteBuffer.wrap("J".getBytes()), 0);
            long position = ch.position();
            ch.force(false);
            ch.truncate(5);
            ch.force(true);
            ByteBuffer b = ByteBuffer.allocate(16);
            int read = ch.read(b, 0);
            ch.position(1);
            ByteBuffer two = ByteBuffer.allocate(2);
            ch.read(two);
            return wrote + " " + position + " " + ch.size() + " " + read + " " + new String(b.array(), 0, read) + " " + new String(two.array()) + " " + ch.position();
        }
    }
}
