package examples.scoped;

import examples.scoped.app.App;
import examples.scoped.lib.Lib;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Two-thread programs whose threads run code of two classes in two packages ({@link App}, {@link Lib}), for the
 * anomaly options that are set per scope: which class's code makes an access decides whether the option applies to
 * it. The fields are {@link State}'s, in neither package.
 */
public final class Programs {
    private Programs() {}

    private interface Body {
        void run() throws Exception;
    }

    private static void run(Body a, Body b) throws InterruptedException {
        Thread ta = new Thread(() -> quietly(a)), tb = new Thread(() -> quietly(b));
        ta.start();
        tb.start();
        ta.join();
        tb.join();
    }

    private static void quietly(Body b) {
        try {
            b.run();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Load buffering: {@code 1 1} when either thread's load goes after its store. */
    public static String lb() throws InterruptedException {
        State s = new State();
        run(() -> App.lbLeft(s), () -> Lib.lbRight(s));
        return s.r1 + " " + s.r2;
    }

    /** Message passing, App writing and Lib reading: {@code 1 0} when the stores or the loads go out of order. */
    public static String mpAppWrites() throws InterruptedException {
        State s = new State();
        run(() -> App.write(s), () -> Lib.read(s));
        return s.r1 + " " + s.r2;
    }

    /** Message passing, Lib writing and App reading. */
    public static String mpLibWrites() throws InterruptedException {
        State s = new State();
        run(() -> Lib.write(s), () -> App.read(s));
        return s.r1 + " " + s.r2;
    }

    /** Lib's writer has a volatile store between its plain ones: a barrier, whatever is set for Lib's code. */
    public static String mpLibWritesWithBarrier() throws InterruptedException {
        State s = new State();
        run(() -> Lib.writeWithBarrier(s), () -> App.read(s));
        return s.r1 + " " + s.r2;
    }

    /** App's writer has the barrier, Lib reads. */
    public static String mpAppWritesWithBarrier() throws InterruptedException {
        State s = new State();
        run(() -> App.writeWithBarrier(s), () -> Lib.read(s));
        return s.r1 + " " + s.r2;
    }

    /** App's loop spins on a plain field: it may never end once its read is hoisted. */
    public static String spinInApp() throws InterruptedException {
        State s = new State();
        run(() -> App.spin(s), () -> Lib.stop(s));
        return String.valueOf(s.r1);
    }

    /** The same loop in Lib. */
    public static String spinInLib() throws InterruptedException {
        State s = new State();
        run(() -> Lib.spin(s), () -> App.stop(s));
        return String.valueOf(s.r1);
    }

    /** A loop here (in neither package) that reads the field through Lib's getter: the read is Lib's code's. */
    public static String spinThroughLibsGetter() throws InterruptedException {
        State s = new State();
        run(() -> {
            while (Lib.x(s) == 0) {
                // Spin.
            }
            s.r1 = 1;
        }, () -> App.stop(s));
        return String.valueOf(s.r1);
    }

    /** One weak compare-and-set each, on counters of their own: it fails only spuriously. */
    public static String weakCas() {
        return App.weakCas(new AtomicInteger()) + " " + Lib.weakCas(new AtomicInteger());
    }

    /** Message passing with a lock nobody else can take between App's writes and between Lib's reads. */
    public static String unsharedLocks() throws InterruptedException {
        State s = new State();
        run(() -> App.writeUnsharedLock(s), () -> Lib.readUnsharedLock(s));
        return s.r1 + " " + s.r2;
    }

    /** App writes in two blocks on one lock, which coarsened are one block whose stores may go out of order. */
    public static String twoBlocksInApp() throws InterruptedException {
        State s = new State();
        run(() -> App.writeTwoBlocks(s), () -> Lib.read(s));
        return s.r1 + " " + s.r2;
    }

    /** The same blocks in Lib. */
    public static String twoBlocksInLib() throws InterruptedException {
        State s = new State();
        run(() -> Lib.writeTwoBlocks(s), () -> App.read(s));
        return s.r1 + " " + s.r2;
    }

    /** App's plain stores, with a barrier between them that is in Lib's code. */
    public static String mpAppWritesAroundLibsBarrier() throws InterruptedException {
        State s = new State();
        run(() -> App.writeAroundOthersBarrier(s), () -> Lib.read(s));
        return s.r1 + " " + s.r2;
    }

    /** App writes and lib's Reader reads, after app's Reader (the same simple name) has read alone. */
    public static String mpLibsReaderReads() throws InterruptedException {
        State s = new State();
        examples.scoped.app.Reader.read(s);
        run(() -> App.write(s), () -> examples.scoped.lib.Reader.read(s));
        return s.r1 + " " + s.r2;
    }

    /** Lib's code loads the reference and App's reads through it: {@code 0} would be the object before it was published. */
    public static String dependencyAcrossClasses() throws InterruptedException {
        State s = new State();
        run(() -> {
            State.Node n = new State.Node();
            n.value = 42;
            s.head = n;
        }, () -> {
            State.Node n = Lib.head(s);
            if (n != null) {
                s.r1 = App.value(n);
            }
        });
        return String.valueOf(s.r1);
    }

    /** One thread reads a static twice, in Lib's code then App's: {@code 1 0} would be the second read going back. */
    public static String coherenceAcrossClasses() throws InterruptedException {
        State s = new State();
        run(() -> State.sx = 1, () -> {
            s.r1 = Lib.sx();
            s.r2 = App.sx();
        });
        return s.r1 + " " + s.r2;
    }

    /** One weak compare-and-set each through a byte view, on arrays of their own: it fails only spuriously. */
    public static String weakCasByteView() {
        return App.weakCasByteView(new byte[8]) + " " + Lib.weakCasByteView(new byte[8]);
    }

    /**
     * The same through a direct buffer's view, which has atomic access modes on every JDK (a byte[]'s has only plain
     * ones from JDK 25).
     */
    public static String weakCasBufferView() {
        return App.weakCasBufferView(ByteBuffer.allocateDirect(8)) + " "
                + Lib.weakCasBufferView(ByteBuffer.allocateDirect(8));
    }

    /** Message passing, App writing with {@code setPlain} and Lib reading with {@code getPlain}. */
    public static String mpAppSetsPlain() throws InterruptedException {
        State s = new State();
        AtomicInteger x = new AtomicInteger(), y = new AtomicInteger();
        run(() -> App.writeSetPlain(x, y), () -> Lib.readGetPlain(s, x, y));
        return s.r1 + " " + s.r2;
    }

    /** Message passing, App writing through a byte view and Lib reading through it. */
    public static String mpAppWritesByteView() throws InterruptedException {
        State s = new State();
        byte[] b = new byte[8];
        run(() -> App.writeByteView(b), () -> Lib.readByteView(s, b));
        return s.r1 + " " + s.r2;
    }
}
