import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;

/** Two threads each, for the compiler: accesses by a VarHandle in every mode, and what a method called has of its own. Every one
 * has run once before, so that all names are found. */
public class Handled {
    abstract static class Handle extends Moves.Move {
        static final VarHandle Y, ALL;

        static {
            try {
                Y = MethodHandles.lookup().findVarHandle(Shapes.Shape.class, "y", int.class);
                ALL = MethodHandles.arrayElementVarHandle(int[].class);
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
    }

    /** Plain ones are the field's own accesses. */
    static final class Plain extends Handle {
        int a() { X.set(this, 1); Y.set(this, 1); return 0; }
        int b() { int i = (int) Y.get(this), j = (int) X.get(this); return 10 * i + j; }
        public static void main(String[] args) throws Exception { new Plain().run(new Plain()); }
    }

    static final class Opaque extends Handle {
        int a() { X.setOpaque(this, 1); Y.setOpaque(this, 1); return 0; }
        int b() { int i = (int) Y.getOpaque(this), j = (int) X.getOpaque(this); return 10 * i + j; }
        public static void main(String[] args) throws Exception { new Opaque().run(new Opaque()); }
    }

    static final class Releases extends Handle {
        int a() { x = 1; Y.setRelease(this, 1); return 0; }
        int b() { int i = (int) Y.getAcquire(this), j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new Releases().run(new Releases()); }
    }

    /** What is stored with release is loaded with nothing. */
    static final class ReleasesForNobody extends Handle {
        int a() { x = 1; Y.setRelease(this, 1); return 0; }
        int b() { int i = (int) Y.get(this), j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new ReleasesForNobody().run(new ReleasesForNobody()); }
    }

    /** A plain load by a handle and one by its name are of one field. */
    static final class ByBoth extends Handle {
        int a() { x = 1; y = 1; return 0; }
        int b() { int i = x, j = y, k = (int) X.get(this); return 100 * i + 10 * j + k; }
        public static void main(String[] args) throws Exception { new ByBoth().run(new ByBoth()); }
    }

    static final class Swaps extends Handle {
        int a() { x = 1; Y.compareAndSet(this, 0, 1); return 0; }
        int b() { int i = Y.compareAndSet(this, 1, 1) ? 1 : 0, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new Swaps().run(new Swaps()); }
    }

    /** Each says by a swap that it is there, and then looks for the other. */
    static final class SwapThenLoad extends Handle {
        int a() { X.compareAndSet(this, 0, 1); return y; }
        int b() { Y.compareAndSet(this, 0, 1); return x; }
        public static void main(String[] args) throws Exception { new SwapThenLoad().run(new SwapThenLoad()); }
    }

    static final class ExchangeThenLoad extends Handle {
        int a() { X.getAndSet(this, 1); return y; }
        int b() { Y.getAndSet(this, 1); return x; }
        public static void main(String[] args) throws Exception { new ExchangeThenLoad().run(new ExchangeThenLoad()); }
    }

    /** Waits by a plain load for what the other says. */
    static final class Waits extends Handle {
        int a() { while ((int) X.get(this) == 0) { } return 1; }
        int b() { X.set(this, 1); return 1; }
        void run(Shapes.Shape first) throws Exception {
            first.x = 1;
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new Waits().run(new Waits()); }
    }

    static final class WaitsOpaquely extends Handle {
        int a() { while ((int) X.getOpaque(this) == 0) { } return 1; }
        int b() { X.setOpaque(this, 1); return 1; }
        void run(Shapes.Shape first) throws Exception {
            first.x = 1;
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new WaitsOpaquely().run(new WaitsOpaquely()); }
    }

    /** A lock of the program's own. */
    static final class OwnLock extends Handle {
        final AtomicInteger lock = new AtomicInteger();
        boolean tries() { return lock.compareAndSet(0, 1); }
        void leaves() { lock.setRelease(0); }
        int a() { if (!tries()) { return 5; } x = 1; y = 1; leaves(); return 0; }
        int b() { if (!tries()) { return 5; } int i = y, j = x; leaves(); return 10 * i + j; }
        public static void main(String[] args) throws Exception { new OwnLock().run(new OwnLock()); }
    }

    /** What is called makes an object and gives it out before it is filled, as far as the other can see. */
    static final class MakesAndGives extends Handle {
        void gives() { box = new Shapes.Box(1); }
        int a() { gives(); return 0; }
        int b() { Shapes.Box b = box; return b == null ? 2 : b.in; }
        public static void main(String[] args) throws Exception { new MakesAndGives().run(new MakesAndGives()); }
    }

    /** Two frames deep in one compiled one, and somebody asks for them. */
    static final class Asks extends Handle {
        static String asked;
        static void asks() { asked = new Throwable().getStackTrace()[2].getMethodName() + StackWalker.getInstance().walk(s -> s.skip(2).findFirst().get().getMethodName()); }
        void middle() { x++; asks(); }
        int a() { middle(); return x; }
        int b() { return 0; }
        String end() { return asked + " " + r; }
        public static void main(String[] args) throws Exception { new Asks().run(new Asks()); }
    }

    /** The third load may be the first one, if the compiler joins two that are opaque. */
    static final class LoadsOpaqueAgain extends Handle {
        int a() { y = 1; x = 1; return 0; }
        int b() { int i = (int) Y.getOpaque(this), j = x, k = (int) Y.getOpaque(this); return 100 * i + 10 * j + k; }
        public static void main(String[] args) throws Exception { new LoadsOpaqueAgain().run(new LoadsOpaqueAgain()); }
    }

    abstract static class Others extends Handle {
        static int still;
        static final VarHandle V, STILL;

        static {
            try {
                V = MethodHandles.lookup().findVarHandle(Shapes.Shape.class, "v", int.class);
                STILL = MethodHandles.lookup().findStaticVarHandle(Others.class, "still", int.class);
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
    }

    /** A volatile field, once by its name and once by a handle. */
    static final class LoadsVolatileByBoth extends Others {
        int a() { v = 1; x = 1; return 0; }
        int b() { int i = v, j = x, k = (int) V.getVolatile(this); return 100 * i + 10 * j + k; }
        public static void main(String[] args) throws Exception { new LoadsVolatileByBoth().run(new LoadsVolatileByBoth()); }
    }

    /** A plain load of a static field before a store to another. */
    static final class LoadsStatic extends Others {
        int a() { int i = (int) STILL.get(); x = 1; return i; }
        int b() { int i = x; STILL.set(1); return i; }
        void run() throws Exception {
            still = 0;
            super.run();
        }
        public static void main(String[] args) throws Exception { new LoadsStatic().run(new LoadsStatic()); }
    }

    /** The same of a volatile field, whose stores are volatile. */
    static final class LoadsVolatilePlainly extends Others {
        int a() { int i = (int) V.get(this); x = 1; return i; }
        int b() { int i = x; v = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadsVolatilePlainly().run(new LoadsVolatilePlainly()); }
    }

    /** What is added and exchanged, alone. */
    static final class Atomics extends Handle {
        final AtomicInteger n = new AtomicInteger(5);
        int a() { return (int) X.getAndAdd(this, 3) + 10 * (int) X.getAndSet(this, 7) + 100 * n.incrementAndGet() + (int) Y.getAndBitwiseOr(this, 6); }
        int b() { return 0; }
        public static void main(String[] args) throws Exception { new Atomics().run(new Atomics()); }
    }
}
