package examples.jdk;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.LineNumberReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * java.io's streams, shared by two threads, over a stream of the program's own that takes steps as it goes. The JDK's
 * streams lock around each call (a {@code jdk.internal.misc.InternalLock}, a {@code ReentrantLock}, or their monitor
 * when subclassed), and hold the lock while they call the program's stream. Each returns {@code "ok"} when every call
 * came out whole (each write's bytes together, each line read entire), as a JVM's lock makes it, and otherwise what
 * came out.
 */
public final class SharedStreams {
    private SharedStreams() {}

    static volatile int v;

    /** The program's sink: a step at each byte. */
    static final class Sink extends OutputStream {
        private final StringBuilder sb = new StringBuilder();

        @Override
        public void write(int b) {
            v++;
            sb.append((char) b);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            for (int i = 0; i < len; i++) {
                write(b[off + i]);
            }
        }

        @Override
        public String toString() {
            return sb.toString();
        }
    }

    /** The program's source: a step at each byte. */
    static final class Source extends InputStream {
        private final byte[] bytes;
        private int at;

        Source(String text) {
            bytes = text.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public int read() {
            v++;
            return at < bytes.length ? bytes[at++] & 0xff : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (len == 0) {
                return 0;
            }
            int n = 0;
            while (n < 2 && n < len) { // Two at a time: the stream above calls again, still holding its lock.
                int c = read();
                if (c < 0) {
                    return n == 0 ? -1 : n;
                }
                b[off + n++] = (byte) c;
            }
            return n;
        }
    }

    interface Body {
        void run(int thread) throws IOException;
    }

    static void twoThreads(Body body) throws InterruptedException {
        Thread[] ts = new Thread[2];
        for (int t = 0; t < 2; t++) {
            int id = t;
            ts[t] = new Thread(() -> {
                try {
                    body.run(id);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            ts[t].start();
        }
        for (Thread t : ts) {
            t.join();
        }
    }

    /** "ok" if the text is the two threads' chunks ("aaaa" and "bbbb") each whole, in some order. */
    static String whole(String text, int chunks) {
        String rest = text;
        int n = 0;
        while (rest.startsWith("aaaa") || rest.startsWith("bbbb")) {
            rest = rest.substring(4);
            n++;
        }
        return rest.isEmpty() && n == chunks ? "ok" : text;
    }

    static String writes(Sink sink, Writer w) throws InterruptedException {
        twoThreads(t -> {
            for (int i = 0; i < 2; i++) {
                w.write(t == 0 ? "aaaa" : "bbbb");
                w.flush();
            }
        });
        return whole(sink.toString(), 4);
    }

    public static String outputStreamWriter() throws Exception {
        Sink sink = new Sink();
        return writes(sink, new OutputStreamWriter(sink, StandardCharsets.UTF_8));
    }

    public static String bufferedWriter() throws Exception {
        Sink sink = new Sink();
        return writes(sink, new BufferedWriter(new OutputStreamWriter(sink, StandardCharsets.UTF_8), 2));
    }

    public static String printWriter() throws Exception {
        Sink sink = new Sink();
        PrintWriter w = new PrintWriter(new OutputStreamWriter(sink, StandardCharsets.UTF_8));
        twoThreads(t -> {
            for (int i = 0; i < 2; i++) {
                w.print(t == 0 ? "aaaa" : "bbbb");
                w.flush();
            }
        });
        return whole(sink.toString(), 4);
    }

    /** A subclass: the JDK's code locks its monitor instead of an internal lock. */
    public static String writerSubclass() throws Exception {
        Sink sink = new Sink();
        return writes(sink, new BufferedWriter(new OutputStreamWriter(sink, StandardCharsets.UTF_8), 2) {});
    }

    /** The program's own lock on the writer, which the JDK's code then takes too (client-side locking). */
    public static String clientSideLocking() throws Exception {
        Sink sink = new Sink();
        Writer w = new BufferedWriter(new OutputStreamWriter(sink, StandardCharsets.UTF_8), 2) {};
        twoThreads(t -> {
            for (int i = 0; i < 2; i++) {
                synchronized (w) {
                    w.write(t == 0 ? "aa" : "bb");
                    w.write(t == 0 ? "aa" : "bb");
                    w.flush();
                }
            }
        });
        return whole(sink.toString(), 4);
    }

    public static String printStream() throws Exception {
        Sink sink = new Sink();
        PrintStream p = new PrintStream(sink, true, StandardCharsets.UTF_8);
        twoThreads(t -> {
            for (int i = 0; i < 2; i++) {
                p.print(t == 0 ? "aaaa" : "bbbb");
                p.flush();
            }
        });
        return whole(sink.toString(), 4);
    }

    public static String bufferedOutputStream() throws Exception {
        Sink sink = new Sink();
        BufferedOutputStream out = new BufferedOutputStream(sink, 2);
        twoThreads(t -> {
            for (int i = 0; i < 2; i++) {
                out.write((t == 0 ? "aaaa" : "bbbb").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        });
        return whole(sink.toString(), 4);
    }

    static final String LINES = "line0\nline1\nline2\nline3\n";

    /** Each thread reads two lines: "ok" if the four come out whole. */
    static String lines(BufferedReader r) throws InterruptedException {
        List<String> got = Collections.synchronizedList(new ArrayList<>());
        twoThreads(t -> {
            for (int i = 0; i < 2; i++) {
                got.add(r.readLine());
            }
        });
        List<String> sorted = new ArrayList<>(got);
        Collections.sort(sorted, (a, b) -> String.valueOf(a).compareTo(String.valueOf(b)));
        return sorted.equals(List.of("line0", "line1", "line2", "line3")) ? "ok" : got.toString();
    }

    public static String bufferedReader() throws Exception {
        return lines(new BufferedReader(new InputStreamReader(new Source(LINES), StandardCharsets.UTF_8), 2));
    }

    public static String lineNumberReader() throws Exception {
        return lines(new LineNumberReader(new InputStreamReader(new Source(LINES), StandardCharsets.UTF_8), 2));
    }

    /** Each thread reads chars until the end: "ok" if together they read every char once. */
    static String chars(Reader r, String text) throws InterruptedException {
        StringBuilder[] got = {new StringBuilder(), new StringBuilder()};
        twoThreads(t -> {
            char[] buf = new char[3];
            int n;
            while ((n = r.read(buf, 0, buf.length)) > 0) {
                got[t].append(buf, 0, n);
            }
        });
        return counts(got[0].toString() + got[1], text);
    }

    static String counts(String got, String text) {
        char[] a = got.toCharArray();
        char[] b = text.toCharArray();
        java.util.Arrays.sort(a);
        java.util.Arrays.sort(b);
        return java.util.Arrays.equals(a, b) ? "ok" : got;
    }

    public static String inputStreamReader() throws Exception {
        String text = "abcdefghij";
        return chars(new InputStreamReader(new Source(text), StandardCharsets.UTF_8), text);
    }

    /** Each thread reads bytes until the end: "ok" if together they read every byte once. */
    static String bytes(InputStream in, String text) throws InterruptedException {
        StringBuilder[] got = {new StringBuilder(), new StringBuilder()};
        twoThreads(t -> {
            byte[] buf = new byte[3];
            int n;
            while ((n = in.read(buf, 0, buf.length)) > 0) {
                got[t].append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
            }
        });
        return counts(got[0].toString() + got[1], text);
    }

    public static String bufferedInputStream() throws Exception {
        String text = "abcdefghij";
        return bytes(new BufferedInputStream(new Source(text), 2), text);
    }
}
