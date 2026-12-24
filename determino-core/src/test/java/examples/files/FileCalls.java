package examples.files;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/**
 * Threads that each make a few calls on two files, by path and through streams and channels opened before. A program is a
 * text: threads apart by {@code |}, calls by a space, each the name of a call and the file it is on ({@code write.0}).
 */
public class FileCalls {
    public static final String[] CALLS = {
        "append", "read", "rafRead", "rafWrite", "put", "truncate", "channelSize", "tryLock", "force", "readString", "writeString",
        "size", "exists", "delete", "move", "copy", "create", "open", "openChannel", "list", "readOnly"
    };

    static final Path[] AT = {Path.of("/tmp/d/0"), Path.of("/tmp/d/1")};

    /** What a thread has open of each file, and what its calls answered. */
    static class Worker implements Runnable {
        final FileOutputStream[] out = new FileOutputStream[2];
        final FileInputStream[] in = new FileInputStream[2];
        final RandomAccessFile[] raf = new RandomAccessFile[2];
        final FileChannel[] channel = new FileChannel[2];
        final char mark;
        final String[] calls;
        final String[] answers;

        Worker(char mark, String[] calls) throws Exception {
            this.mark = mark;
            this.calls = calls;
            this.answers = new String[calls.length];
            for (int f = 0; f < 2; f++) {
                out[f] = new FileOutputStream(AT[f].toFile(), true);
                in[f] = new FileInputStream(AT[f].toFile());
                raf[f] = new RandomAccessFile(AT[f].toFile(), "rw");
                channel[f] = FileChannel.open(AT[f], StandardOpenOption.READ, StandardOpenOption.WRITE);
            }
        }

        @Override
        public void run() {
            for (int i = 0; i < calls.length; i++) {
                int f = calls[i].charAt(calls[i].length() - 1) - '0';
                String call = calls[i].substring(0, calls[i].length() - 2);
                try {
                    answers[i] = String.valueOf(call(call, f));
                } catch (Exception e) {
                    answers[i] = e.getClass().getSimpleName();
                }
            }
        }

        private Object call(String call, int f) throws Exception {
            Path p = AT[f], other = AT[1 - f];
            switch (call) {
                case "append" -> out[f].write(mark);
                case "read" -> {
                    return in[f].read();
                }
                case "rafRead" -> {
                    return raf[f].read();
                }
                case "rafWrite" -> raf[f].write(mark);
                case "put" -> channel[f].write(ByteBuffer.wrap(new byte[] {(byte) mark}), 1);
                case "truncate" -> channel[f].truncate(1);
                case "channelSize" -> {
                    return channel[f].size();
                }
                case "tryLock" -> {
                    return channel[f].tryLock() != null;
                }
                case "force" -> channel[f].force(true);
                case "readString" -> {
                    return Files.readString(p);
                }
                case "writeString" -> Files.writeString(p, mark + "!");
                case "size" -> {
                    return Files.size(p);
                }
                case "exists" -> {
                    return Files.exists(p);
                }
                case "delete" -> Files.delete(p);
                case "move" -> Files.move(other, p, StandardCopyOption.REPLACE_EXISTING);
                case "copy" -> Files.copy(other, p, StandardCopyOption.REPLACE_EXISTING);
                case "create" -> Files.createFile(p);
                case "open" -> new FileOutputStream(p.toFile()).write(mark);
                case "openChannel" -> {
                    in[f] = new FileInputStream(p.toFile());
                    channel[f] = FileChannel.open(p, StandardOpenOption.READ, StandardOpenOption.WRITE);
                }
                case "list" -> {
                    try (Stream<Path> s = Files.list(p.getParent())) {
                        return s.count();
                    }
                }
                case "readOnly" -> {
                    return p.toFile().setReadOnly();
                }
                default -> throw new IllegalArgumentException(call);
            }
            return "ok";
        }
    }

    private static String attempt(Callable<?> c) {
        try {
            return String.valueOf(c.call());
        } catch (Exception e) {
            return e.getClass().getSimpleName();
        }
    }

    public static String run(String program) throws Exception {
        Files.createDirectory(AT[0].getParent());
        Files.writeString(AT[0], "abc");
        Files.writeString(AT[1], "xyz");
        String[] threads = program.split("\\|");
        Worker[] workers = new Worker[threads.length];
        Thread[] running = new Thread[threads.length];
        for (int i = 0; i < threads.length; i++) {
            workers[i] = new Worker((char) ('1' + i), threads[i].split(" "));
            running[i] = new Thread(workers[i]);
        }
        for (Thread t : running) {
            t.start();
        }
        for (Thread t : running) {
            t.join();
        }
        StringBuilder s = new StringBuilder();
        for (Worker w : workers) {
            s.append(String.join(",", w.answers)).append(" | ");
        }
        for (int f = 0; f < 2; f++) {
            Path p = AT[f];
            s.append(attempt(() -> Files.readString(p))).append(' ');
        }
        return s.toString();
    }
}
