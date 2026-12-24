package examples.files;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import nz.rd.determino.Guest;

/**
 * {@code FileChannel.map} on a node, as Kafka's indexes use it. Writes through the mapping are seen by reads of the
 * file, and writes to the file by the mapping; the mapping follows a rename and survives a resize and a second mapping;
 * {@code force} makes its writes durable. Started again (after a power cut), it reports what survived.
 */
public final class MappedIndex {
    private MappedIndex() {}

    static int intAt(String file, int pos) throws Exception {
        return ByteBuffer.wrap(Files.readAllBytes(Path.of(file))).getInt(pos);
    }

    public static void run() throws Exception {
        if (Files.exists(Path.of("/n1/index.old"))) {
            ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(Path.of("/n1/index.old")));
            Guest.send("harness", "after the crash: forced " + b.getInt(0) + " " + b.getInt(4)
                    + (b.getInt(8) == 11 && b.getInt(12) == 13 ? ", the rest kept" : b.getInt(8) == 0 && b.getInt(12) == 0 ? ", the rest lost" : ", torn"));
            return;
        }
        StringBuilder out = new StringBuilder();
        Files.createDirectories(Path.of("/n1"));
        MappedByteBuffer m;
        try (RandomAccessFile raf = new RandomAccessFile("/n1/index", "rw")) {
            m = raf.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, 64);
            out.append("size ").append(raf.length());
            m.putInt(0, 7);
            out.append(", read through the file ").append(intAt("/n1/index", 0));
            raf.getChannel().write(ByteBuffer.allocate(4).putInt(0, 9), 4);
            out.append(", seen by the mapping ").append(m.getInt(4));
        }
        m.force();
        m.putInt(8, 11);
        Files.move(Path.of("/n1/index"), Path.of("/n1/index.old"));
        m.putInt(12, 13); // The mapping still belongs to the file.
        out.append(", renamed ").append(intAt("/n1/index.old", 8)).append(' ').append(intAt("/n1/index.old", 12));
        try (RandomAccessFile raf = new RandomAccessFile("/n1/index.old", "rw")) {
            m.putInt(16, 17);
            raf.setLength(32);
            MappedByteBuffer again = raf.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, 32);
            out.append(", remapped ").append(again.getInt(0)).append(' ').append(again.getInt(8)).append(' ').append(again.getInt(16))
                    .append(" limit ").append(again.limit());
            again.putInt(20, 21);
            out.append(", one page cache ").append(m.getInt(20) == 0 ? "until the file steps" : "at once").append(' ');
            out.append(intAt("/n1/index.old", 20)).append(' ').append(m.getInt(20));
            ByteBuffer slice = again.slice(4, 8);
            out.append(", read-only sees ").append(raf.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, 32).getInt(20)).append(" slice ").append(slice.getInt(0));
        }
        Guest.send("harness", out.toString());
    }

    /** Writes through a slice of a mapping and forces the slice (mode "force") or doesn't; started again, reports. */
    public static void slice(String mode) throws Exception {
        Path p = Path.of("/s/data");
        if (Files.exists(p)) {
            Guest.send("harness", "read " + ByteBuffer.wrap(Files.readAllBytes(p)).getInt(8));
            return;
        }
        Files.createDirectories(Path.of("/s"));
        try (FileChannel ch = FileChannel.open(p, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.READ,
                java.nio.file.StandardOpenOption.WRITE)) {
            ch.force(true); // The file itself, empty, is durable.
            MappedByteBuffer m = ch.map(FileChannel.MapMode.READ_WRITE, 0, 16);
            ByteBuffer slice = m.slice(8, 8);
            slice.putInt(0, 42);
            if (mode.equals("force")) {
                ((MappedByteBuffer) slice).force();
            }
        }
        Guest.send("harness", "written");
    }
}
