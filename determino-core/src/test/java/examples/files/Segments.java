package examples.files;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.Guest;

/** {@code RandomAccessFile}, {@code FileChannel} and file locks, on a host's disk. */
public final class Segments {
    private Segments() {}

    /** Exercises the API on one node and reports what it read back, or the first thing that wasn't as expected. */
    public static void selfTest() throws IOException {
        new File("/s").mkdirs();
        StringBuilder out = new StringBuilder();
        try (RandomAccessFile f = new RandomAccessFile("/s/raf", "rw")) {
            f.writeInt(42);
            f.writeUTF("héllo");
            f.writeLong(-7L);
            f.seek(0);
            out.append(f.readInt()).append(' ').append(f.readUTF()).append(' ').append(f.readLong());
            f.seek(2);
            f.write(new byte[] {9, 9});
            f.seek(0);
            out.append(' ').append(f.readInt());
            f.setLength(24);
            out.append(' ').append(f.length());
            f.seek(23);
            out.append(' ').append(f.read()).append(' ').append(f.read());
            f.setLength(4);
            out.append(' ').append(f.length()).append(' ').append(f.getFilePointer());
            // The channel shares the pointer.
            FileChannel ch = f.getChannel();
            ch.position(0);
            ByteBuffer b = ByteBuffer.allocate(4);
            ch.read(b);
            out.append(' ').append(f.getFilePointer());
        }
        try {
            new RandomAccessFile("/s/none", "r");
            out.append(" no-error");
        } catch (java.io.FileNotFoundException e) {
            out.append(" missing");
        }
        Path p = Path.of("/s/chan");
        try (FileChannel ch = FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ)) {
            ch.write(ByteBuffer.wrap("abcdef".getBytes(StandardCharsets.UTF_8)));
            ch.write(ByteBuffer.wrap("XY".getBytes(StandardCharsets.UTF_8)), 2);
            ch.truncate(5);
            ByteBuffer b = ByteBuffer.allocate(10);
            int n = ch.read(b, 0);
            out.append(' ').append(new String(b.array(), 0, n, StandardCharsets.UTF_8)).append(' ').append(ch.size()).append(' ').append(ch.position());
            ch.force(true);
        }
        try (FileChannel ch = FileChannel.open(p, StandardOpenOption.APPEND)) {
            ch.write(ByteBuffer.wrap("!".getBytes(StandardCharsets.UTF_8)));
        }
        out.append(' ').append(Files.readString(p));
        try {
            FileChannel.open(Path.of("/s/none"));
            out.append(" no-error");
        } catch (java.nio.file.NoSuchFileException e) {
            out.append(" missing");
        }
        try (var w = Files.newBufferedWriter(Path.of("/s/lines"))) {
            w.write("one\ntwo\n");
        }
        out.append(' ').append(Files.readAllLines(Path.of("/s/lines")));
        try (var s = Files.list(Path.of("/s"))) {
            out.append(' ').append(s.map(x -> x.getFileName().toString()).toList());
        }
        Guest.send("harness", out.toString());
    }

    /**
     * A log of records, each {@code [length][bytes]}, appended through a channel. On "append v" it appends and
     * acknowledges; mode "force" forces the channel first. On start it reads back what is there with a
     * {@code RandomAccessFile}.
     */
    public static void log(String mode) throws IOException {
        new File("/log").mkdirs();
        Path p = Path.of("/log/segment");
        List<String> recovered = new ArrayList<>();
        if (Files.exists(p)) {
            try (RandomAccessFile f = new RandomAccessFile(p.toFile(), "r")) {
                while (f.getFilePointer() + 4 <= f.length()) {
                    int len = f.readInt();
                    if (f.getFilePointer() + len > f.length()) {
                        recovered.add("torn");
                        break;
                    }
                    byte[] b = new byte[len];
                    f.readFully(b);
                    recovered.add(new String(b, StandardCharsets.UTF_8));
                }
            }
        }
        Guest.send("harness", "recovered " + recovered);
        try (FileChannel ch = FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            while (true) {
                String m = Guest.receive();
                byte[] v = m.substring("append ".length()).getBytes(StandardCharsets.UTF_8);
                ByteBuffer rec = ByteBuffer.allocate(4 + v.length).putInt(v.length).put(v).flip();
                ch.write(rec);
                if (mode.equals("force")) {
                    ch.force(false);
                }
                Guest.send("harness", "ok");
            }
        }
    }

    /** Takes the host's lock file if it can, says whether it did, and holds it until told to let go. */
    public static void locker() throws IOException, InterruptedException {
        new File("/run").mkdirs();
        try (FileChannel ch = FileChannel.open(Path.of("/run/lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock l = ch.tryLock();
            Guest.send("harness", Guest.node() + (l == null ? " busy" : " locked"));
            if (l == null) {
                l = ch.lock(); // Waits for the holder to let go, or to die.
                Guest.send("harness", Guest.node() + " locked at last");
            }
            Guest.receive();
            l.release();
            Guest.send("harness", Guest.node() + " released");
            Guest.receive();
        }
    }

    /** A thread waits for the host's lock file and is interrupted: as on a JVM, the channel closes and it throws. */
    public static void interruptedLocker() throws IOException, InterruptedException {
        new File("/run").mkdirs();
        try (FileChannel ch = FileChannel.open(Path.of("/run/lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            String[] out = {"never ended"};
            Thread t = new Thread(() -> {
                try {
                    ch.lock();
                    out[0] = "locked";
                } catch (java.nio.channels.FileLockInterruptionException e) {
                    out[0] = "FileLockInterruptionException status=" + Thread.currentThread().isInterrupted();
                } catch (IOException e) {
                    out[0] = e.getClass().getSimpleName();
                }
            });
            t.start();
            t.interrupt();
            t.join();
            Guest.send("harness", Guest.node() + " " + out[0] + " open=" + ch.isOpen());
        }
    }
}
