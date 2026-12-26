// flags: ; seconds: 2400
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeMap;

/**
 * Small programs of two threads, each run some million times on this machine, with a count of every outcome.
 *
 * <p>{@code java Outcomes} runs every one with several compilers, each in a JVM of its own. {@code java Outcomes NAME ROUNDS} runs one.
 * An outcome is what the two threads return. Where Java rules one out, the line says so and how often it came.
 * What isn't counted here may still happen.
 */
public class Outcomes {
    static final class S {
        int x, y;
        volatile int v, w;
        byte small1, small2;
        int int1, int2;
        Box box;
        FinalBox finalBox;
        final Box made = new Box(0);
    }

    static final class Box {
        int f;

        Box(int f) {
            this.f = f;
        }
    }

    static final class FinalBox {
        final int f;

        FinalBox(int f) {
            this.f = f;
        }
    }

    static final VarHandle X = handle("x", int.class), Y = handle("y", int.class), V = handle("v", int.class);
    static final VarHandle SMALL1 = handle("small1", byte.class), SMALL2 = handle("small2", byte.class);
    static final VarHandle INT1 = handle("int1", int.class), INT2 = handle("int2", int.class);
    static final Object LOCK_A = new Object(), LOCK_B = new Object();

    private static VarHandle handle(String field, Class<?> type) {
        try {
            return MethodHandles.lookup().findVarHandle(S.class, field, type);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** One program: what each thread does, and the outcome that Java rules out, if there is one. */
    abstract static class Program {
        abstract int a(S s);

        abstract int b(S s);

        /** Whether the Java Memory Model or the access modes' documentation rules this outcome out. */
        boolean ruledOut(int a, int b) {
            return false;
        }
    }

    /** Both write a field, then read the other's. */
    static final class StoreThenLoad extends Program {
        int a(S s) { s.x = 1; return s.y; }
        int b(S s) { s.y = 1; return s.x; }
    }

    static final class StoreThenLoadVolatile extends Program {
        int a(S s) { s.v = 1; return s.w; }
        int b(S s) { s.w = 1; return s.v; }
        boolean ruledOut(int a, int b) { return a == 0 && b == 0; }
    }

    static final class VolatileStoreThenPlainLoad extends Program {
        int a(S s) { X.setVolatile(s, 1); return s.y; }
        int b(S s) { Y.setVolatile(s, 1); return s.x; }
    }

    static final class FullFence extends Program {
        int a(S s) { s.x = 1; VarHandle.fullFence(); return s.y; }
        int b(S s) { s.y = 1; VarHandle.fullFence(); return s.x; }
        boolean ruledOut(int a, int b) { return a == 0 && b == 0; }
    }

    /** The same with a second fence, after the load. */
    static final class FullFenceTwice extends Program {
        int a(S s) { s.x = 1; VarHandle.fullFence(); int r = s.y; VarHandle.fullFence(); return r; }
        int b(S s) { s.y = 1; VarHandle.fullFence(); int r = s.x; VarHandle.fullFence(); return r; }
        boolean ruledOut(int a, int b) { return a == 0 && b == 0; }
    }

    /** If b reads v as 0, its write of w comes before a's read of w, so a has to see y. */
    static final class VolatileReadUnused extends Program {
        int a(S s) { s.v = 1; int unused = s.w; return s.y; }
        int b(S s) { s.y = 1; s.w = 1; return s.v; }
        boolean ruledOut(int a, int b) { return a == 0 && b == 0; }
    }

    static final class VolatileReadUsed extends Program {
        int a(S s) { s.v = 1; int used = s.w; return s.y + (used & 2); }
        int b(S s) { s.y = 1; s.w = 1; return s.v; }
        boolean ruledOut(int a, int b) { return a == 0 && b == 0; }
    }

    /** If b's update finds 0, it comes before a's, so a has to see y. */
    static final class AddUnused extends Program {
        int a(S s) { V.getAndAdd(s, 1); return s.y; }
        int b(S s) { s.y = 1; return (int) V.getAndAdd(s, 1); }
        boolean ruledOut(int a, int b) { return a == 0 && b == 0; }
    }

    /** Both read a field, then write the other. */
    static final class LoadThenStore extends Program {
        int a(S s) { int r = s.x; s.y = 1; return r; }
        int b(S s) { int r = s.y; s.x = 1; return r; }
    }

    /** If b reads v as 1, a's read of y came before b's write of it. */
    static final class LoadThenVolatileStore extends Program {
        int a(S s) { int r = s.y; s.v = 1; return r; }
        int b(S s) { int r = s.v; s.y = 1; return r; }
        boolean ruledOut(int a, int b) { return a == 1 && b == 1; }
    }

    /** A lock of the thread's own between the store and the load. */
    static final class StoreThenLock extends Program {
        int a(S s) { s.x = 1; synchronized (LOCK_A) { return s.y; } }
        int b(S s) { s.y = 1; synchronized (LOCK_B) { return s.x; } }
    }

    static final class UnlockThenLoad extends Program {
        int a(S s) { synchronized (LOCK_A) { s.x = 1; } return s.y; }
        int b(S s) { synchronized (LOCK_B) { s.y = 1; } return s.x; }
    }

    static final class VolatileStoreThenLock extends Program {
        int a(S s) { s.v = 1; synchronized (LOCK_A) { return s.w; } }
        int b(S s) { s.w = 1; synchronized (LOCK_B) { return s.v; } }
        boolean ruledOut(int a, int b) { return a == 0 && b == 0; }
    }

    /** A compare-and-set that fails is only a volatile read. */
    static final class FailedCompareAndSetInt extends Program {
        int a(S s) { s.x = 1; INT1.compareAndSet(s, 5, 6); return s.y; }
        int b(S s) { s.y = 1; INT2.compareAndSet(s, 5, 6); return s.x; }
    }

    static final class FailedCompareAndSetByte extends Program {
        int a(S s) { s.x = 1; SMALL1.compareAndSet(s, (byte) 5, (byte) 6); return s.y; }
        int b(S s) { s.y = 1; SMALL2.compareAndSet(s, (byte) 5, (byte) 6); return s.x; }
    }

    /** a writes x, then y; b reads y, then x. 10 is the later write without the earlier one. */
    static final class Message extends Program {
        int a(S s) { s.x = 1; s.y = 1; return 0; }
        int b(S s) { int r = s.y; return r * 10 + s.x; }
    }

    static final class MessageOpaque extends Program {
        int a(S s) { X.setOpaque(s, 1); Y.setOpaque(s, 1); return 0; }
        int b(S s) { int r = (int) Y.getOpaque(s); return r * 10 + (int) X.getOpaque(s); }
    }

    static final class MessageVolatile extends Program {
        int a(S s) { s.x = 1; s.v = 1; return 0; }
        int b(S s) { int r = s.v; return r * 10 + s.x; }
        boolean ruledOut(int a, int b) { return b == 10; }
    }

    static final class MessageReleaseAcquire extends Program {
        int a(S s) { s.x = 1; Y.setRelease(s, 1); return 0; }
        int b(S s) { int r = (int) Y.getAcquire(s); return r * 10 + s.x; }
        boolean ruledOut(int a, int b) { return b == 10; }
    }

    /** One field read twice. 10 is the new value first and then the old one. */
    static final class ReadTwice extends Program {
        int a(S s) { s.x = 1; return 0; }
        int b(S s) { int r = s.x; return r * 10 + s.x; }
    }

    static final class ReadTwiceOpaque extends Program {
        int a(S s) { X.setOpaque(s, 1); return 0; }
        int b(S s) { int r = (int) X.getOpaque(s); return r * 10 + (int) X.getOpaque(s); }
        boolean ruledOut(int a, int b) { return b == 10; }
    }

    /** A new object handed over by a plain write. 2: not there yet. 0: there, without what its constructor wrote. */
    static final class NewObject extends Program {
        int a(S s) { s.box = new Box(1); return 0; }
        int b(S s) { Box r = s.box; return r == null ? 2 : r.f; }
    }

    static final class NewObjectFinalField extends Program {
        int a(S s) { s.finalBox = new FinalBox(1); return 0; }
        int b(S s) { FinalBox r = s.finalBox; return r == null ? 2 : r.f; }
        boolean ruledOut(int a, int b) { return b == 0; }
    }

    /** The object was made before the round; only its field is written here. */
    static final class OldObject extends Program {
        int a(S s) { Box m = s.made; m.f = 1; s.box = m; return 0; }
        int b(S s) { Box r = s.box; return r == null ? 2 : r.f; }
    }

    /** b writes x once a has written w. If a then reads v as 1, b's write of x has come between a's own and a's read. */
    static final class OwnStoreAfterVolatileRead extends Program {
        int a(S s) { s.x = 1; s.w = 1; int t = s.v; int r = s.x; return t * 10 + r; }
        int b(S s) { while (s.w == 0) { } s.x = 2; s.v = 1; return 0; }
        boolean ruledOut(int a, int b) { return a == 11; }
    }

    static final List<Program> ALL = List.of(new StoreThenLoad(), new StoreThenLoadVolatile(), new VolatileStoreThenPlainLoad(), new FullFence(),
            new FullFenceTwice(), new VolatileReadUnused(), new VolatileReadUsed(), new AddUnused(), new LoadThenStore(), new LoadThenVolatileStore(),
            new StoreThenLock(), new UnlockThenLoad(), new VolatileStoreThenLock(), new FailedCompareAndSetInt(), new FailedCompareAndSetByte(),
            new Message(), new MessageOpaque(), new MessageVolatile(), new MessageReleaseAcquire(), new ReadTwice(), new ReadTwiceOpaque(),
            new NewObject(), new NewObjectFinalField(), new OldObject(), new OwnStoreAfterVolatileRead());

    static volatile int round, doneA;
    static int sink;

    public static void main(String[] args) throws Exception {
        if (args.length == 2) {
            for (Program p : ALL) {
                if (p.getClass().getSimpleName().equals(args[0])) {
                    run(p, Integer.parseInt(args[1]));
                }
            }
            return;
        }
        boolean hotspot = !System.getProperty("java.vm.name").contains("OpenJ9");
        List<List<String>> compilers = hotspot
                ? List.of(List.of(), List.of("-XX:-TieredCompilation"), List.of("-XX:TieredStopAtLevel=1"), List.of("-Xint"))
                : List.of(List.of(), List.of("-Xint"));
        System.out.println(System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version") + ", " + System.getProperty("os.name") + " "
                + System.getProperty("os.arch") + ", " + Runtime.getRuntime().availableProcessors() + " processors");
        for (List<String> compiler : compilers) {
            System.out.println("\n" + (compiler.isEmpty() ? "as it starts by itself" : compiler.get(0)));
            for (Program p : ALL) {
                List<String> java = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java"));
                java.addAll(compiler);
                if (hotspot) { // Each side stays a method of its own, so that nothing of the loop around it is mixed in.
                    java.addAll(List.of("-XX:CompileCommand=quiet", "-XX:CompileCommand=dontinline,Outcomes$*::a", "-XX:CompileCommand=dontinline,Outcomes$*::b"));
                }
                java.addAll(List.of("-cp", System.getProperty("java.class.path"), "Outcomes", p.getClass().getSimpleName(),
                        compiler.contains("-Xint") ? "300000" : "3000000"));
                System.out.flush();
                new ProcessBuilder(java).inheritIO().start().waitFor();
            }
        }
    }

    /** Both threads start each round at about the same time, each after a short wait drawn anew. A fresh object each round. */
    private static void run(Program p, int rounds) throws InterruptedException {
        int batch = 100_000;
        TreeMap<String, Integer> seen = new TreeMap<>();
        int ruledOut = 0;
        SplittableRandom random = new SplittableRandom(1);
        for (int done = 0; done < rounds; done += batch) {
            S[] all = new S[batch + 1];
            int[] a = new int[batch + 1], b = new int[batch + 1], waitA = new int[batch + 1], waitB = new int[batch + 1];
            for (int i = 1; i <= batch; i++) {
                all[i] = new S();
                waitA[i] = random.nextInt(60);
                waitB[i] = random.nextInt(60);
            }
            round = 0;
            doneA = 0;
            Thread other = new Thread(() -> sidesA(p, all, a, waitA));
            other.start();
            sidesB(p, all, b, waitB);
            other.join();
            for (int i = 1; i <= batch; i++) {
                seen.merge(a[i] + "," + b[i], 1, Integer::sum);
                ruledOut += p.ruledOut(a[i], b[i]) ? 1 : 0;
            }
        }
        boolean any = false;
        for (int i = 0; i < 23 && !any; i++) {
            for (int j = 0; j < 23 && !any; j++) {
                any = p.ruledOut(i, j);
            }
        }
        System.out.printf("%-28s %s%s%n", p.getClass().getSimpleName(), seen, any ? "  ruled out by Java: " + ruledOut : "");
    }

    private static void sidesA(Program p, S[] all, int[] results, int[] waits) {
        int k = 0;
        for (int i = 1; i < all.length; i++) {
            while (round != i) {
                Thread.onSpinWait();
            }
            for (int j = 0; j < waits[i]; j++) {
                k += j ^ i;
            }
            results[i] = p.a(all[i]);
            doneA = i;
        }
        sink = k;
    }

    private static void sidesB(Program p, S[] all, int[] results, int[] waits) {
        int k = 0;
        for (int i = 1; i < all.length; i++) {
            round = i;
            for (int j = 0; j < waits[i]; j++) {
                k += j ^ i;
            }
            results[i] = p.b(all[i]);
            while (doneA != i) {
                Thread.onSpinWait();
            }
        }
        sink = k;
    }
}
