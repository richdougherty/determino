package examples;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** Classes that extend java.io's buffered streams, whose methods JDK 25 has synchronized, for OverriddenMonitorsTest. */
public final class OverriddenMonitors {
    interface Io {
        void run() throws IOException;
    }

    private static void twice(Io io) throws InterruptedException {
        Runnable run = () -> {
            try {
                io.run();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        Thread t = new Thread(run);
        t.start();
        run.run();
        t.join();
    }

    private static void meet(CountDownLatch both) {
        both.countDown();
        try {
            both.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Its write waits for another thread's, holding no lock. */
    static class Meets extends BufferedOutputStream {
        private final CountDownLatch both = new CountDownLatch(2);

        Meets() {
            super(OutputStream.nullOutputStream());
        }

        @Override
        public void write(byte[] b, int from, int length) {
            meet(both);
        }
    }

    static class Reads extends BufferedInputStream {
        private final CountDownLatch both = new CountDownLatch(2);

        Reads() {
            super(InputStream.nullInputStream());
        }

        @Override
        public int read() {
            meet(both);
            return -1;
        }
    }

    public static String overrideByTheJdksType() throws InterruptedException {
        OutputStream meets = new Meets();
        twice(() -> meets.write(new byte[4], 0, 4));
        return "met";
    }

    public static String readByTheJdksType() throws InterruptedException {
        InputStream reads = new Reads();
        twice(reads::read);
        return "met";
    }

    /** FilterOutputStream's write(byte[]), which isn't synchronized, calls the override. */
    public static String overrideByAnotherMethod() throws InterruptedException {
        OutputStream meets = new Meets();
        twice(() -> meets.write(new byte[4]));
        return "met";
    }

    public static String overrideByItsOwnTypesOtherMethod() throws InterruptedException {
        Meets meets = new Meets();
        twice(() -> meets.write(new byte[4]));
        return "met";
    }

    /** Notes how many threads are in it at once. */
    private static final class Counts extends OutputStream {
        private final AtomicInteger in = new AtomicInteger();
        private final AtomicInteger most = new AtomicInteger();

        @Override
        public void write(int b) {}

        @Override
        public void write(byte[] b, int from, int length) {
            most.accumulateAndGet(in.incrementAndGet(), Math::max);
            in.decrementAndGet();
        }
    }

    static class Inherits extends BufferedOutputStream {
        Inherits(OutputStream to) {
            super(to, 1);
        }
    }

    static class Passes extends BufferedOutputStream {
        Passes(OutputStream to) {
            super(to, 1);
        }

        @Override
        public void write(byte[] b, int from, int length) throws IOException {
            super.write(b, from, length);
        }
    }

    static class Below extends Passes {
        Below(OutputStream to) {
            super(to);
        }

        void both(byte[] b) throws IOException {
            super.write(b, 0, b.length);
        }
    }

    public static String superByItsOwnType() throws InterruptedException {
        Counts counts = new Counts();
        Passes passes = new Passes(counts);
        twice(() -> passes.write(new byte[4], 0, 4));
        return "at once " + counts.most;
    }

    public static String superByTheJdksType() throws InterruptedException {
        Counts counts = new Counts();
        OutputStream passes = new Passes(counts);
        twice(() -> passes.write(new byte[4], 0, 4));
        return "at once " + counts.most;
    }

    public static String superTwoLevelsDown() throws InterruptedException {
        Counts counts = new Counts();
        Below below = new Below(counts);
        twice(() -> below.both(new byte[4]));
        return "at once " + counts.most;
    }

    public static String inheritedByItsOwnType() throws InterruptedException {
        Counts counts = new Counts();
        Inherits inherits = new Inherits(counts);
        twice(() -> inherits.write(new byte[4], 0, 4));
        return "at once " + counts.most;
    }

    private OverriddenMonitors() {}
}
