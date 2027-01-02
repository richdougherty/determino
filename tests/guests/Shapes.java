import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Small programs for two threads, each a class of its own: what they print depends on the order of their loads and
 * stores. The names are those that the literature on processors has for them. */
public class Shapes {
    static class Box {
        int in;

        Box(int in) {
            this.in = in;
        }

        /** Not final, so a call has to ask the object for its class. */
        int in() {
            return in;
        }
    }

    static final class Kept {
        final int in;

        Kept(int in) {
            this.in = in;
        }
    }

    abstract static class Shape {
        int x, y, r, s;
        volatile int v, w;
        Box box;
        Kept kept;
        final int[] all = new int[2];

        static final VarHandle X;

        static {
            try {
                X = MethodHandles.lookup().findVarHandle(Shape.class, "x", int.class);
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }

        /** What the thread saw. */
        abstract int a();

        abstract int b();

        String end() {
            return r + "," + s;
        }

        /** What another one does first is linked when it comes to it. */
        void run(Shape first) throws Exception {
            first.a();
            first.b();
            run();
        }

        void run() throws Exception {
            // So that what is loaded or looked up the first time is there.
            new Box(0);
            new Kept(0);
            VarHandle.fullFence();
            VarHandle.storeStoreFence();
            VarHandle.loadLoadFence();
            Thread a = new Thread(() -> {
                r = a();
            });
            Thread b = new Thread(() -> {
                s = b();
            });
            a.start();
            b.start();
            a.join();
            b.join();
            System.out.println(end());
        }
    }

    static final class StoreBuffering extends Shape {
        int a() { x = 1; return y; }
        int b() { y = 1; return x; }
        public static void main(String[] args) throws Exception { new StoreBuffering().run(); }
    }

    static final class StoreBufferingVolatile extends Shape {
        int a() { v = 1; return w; }
        int b() { w = 1; return v; }
        public static void main(String[] args) throws Exception { new StoreBufferingVolatile().run(); }
    }

    /** The store is in a method of its own. */
    static final class StoreBufferingMixed extends Shape {
        void sets() { v = 1; }
        int a() { sets(); return w; }
        int b() { w = 1; VarHandle.fullFence(); return v; }
        public static void main(String[] args) throws Exception { new StoreBufferingMixed().run(new StoreBufferingMixed()); }
    }

    /** A plain load can pass the volatile store before it, if that is only a releasing one. */
    static final class StoreBufferingPlainLoads extends Shape {
        int a() { v = 1; return x; }
        int b() { x = 1; VarHandle.fullFence(); return v; }
        public static void main(String[] args) throws Exception { new StoreBufferingPlainLoads().run(); }
    }

    static final class MessagePassing extends Shape {
        int a() { x = 1; y = 1; return 0; }
        int b() { int i = y, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new MessagePassing().run(); }
    }

    static final class MessagePassingVolatile extends Shape {
        int a() { x = 1; v = 1; return 0; }
        int b() { int i = v, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new MessagePassingVolatile().run(); }
    }

    /** The place of the second load is made from what the first gave. */
    static final class MessagePassingIndex extends Shape {
        int a() { all[1] = 1; VarHandle.storeStoreFence(); y = 1; return 0; }
        int b() { int i = y, j = all[i]; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new MessagePassingIndex().run(); }
    }

    /** Whether the second load is done depends on the first, and not its place. */
    static final class MessagePassingBranch extends Shape {
        int a() { x = 1; VarHandle.storeStoreFence(); y = 1; return 0; }
        int b() { int i = y; return i == 1 ? x : 2; }
        public static void main(String[] args) throws Exception { new MessagePassingBranch().run(); }
    }

    static final class Publishes extends Shape {
        int a() { box = new Box(1); return 0; }
        int b() { Box b = box; return b == null ? 2 : b.in; }
        public static void main(String[] args) throws Exception { new Publishes().run(); }
    }

    /** The call needs an object that is only just being loaded, the first time that it is come to. */
    static final class CallsLoaded extends Shape {
        int a() { box = new Box(1); return 0; }
        int b() { return box.in(); }
        public static void main(String[] args) throws Exception {
            CallsLoaded s = new CallsLoaded();
            s.box = new Box(2);
            s.run();
        }
    }

    static final class PublishesFinal extends Shape {
        int a() { kept = new Kept(1); return 0; }
        int b() { Kept b = kept; return b == null ? 2 : b.in; }
        public static void main(String[] args) throws Exception { new PublishesFinal().run(); }
    }

    /** The constructor of a final field ends with a barrier: for what comes after it, one for all or one for stores. */
    static final class FinalThenLoads extends Shape {
        int a() { x = 1; new Kept(1); return y; }
        int b() { y = 1; VarHandle.fullFence(); return x; }
        public static void main(String[] args) throws Exception { new FinalThenLoads().run(); }
    }

    static final class LoadBuffering extends Shape {
        int a() { int i = x; y = 1; return i; }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadBuffering().run(); }
    }

    /** What is stored was loaded before: a number can't come from nowhere. */
    static final class LoadBufferingData extends Shape {
        int a() { int i = x; y = i; return i; }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadBufferingData().run(); }
    }

    static final class LoadBufferingVolatile extends Shape {
        int a() { int i = v; y = 1; return i; }
        int b() { int i = y; v = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadBufferingVolatile().run(); }
    }

    static final class TwoLoadsOfOne extends Shape {
        int a() { x = 1; return 0; }
        int b() { int i = x, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new TwoLoadsOfOne().run(); }
    }

    static final class TwoStoresEach extends Shape {
        int a() { x = 1; y = 2; return 0; }
        int b() { y = 1; x = 2; return 0; }
        String end() { return x + "," + y; }
        public static void main(String[] args) throws Exception { new TwoStoresEach().run(); }
    }

    /** Two stores beside a store and a load, all volatile: 0,2 needs an order that isn't that of either thread. */
    static final class StoresBesideLoad extends Shape {
        int a() { v = 1; w = 1; return 0; }
        int b() { w = 2; return v; }
        String end() { return s + "," + w; }
        public static void main(String[] args) throws Exception { new StoresBesideLoad().run(); }
    }

    static final class StoreBufferingLocked extends Shape {
        int a() { synchronized (this) { x = 1; return y; } }
        int b() { synchronized (this) { y = 1; return x; } }
        public static void main(String[] args) throws Exception { new StoreBufferingLocked().run(); }
    }

    /** Each stores in a monitor of its own and loads after it: the store can still wait, if leaving is no barrier. */
    static final class StoreBufferingAfterMonitors extends Shape {
        int a() { synchronized (all) { x = 1; } return y; }
        int b() { synchronized (this) { y = 1; } return x; }
        public static void main(String[] args) throws Exception { new StoreBufferingAfterMonitors().run(); }
    }

    /** The same with a monitor that the thread holds again: it lets go once and still has it. */
    static final class StoreBufferingHeldAgain extends Shape {
        int a() { synchronized (all) { synchronized (all) { x = 1; } return y; } }
        int b() { synchronized (this) { synchronized (this) { y = 1; } return x; } }
        public static void main(String[] args) throws Exception { new StoreBufferingHeldAgain().run(); }
    }

    /** The stores before the monitor can go into it, if entering only acquires. */
    static final class StoresIntoMonitor extends Shape {
        int a() { x = 1; synchronized (all) { y = 1; } return 0; }
        int b() { int i = y; VarHandle.loadLoadFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoresIntoMonitor().run(); }
    }

    /** The store after the monitor can be seen before what was done in it, unless leaving it is a barrier. */
    static final class StoreAfterMonitor extends Shape {
        int a() { synchronized (all) { x = 1; } y = 1; return 0; }
        int b() { int i = y; VarHandle.loadLoadFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreAfterMonitor().run(); }
    }

    /** The store is made in a monitor that the thread then enters again, and loads in. */
    static final class StoreBufferingEntersAgain extends Shape {
        int a() { synchronized (all) { x = 1; synchronized (all) { return y; } } }
        int b() { synchronized (this) { y = 1; synchronized (this) { return x; } } }
        public static void main(String[] args) throws Exception { new StoreBufferingEntersAgain().run(new StoreBufferingEntersAgain()); }
    }

    /** Between its store and its load each thread enters and leaves a monitor that only it takes. */
    abstract static class BesideMonitor extends Shape {
        final Object mine = lock(), others = lock();

        abstract Object lock();

        int a() { synchronized (mine) { } x = 1; synchronized (mine) { } return y; }
        int b() { synchronized (others) { } y = 1; synchronized (others) { } return x; }
    }

    static final class BesideObject extends BesideMonitor {
        Object lock() { return new Object(); }
        public static void main(String[] args) throws Exception { new BesideObject().run(new BesideObject()); }
    }

    static final class BesideBuffer extends BesideMonitor {
        Object lock() { return new StringBuffer(); }
        public static void main(String[] args) throws Exception { new BesideBuffer().run(new BesideBuffer()); }
    }

    static final class BesideRandom extends BesideMonitor {
        Object lock() { return new java.util.Random(1); }
        public static void main(String[] args) throws Exception { new BesideRandom().run(new BesideRandom()); }
    }

    /** Each thread stores in one region of a monitor that only it takes, and loads in the next: with nothing between them, or
     * with what the class says. Most regions are synchronized methods. */
    abstract static class Joined extends Shape {
        static final Guard ONE_X = new Guard(), ONE_Y = new Guard();
        final Guard mine = new Guard(), others = new Guard();

        int a() { return a(mine); }
        int b() { return b(others); }
        abstract int a(Guard g);
        abstract int b(Guard g);

        static final class Guard {
            synchronized void setsX(Shape s) { s.x = 1; }
            synchronized void setsY(Shape s) { s.y = 1; }
            synchronized int loadsX(Shape s) { return s.x; }
            synchronized int loadsY(Shape s) { return s.y; }
            synchronized void nothing() { }
            static synchronized void ofClass() { }
        }
    }

    static final class JoinedMethods extends Joined {
        int a(Guard g) { g.setsX(this); return g.loadsY(this); }
        int b(Guard g) { g.setsY(this); return g.loadsX(this); }
        public static void main(String[] args) throws Exception { new JoinedMethods().run(new JoinedMethods()); }
    }

    static final class JoinedOverBranch extends Joined {
        int a(Guard g) { g.setsX(this); if (all[0] == 5) { all[1] = 1; } else { all[1] = 2; } return g.loadsY(this); }
        int b(Guard g) { g.setsY(this); if (all[0] == 5) { all[1] = 1; } else { all[1] = 2; } return g.loadsX(this); }
        public static void main(String[] args) throws Exception { new JoinedOverBranch().run(new JoinedOverBranch()); }
    }

    static final class JoinedInAnArm extends Joined {
        int a(Guard g) { g.setsX(this); if (all[0] == 5) { v = 1; return 7; } return g.loadsY(this); }
        int b(Guard g) { g.setsY(this); if (all[0] == 5) { v = 1; return 7; } return g.loadsX(this); }
        public static void main(String[] args) throws Exception { new JoinedInAnArm().run(new JoinedInAnArm()); }
    }

    static final class JoinedFromAnArm extends Joined {
        int a(Guard g) { if (all[0] == 5) { x = 1; } else { g.setsX(this); } return g.loadsY(this); }
        int b(Guard g) { if (all[0] == 5) { y = 1; } else { g.setsY(this); } return g.loadsX(this); }
        public static void main(String[] args) throws Exception { new JoinedFromAnArm().run(new JoinedFromAnArm()); }
    }

    /** The barrier is before the store. */
    static final class JoinedOverFence extends Joined {
        int a(Guard g) { g.nothing(); VarHandle.fullFence(); x = 1; return g.loadsY(this); }
        int b(Guard g) { g.nothing(); VarHandle.fullFence(); y = 1; return g.loadsX(this); }
        public static void main(String[] args) throws Exception { new JoinedOverFence().run(new JoinedOverFence()); }
    }

    static final class JoinedOverVolatile extends Joined {
        int a(Guard g) { g.setsX(this); all[1] = v; return g.loadsY(this); }
        int b(Guard g) { g.setsY(this); all[1] = v; return g.loadsX(this); }
        public static void main(String[] args) throws Exception { new JoinedOverVolatile().run(new JoinedOverVolatile()); }
    }

    static final class JoinedBlocks extends Joined {
        int a(Guard g) { synchronized (g) { x = 1; } synchronized (g) { return y; } }
        int b(Guard g) { synchronized (g) { y = 1; } synchronized (g) { return x; } }
        public static void main(String[] args) throws Exception { new JoinedBlocks().run(new JoinedBlocks()); }
    }

    static final class JoinedMethodAndBlock extends Joined {
        int a(Guard g) { g.setsX(this); synchronized (g) { return y; } }
        int b(Guard g) { g.setsY(this); synchronized (g) { return x; } }
        public static void main(String[] args) throws Exception { new JoinedMethodAndBlock().run(new JoinedMethodAndBlock()); }
    }

    /** The monitors are those of two classes. */
    static final class JoinedClasses extends Joined {
        static final class Another {
            static synchronized void ofClass() { }
        }
        int a(Guard g) { Guard.ofClass(); x = 1; Guard.ofClass(); return y; }
        int b(Guard g) { Another.ofClass(); y = 1; Another.ofClass(); return x; }
        public static void main(String[] args) throws Exception { new JoinedClasses().run(new JoinedClasses()); }
    }

    static final class JoinedKnown extends Joined {
        int a(Guard g) { ONE_X.setsX(this); return ONE_X.loadsY(this); }
        int b(Guard g) { ONE_Y.setsY(this); return ONE_Y.loadsX(this); }
        public static void main(String[] args) throws Exception { new JoinedKnown().run(new JoinedKnown()); }
    }

    static final class JoinedKnownOverBranch extends Joined {
        int a(Guard g) { ONE_X.setsX(this); if (all[0] == 5) { all[1] = 1; } else { all[1] = 2; } return ONE_X.loadsY(this); }
        int b(Guard g) { ONE_Y.setsY(this); if (all[0] == 5) { all[1] = 1; } else { all[1] = 2; } return ONE_Y.loadsX(this); }
        public static void main(String[] args) throws Exception { new JoinedKnownOverBranch().run(new JoinedKnownOverBranch()); }
    }

    /** The first thread has come back to a monitor three times when it stores in it, and then stores behind it. */
    static final class StoreAfterObjectsMonitor extends Shape {
        final Object mine = new Object();

        int a() {
            synchronized (mine) { }
            synchronized (mine) { }
            synchronized (mine) { }
            synchronized (mine) { x = 1; }
            y = 1;
            return 0;
        }

        int b() { int i = y; VarHandle.fullFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreAfterObjectsMonitor().run(); }
    }

    /** An array's, that nobody has taken before. */
    static final class StoreAfterArraysMonitor extends Shape {
        int a() { synchronized (all) { x = 1; } y = 1; return 0; }
        int b() { int i = y; VarHandle.fullFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreAfterArraysMonitor().run(); }
    }

    /** The first thread's own monitor, until the second takes it. */
    static final class OwnMonitorShared extends Shape {
        final Object mine = new Object();

        int a() {
            synchronized (mine) { }
            synchronized (mine) { }
            synchronized (mine) { }
            synchronized (mine) { x = 1; return y; }
        }

        int b() { synchronized (mine) { y = 1; return x; } }
        public static void main(String[] args) throws Exception { new OwnMonitorShared().run(); }
    }

    /** The same with one that begins as somebody's own. */
    static final class OwnBufferShared extends Shape {
        final StringBuffer mine = new StringBuffer();

        int a() { synchronized (mine) { x = 1; return y; } }
        int b() { synchronized (mine) { y = 1; return x; } }
        public static void main(String[] args) throws Exception { new OwnBufferShared().run(); }
    }

    /** One thread enters the monitors of ten objects three times each, and that of one more once. */
    static final class ManyOwnMonitors {
        public static void main(String[] args) {
            for (int i = 0; i <= 10; i++) {
                ManyOwnMonitors it = new ManyOwnMonitors();
                for (int n = i < 10 ? 3 : 1; n > 0; n--) {
                    synchronized (it) { }
                }
            }
            System.out.println("done");
        }
    }

    /** A third thread waits on the monitor that the first leaves before it loads. */
    static final class StoreBufferingAfterWaitedOn extends Shape {
        int a() { synchronized (all) { x = 1; } return y; }
        int b() { y = 1; return x; }
        public static void main(String[] args) throws Exception {
            StoreBufferingAfterWaitedOn it = new StoreBufferingAfterWaitedOn();
            // Each has run once, so that compiled code finds all of it linked.
            it.a();
            it.b();
            it.x = 0;
            it.y = 0;
            Thread a = new Thread(() -> { it.r = it.a(); });
            Thread b = new Thread(() -> { it.s = it.b(); });
            Thread waits = new Thread(() -> {
                synchronized (it.all) {
                    try { it.all.wait(); } catch (InterruptedException e) { }
                }
            });
            waits.setDaemon(true);
            a.start();
            b.start();
            waits.start();
            a.join();
            b.join();
            System.out.println(it.end());
        }
    }

    /** The two meet at the monitor first; the first then takes it again with nobody near, and loads behind it. */
    static final class StoreBufferingAfterContended extends Shape {
        int a() { synchronized (all) { x = 2; } synchronized (all) { x = 1; } return y; }
        int b() { synchronized (all) { } y = 1; return x; }
        public static void main(String[] args) throws Exception {
            StoreBufferingAfterContended it = new StoreBufferingAfterContended();
            it.run(it);
        }
    }

    /** A store ahead of a copy of 2.5 MB, and a thread that looks at the copy first. */
    static final class StoreBeforeLargeCopy extends Shape {
        final long[] from = new long[327_680], to = new long[327_680];
        int a() { x = 1; System.arraycopy(from, 0, to, 0, from.length); return 0; }
        int b() { return (int) to[16] * 10 + x; }
        public static void main(String[] args) throws Exception {
            StoreBeforeLargeCopy it = new StoreBeforeLargeCopy();
            it.from[16] = 7;
            it.run();
        }
    }


    static final class StoreAfterReturn extends Shape {
        void sets() { x = 1; }
        int a() { sets(); y = 1; return 0; }
        int b() { int i = y; VarHandle.loadLoadFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreAfterReturn().run(); }
    }

    /** A native method of the JDK's between the store and the load: the interpreter calls it, C2 has it in place. */
    static final class StoreBufferingOverNative extends Shape {
        int a() { x = 1; Class<?> c = getClass(); return c == null ? 9 : y; }
        int b() { y = 1; Class<?> c = getClass(); return c == null ? 9 : x; }
        public static void main(String[] args) throws Exception {
            // Each has run once before the threads come to it, so that compiled code finds all of it linked.
            StoreBufferingOverNative s = new StoreBufferingOverNative();
            s.x = s.a() + s.b();
            s.y = 0;
            s.x = 0;
            s.run();
        }
    }

    /** The store after an array is made, and the one before. */
    static final class StoreAfterNew extends Shape {
        int a() { x = 1; int[] made = new int[1]; y = 1; return made.length - 1; }
        int b() { int i = y; VarHandle.loadLoadFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreAfterNew().run(); }
    }

    /** The same after a compare-and-swap: as the JDK's own queues have it, a place is taken and then filled. */
    static final class StoreAfterSwap extends Shape {
        int a() { X.compareAndSet(this, 0, 1); y = 1; return 0; }
        int b() { int i = y; VarHandle.loadLoadFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreAfterSwap().run(new StoreAfterSwap()); }
    }

    static final class StoreAfterSwapAcquire extends Shape {
        int a() { X.weakCompareAndSetAcquire(this, 0, 1); y = 1; return 0; }
        int b() { int i = y; VarHandle.loadLoadFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreAfterSwapAcquire().run(new StoreAfterSwapAcquire()); }
    }

    /** What is stored before it is seen before it. */
    static final class StoreBeforeSwapPlain extends Shape {
        int a() { y = 1; X.weakCompareAndSetPlain(this, 0, 1); return 0; }
        int b() { int i = x; VarHandle.loadLoadFence(); int j = y; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreBeforeSwapPlain().run(new StoreBeforeSwapPlain()); }
    }

    static final class SwapThenLoad extends Shape {
        int a() { X.compareAndSet(this, 0, 1); return y; }
        int b() { y = 1; VarHandle.fullFence(); return x; }
        public static void main(String[] args) throws Exception { new SwapThenLoad().run(new SwapThenLoad()); }
    }

    /** The swap finds another value than it wants, so it only loads. */
    static final class StoreThenSwapFails extends Shape {
        int a() { y = 1; return (int) X.compareAndExchange(this, 5, 6); }
        int b() { x = 1; VarHandle.fullFence(); return y; }
        public static void main(String[] args) throws Exception { new StoreThenSwapFails().run(new StoreThenSwapFails()); }
    }

    static final class SwapThenLoadRelease extends Shape {
        int a() { X.weakCompareAndSetRelease(this, 0, 1); return y; }
        int b() { y = 1; VarHandle.fullFence(); return x; }
        public static void main(String[] args) throws Exception { new SwapThenLoadRelease().run(new SwapThenLoadRelease()); }
    }

    /** Nobody else is at that place: a strong one can't fail, a weak one can on a processor without atomics. */
    static final class SwapFails extends Shape {
        int a() { return X.weakCompareAndSetPlain(this, 0, 1) ? 1 : 0; }
        int b() { return 0; }
        public static void main(String[] args) throws Exception { new SwapFails().run(new SwapFails()); }
    }

    static final class SwapFailsStrong extends Shape {
        int a() { return X.compareAndSet(this, 0, 1) ? 1 : 0; }
        int b() { return 0; }
        public static void main(String[] args) throws Exception { new SwapFailsStrong().run(new SwapFailsStrong()); }
    }

    /** Of two that take one place, one does; and what was there can be known late, after a later store is seen. */
    static final class SwapBoth extends Shape {
        int a() { return (int) X.compareAndExchange(this, 0, 1); }
        int b() { return (int) X.compareAndExchange(this, 0, 2); }
        public static void main(String[] args) throws Exception { new SwapBoth().run(new SwapBoth()); }
    }

    /** The store doesn't wait for the number that something else is made of. */
    static final class LoadBufferingBeside extends Shape {
        int a() { int i = x; long k = (i * 2L + 1) << 1; y = 1; return (int) k; }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadBufferingBeside().run(); }
    }

    /** The divisor is there: the quotient waits for the load, the store behind it doesn't. */
    static final class LoadBufferingDivided extends Shape {
        int a() { int i = x; int k = (i * 2 + 4) / 2; y = 1; return k; }
        int b() { int i = y; int k = (i * 2 + 4) / 2; x = 1; return k; }
        public static void main(String[] args) throws Exception { new LoadBufferingDivided().run(); }
    }

    /** What was loaded goes into an array, and the store behind that needs none of it. */
    static final class LoadBufferingIntoArray extends Shape {
        int a() { int i = x; all[0] = i; y = 1; return i; }
        int b() { int i = y; all[1] = i; x = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadBufferingIntoArray().run(); }
    }

    /** A byte is stored as it comes, so the store can wait for it; a boolean is cut first. */
    static final class LoadBufferingIntoBytes extends Shape {
        final byte[] bytes = new byte[2];
        int a() { int i = x; bytes[0] = (byte) i; y = 1; return i; }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadBufferingIntoBytes().run(); }
    }

    /** By 0: that throws, whatever the load gives. */
    static final class LoadBufferingDividedByNothing extends Shape {
        int a() { int i = x; int k; try { k = i / all[0]; } catch (ArithmeticException e) { k = 7; } y = 1; return k; }
        int b() { int i = y; int k; try { k = i / all[0]; } catch (ArithmeticException e) { k = 7; } x = 1; return k; }
        public static void main(String[] args) throws Exception { new LoadBufferingDividedByNothing().run(); }
    }

    /** Here it is made from it. */
    static final class LoadBufferingMade extends Shape {
        int a() { int i = x; y = i + 1; return i; }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadBufferingMade().run(); }
    }

    /** The swap finds the 1 and stores nothing; what was stored before the 1 has to be there for the load after it. */
    static final class SwapFailsThenLoad extends Shape {
        int a() { y = 1; X.setVolatile(this, 1); return 0; }
        int b() { boolean took = X.compareAndSet(this, 0, 2); int j = y; return took ? 10 + j : j; }
        public static void main(String[] args) throws Exception { new SwapFailsThenLoad().run(new SwapFailsThenLoad()); }
    }

    /** Each loads in the monitor what the other stores in it: one of them is there first, and doesn't see the other's. */
    static final class LoadBufferingLocked extends Shape {
        int a() { synchronized (all) { int i = y; x = 1; return i; } }
        int b() { synchronized (all) { int i = x; y = 1; return i; } }
        public static void main(String[] args) throws Exception { new LoadBufferingLocked().run(); }
    }

    /** Who takes the monitor after the first has left it sees what that one stored in it. */
    static final class StoreBufferingBesideMonitor extends Shape {
        int a() { synchronized (all) { x = 1; } return y; }
        int b() { y = 1; synchronized (all) { return x; } }
        public static void main(String[] args) throws Exception { new StoreBufferingBesideMonitor().run(); }
    }

    /** The first store is in a constructor whose class has no final field. */
    static final class StoreAfterConstructor extends Shape {
        static class Sets {
            Sets(Shape s) { s.x = 1; }
        }
        int a() { new Sets(this); y = 1; return 0; }
        int b() { int i = y; VarHandle.loadLoadFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreAfterConstructor().run(new StoreAfterConstructor()); }
    }

    static final class StoreBufferingOpaque extends Shape {
        int a() { X.setOpaque(this, 1); return y; }
        int b() { y = 1; VarHandle.fullFence(); return x; }
        public static void main(String[] args) throws Exception { new StoreBufferingOpaque().run(new StoreBufferingOpaque()); }
    }

    static final class MessagePassingFences extends Shape {
        int a() { x = 1; VarHandle.fullFence(); y = 1; return 0; }
        int b() { int i = y; VarHandle.fullFence(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new MessagePassingFences().run(); }
    }

    /** The constructor that stores to the final field is the other one, and ends before the last store. */
    static final class StoreAfterOtherConstructor extends Shape {
        static final class Pair {
            final int first;
            int second;

            Pair(int first) { this.first = first; }

            Pair() {
                this(1);
                second = 1;
            }
        }

        Pair pair;

        int a() { pair = new Pair(); return 0; }
        int b() { Pair p = pair; return p == null ? 0 : 10 + p.second; }
        public static void main(String[] args) throws Exception { new StoreAfterOtherConstructor().run(); }
    }
}
