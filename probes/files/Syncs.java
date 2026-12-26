// flags: ; seconds: 300
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/**
 * How long each of Java's ways to make a write lasting takes, after a write of 4 KB. One that waits for the drive to empty its cache
 * takes longer than one that only hands the data over; the times say which ways are alike on a machine, not what survives.
 */
public class Syncs {
    private static final int ROUNDS = 200;
    private static final ByteBuffer BLOCK = ByteBuffer.allocateDirect(4096);

    interface Way {
        void once(int round) throws IOException;
    }

    public static void main(String[] args) throws IOException {
        File file = File.createTempFile("syncs", null);
        file.deleteOnExit(); // Windows deletes no file that is still mapped.
        Path path = file.toPath();
        System.out.println("on " + Files.getFileStore(path).type() + "; " + ROUNDS + " writes of 4096 bytes each; us: shortest, half, nine tenths, longest");
        try (RandomAccessFile plain = new RandomAccessFile(file, "rw"); FileChannel channel = plain.getChannel();
                RandomAccessFile rwd = new RandomAccessFile(file, "rwd"); RandomAccessFile rws = new RandomAccessFile(file, "rws");
                FileChannel dsync = FileChannel.open(path, StandardOpenOption.WRITE, StandardOpenOption.DSYNC)) {
            MappedByteBuffer mapped = channel.map(FileChannel.MapMode.READ_WRITE, 0, 4096);
            for (int time = 1; time <= 2; time++) {
                measure("no sync", round -> write(channel, round));
                measure("FileDescriptor.sync", round -> {
                    write(channel, round);
                    plain.getFD().sync();
                });
                measure("FileChannel.force(false)", round -> {
                    write(channel, round);
                    channel.force(false);
                });
                measure("FileChannel.force(true)", round -> {
                    write(channel, round);
                    channel.force(true);
                });
                measure("RandomAccessFile rwd", round -> write(rwd.getChannel(), round));
                measure("RandomAccessFile rws", round -> write(rws.getChannel(), round));
                measure("FileChannel DSYNC", round -> write(dsync, round));
                measure("MappedByteBuffer.force", round -> {
                    mapped.putInt(0, round);
                    mapped.force();
                });
            }
        }
    }

    private static void write(FileChannel channel, int round) throws IOException {
        BLOCK.clear().putInt(0, round);
        channel.write(BLOCK, 0);
    }

    private static void measure(String what, Way way) throws IOException {
        long[] took = new long[ROUNDS];
        for (int i = 0; i < ROUNDS; i++) {
            long start = System.nanoTime();
            way.once(i);
            took[i] = (System.nanoTime() - start) / 1000;
        }
        Arrays.sort(took);
        System.out.printf("%-26s %8d %8d %8d %8d%n", what, took[0], took[ROUNDS / 2], took[ROUNDS * 9 / 10], took[ROUNDS - 1]);
    }
}
