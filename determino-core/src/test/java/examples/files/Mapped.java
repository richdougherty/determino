package examples.files;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import nz.rd.determino.Guest;

/**
 * {@code FileChannel.map}, as Kafka's indexes use it: writes through the mapping are seen by reads of the file, writes
 * to the file by the mapping; the mapping follows a rename and survives a resize-and-remap; {@code force} makes its
 * writes durable, and a crash may lose the rest.
 */
public class Mapped {
    static int intAt(String file, int pos) throws Exception {
        return ByteBuffer.wrap(Files.readAllBytes(Path.of(file))).getInt(pos);
    }

    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> {
            Guest.setHost("n1");
            try {
                Files.createDirectories(Path.of("/n1"));
                MappedByteBuffer m;
                try (RandomAccessFile raf = new RandomAccessFile("/n1/index", "rw")) {
                    m = raf.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, 64);
                    System.out.println("size " + raf.length());
                    m.putInt(0, 7);
                    System.out.println("read through the file " + intAt("/n1/index", 0));
                    raf.getChannel().write(ByteBuffer.allocate(4).putInt(0, 9), 4);
                    System.out.println("seen by the mapping " + m.getInt(4));
                }
                m.force();
                m.putInt(8, 11);
                Files.move(Path.of("/n1/index"), Path.of("/n1/index.old"));
                m.putInt(12, 13); // the mapping still belongs to the file
                System.out.println("renamed " + intAt("/n1/index.old", 8) + " " + intAt("/n1/index.old", 12));
                try (RandomAccessFile raf = new RandomAccessFile("/n1/index.old", "rw")) {
                    m.putInt(16, 17);
                    raf.setLength(32);
                    MappedByteBuffer again = raf.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, 32);
                    System.out.println("remapped " + again.getInt(0) + " " + again.getInt(8) + " " + again.getInt(16) + " limit " + again.limit());
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "writer");
        t.start();
        t.join();
        Guest.setHost("other");
        Guest.powerOff("n1", "/n1");
        byte[] after = Files.readAllBytes(Path.of("/n1/index.old"));
        ByteBuffer b = ByteBuffer.wrap(after);
        System.out.println("after the crash: forced " + b.getInt(0) + " " + b.getInt(4)
                + (b.getInt(8) == 11 && b.getInt(12) == 13 ? ", the rest kept" : b.getInt(8) == 0 && b.getInt(12) == 0 ? ", the rest lost" : ", torn"));
    }
}
