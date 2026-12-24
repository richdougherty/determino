package examples.files;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * A stream and its channel share one position, as a JDK file descriptor's offset: ZooKeeper's transaction log
 * preallocates with a positional channel write past the end, then writes records through the stream from offset 0.
 */
public class StreamPosition {
    public static void main(String[] args) throws Exception {
        new File("/d").mkdirs();
        FileOutputStream out = new FileOutputStream("/d/log");
        FileChannel ch = out.getChannel();
        ch.write(ByteBuffer.wrap(new byte[] {0}), 15); // preallocate 16 bytes
        out.write("abc".getBytes(StandardCharsets.UTF_8));
        System.out.println("stream position via channel: " + ch.position());
        ch.write(ByteBuffer.wrap("de".getBytes(StandardCharsets.UTF_8))); // relative: continues after "abc"
        out.write('f');
        byte[] b = Files.readAllBytes(new File("/d/log").toPath());
        System.out.println("length " + b.length + ", starts " + new String(b, 0, 6, StandardCharsets.UTF_8));
        out.close();

        FileOutputStream app = new FileOutputStream("/d/log", true);
        app.write('g');
        System.out.println("append lands at the end: " + (char) Files.readAllBytes(new File("/d/log").toPath())[16]);
        app.close();

        RandomAccessFile raf = new RandomAccessFile("/d/log", "rw");
        raf.seek(2);
        FileChannel rc = raf.getChannel();
        System.out.println("raf channel position: " + rc.position());
        rc.position(4);
        System.out.println("raf pointer after channel seek: " + raf.getFilePointer() + ", reads " + (char) raf.read());
        raf.close();
    }
}
