import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Two threads each, for the compiler: what one of them can see when it moves, joins or drops loads and stores of the
 * other. Every one has run once before, so that all names are found. */
public class Moves {
    abstract static class Move extends Shapes.Shape {
        @Override
        String end() {
            return r + "," + s + " " + x + y;
        }
    }

    static final class LoadPassesStore extends Move {
        int a() { x = 1; return y; }
        int b() { y = 1; return x; }
        public static void main(String[] args) throws Exception { new LoadPassesStore().run(new LoadPassesStore()); }
    }

    /** One stores in this order, one loads in the other. */
    static final class TwoAndTwo extends Move {
        int a() { x = 1; y = 1; return 0; }
        int b() { int i = y, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new TwoAndTwo().run(new TwoAndTwo()); }
    }

    static final class StorePassesLoad extends Move {
        int a() { int i = x; y = 1; return i; }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new StorePassesLoad().run(new StorePassesLoad()); }
    }

    static final class Volatile extends Move {
        int a() { x = 1; v = 1; return 0; }
        int b() { int i = v, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new Volatile().run(new Volatile()); }
    }

    /** A plain load may go behind a volatile one that comes after it. */
    static final class LoadThenVolatile extends Move {
        int a() { v = 1; x = 1; return 0; }
        int b() { int i = x, j = v; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new LoadThenVolatile().run(new LoadThenVolatile()); }
    }

    /** But not behind one by a VarHandle. */
    static final class LoadThenGetVolatile extends Move {
        int a() { x = 1; y = 1; return 0; }
        int b() { int i = y, j = (int) X.getVolatile(this); return 10 * i + j; }
        public static void main(String[] args) throws Exception { new LoadThenGetVolatile().run(new LoadThenGetVolatile()); }
    }

    /** The third load may be the first one. */
    static final class LoadsAgain extends Move {
        int a() { x = 1; y = 1; return 0; }
        int b() { int i = x, j = y, k = x; return 100 * i + 10 * j + k; }
        public static void main(String[] args) throws Exception { new LoadsAgain().run(new LoadsAgain()); }
    }

    /** What it stored itself it need not load. */
    static final class LoadsItsOwn extends Move {
        int a() { x = 1; int i = y; return 10 * i + x; }
        int b() { x = 2; y = 1; return 0; }
        public static void main(String[] args) throws Exception { new LoadsItsOwn().run(new LoadsItsOwn()); }
    }

    static final class WritesOver extends Move {
        int a() { x = 1; y = 1; x = 2; return 0; }
        int b() { int i = y, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new WritesOver().run(new WritesOver()); }
    }

    /** It waits for the other. */
    static final class Waits extends Move {
        int a() { while (x == 0) { } return 1; }
        int b() { x = 1; return 1; }
        void run(Shapes.Shape first) throws Exception {
            first.x = 1;
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new Waits().run(new Waits()); }
    }

    static final class StoreBehindLoop extends Move {
        int a() { for (int i = 1; i < 3; i++) { x = i; y = i; } return 0; }
        int b() { int i = y, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new StoreBehindLoop().run(new StoreBehindLoop()); }
    }

    /** A loop that the thread doesn't go into: what it would store isn't stored behind it either. */
    static final class LoopNotTaken extends Move {
        int a() { if (x != 0) { int j = 0; do { y = j + 5; j++; } while (j < 3); } return 0; }
        int b() { return 0; }
        LoopNotTaken(int x) { this.x = x; }
        public static void main(String[] args) throws Exception { new LoopNotTaken(0).run(new LoopNotTaken(1)); }
    }

    /** Two regions with the same lock. */
    static final class Regions extends Move {
        int a() {
            synchronized (this) { x = 1; }
            synchronized (this) { y = 1; }
            return 0;
        }
        int b() { int i = y, j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new Regions().run(new Regions()); }
    }

    /** The load may be made while the lock is still held, and the store in the region hasn't reached the other yet. */
    static final class LoadBehindRegion extends Move {
        static final Object ONE = new Object(), TWO = new Object();
        int a() { synchronized (ONE) { x = 1; } return y; }
        int b() { synchronized (TWO) { y = 1; } return x; }
        public static void main(String[] args) throws Exception { new LoadBehindRegion().run(new LoadBehindRegion()); }
    }

    /** The first store is written over, though one to another object's field of that name stands between. */
    static class WritesOverBehind extends Move {
        static final Move OTHER = new Regions();
        int a() { Move o = OTHER; int k = o.y; x = 1; o.x = 1; x = 2; return k; }
        int b() { int i = OTHER.x, j = x; return 10 * i + j; }
        void run(Shapes.Shape first) throws Exception {
            super.run(new WritesOverBehind() {
                int b() {
                    super.b();
                    return OTHER.x = 0;
                }
            });
        }
        public static void main(String[] args) throws Exception { new WritesOverBehind().run(new WritesOverBehind()); }
    }

    /** Its own element, though it stored to another number of another array since. */
    static class OtherElement extends Move {
        static final int[] P = new int[4], Q = new int[4];
        int a() { int[] p = P, q = Q; p[1] = 1; q[3] = 1; int i = y; return 10 * i + p[1]; }
        int b() { if (Q[3] == 1) { P[1] = 2; y = 1; } return 0; }
        void run(Shapes.Shape first) throws Exception {
            super.run(new OtherElement() {
                int b() {
                    super.b();
                    return Q[3] = 0;
                }
            });
        }
        public static void main(String[] args) throws Exception { new OtherElement().run(new OtherElement()); }
    }

    /** The first value is needed only where the compiler thinks it never comes. */
    static final class NeededLate extends Move {
        int a() { int i = x, j = y; if (j == 0) { return 10 + i; } return 5; }
        int b() { y = 1; x = 1; return 0; }
        public static void main(String[] args) throws Exception { new NeededLate().run(new NeededLate()); }
    }

    /** If OTHER were null nobody would ask for i. */
    static final class SureToThrow extends Move {
        static final Move OTHER = new Regions();
        int a() { Move o = OTHER; int i = x; o.box = null; y = 1; return i; }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new SureToThrow().run(new SureToThrow()); }
    }

    static class Fills extends Move {
        static final int[] MANY = new int[4];
        int a() { int[] p = MANY; for (int i = 0; i < 4; i++) { p[i] = 1; } return 0; }
        int b() { int i = MANY[1], j = MANY[0]; return 10 * i + j; }
        void run(Shapes.Shape first) throws Exception {
            super.run(new Fills() {
                int b() {
                    super.b();
                    return MANY[0] = MANY[1] = 0;
                }
            });
        }
        public static void main(String[] args) throws Exception { new Fills().run(new Fills()); }
    }

    /** Of two arrays that one loop stores to. */
    static class FillsTwo extends Move {
        static final int[] MANY = new int[8], OTHERS = new int[8];
        int a() { int[] p = MANY, q = OTHERS; for (int i = 0; i < 8; i++) { p[i] = 1; q[i] = 1; } return 0; }
        int b() { int i = MANY[1], j = OTHERS[0]; return 10 * i + j; }
        static void clear() { for (int i = 0; i < 8; i++) { MANY[i] = OTHERS[i] = 0; } }
        void run(Shapes.Shape first) throws Exception {
            super.run(new FillsTwo() {
                int b() { super.b(); clear(); return 0; }
            });
        }
        public static void main(String[] args) throws Exception { new FillsTwo().run(new FillsTwo()); }
    }

    /** The second vector comes after all of the first turns' stores. */
    static final class FillsTwoLater extends FillsTwo {
        int a() { int[] p = MANY, q = OTHERS; for (int i = 0; i < 8; i++) { p[i] = 1; q[i] = 1; } return 0; }
        int b() { int i = MANY[4], j = OTHERS[3]; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new FillsTwoLater().run(new FillsTwoLater()); }
    }

    /** Here somebody would, but OTHER can't be null any more. */
    static final class AskedBefore extends Move {
        static final Move OTHER = new Regions();
        int a() {
            Move o = OTHER;
            if (o == null) { return 5; }
            int i = x;
            try { o.box = null; } catch (NullPointerException e) { return i; }
            y = 1;
            return i;
        }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new AskedBefore().run(new AskedBefore()); }
    }

    /** Where the ways meet x is what it stored itself, or what is there. */
    static final class StoresOnOneWay extends Move {
        int a() { if (box == null) { x = 1; } int i = y; return 10 * i + x; }
        int b() { x = 2; y = 1; return 0; }
        public static void main(String[] args) throws Exception { new StoresOnOneWay().run(new StoresOnOneWay()); }
    }

    /** Whichever way it goes, it loads x. */
    static final class OnBothWays extends Move {
        int a() { if (y == 1) { return 10 + x; } else { return 20 + x; } }
        int b() { x = 1; y = 1; return 0; }
        public static void main(String[] args) throws Exception {
            // Both ways have been gone before.
            OnBothWays before = new OnBothWays();
            before.b();
            before.a();
            new OnBothWays().run(new OnBothWays());
        }
    }

    /** Of one field, but of two objects. */
    static class TwoObjects extends Move {
        static final Move OTHER = new Regions();
        int a() { Move o = OTHER; int k = o.y, i = x; o.x = 1; return i + k; }
        int b() { int i = OTHER.x; VarHandle.fullFence(); x = 1; return i; }
        void run(Shapes.Shape first) throws Exception {
            super.run(new TwoObjects() {
                int b() {
                    super.b();
                    return OTHER.x = 0;
                }
            });
        }
        public static void main(String[] args) throws Exception { new TwoObjects().run(new TwoObjects()); }
    }

    /** Only the last of a group of stores is made, but each one's value is in it. */
    static final class Sums extends Move {
        int a() { for (int i = 0; i < 4; i++) { x += 1; } return 0; }
        int b() { return x; }
        public static void main(String[] args) throws Exception { new Sums().run(new Sums()); }
    }

    /** Between the store and the load is a lock that nobody else can come by. */
    static final class OwnLock extends Move {
        int a() { x = 1; synchronized (new Object()) { } return y; }
        int b() { y = 1; VarHandle.fullFence(); return x; }
        public static void main(String[] args) throws Exception { new OwnLock().run(new OwnLock()); }
    }

    static final class OwnVolatile extends Move {
        int a() { Mine m = new Mine(); x = 1; m.v = 2; return y + m.v; }
        int b() { y = 1; VarHandle.fullFence(); return x; }
        public static void main(String[] args) throws Exception { new OwnVolatile().run(new OwnVolatile()); }
    }

    static final class Mine {
        volatile int v;
    }

    static final class OwnNested extends Move {
        int a() { Holds h = new Holds(); h.mine = new Mine(); x = 1; h.mine.v = 2; return y + h.mine.v; }
        int b() { y = 1; VarHandle.fullFence(); return x; }
        public static void main(String[] args) throws Exception { new OwnNested().run(new OwnNested()); }
    }

    static final class Holds {
        Mine mine;
    }

    static final class Publishes extends Move {
        int a() { box = new Shapes.Box(1); return 0; }
        int b() { Shapes.Box o = box; return o == null ? 2 : o.in; }
        void run(Shapes.Shape first) throws Exception {
            first.a();
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new Publishes().run(new Publishes()); }
    }

    static final class PublishesFinal extends Move {
        int a() { kept = new Shapes.Kept(1); return 0; }
        int b() { Shapes.Kept o = kept; return o == null ? 2 : o.in; }
        void run(Shapes.Shape first) throws Exception {
            first.a();
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new PublishesFinal().run(new PublishesFinal()); }
    }

    /** A full fence between the store and the load, and another behind. */
    static final class TwoFences extends Move {
        int a() { x = 1; VarHandle.fullFence(); int i = y; VarHandle.fullFence(); return i; }
        int b() { y = 1; VarHandle.fullFence(); int i = x; VarHandle.fullFence(); return i; }
        public static void main(String[] args) throws Exception { new TwoFences().run(new TwoFences()); }
    }

    static final class FenceThenVolatile extends Move {
        int a() { x = 1; VarHandle.fullFence(); int i = y; v = 1; return i; }
        int b() { y = 1; VarHandle.fullFence(); int i = x; w = 1; return i; }
        public static void main(String[] args) throws Exception { new FenceThenVolatile().run(new FenceThenVolatile()); }
    }

    /** With a branch between. */
    static final class FenceThenBranch extends Move {
        int a() { x = 1; VarHandle.fullFence(); int i = y; if (i == 0) { VarHandle.fullFence(); } return i; }
        int b() { y = 1; VarHandle.fullFence(); int i = x; if (i == 0) { VarHandle.fullFence(); } return i; }
        public static void main(String[] args) throws Exception { new FenceThenBranch().run(new FenceThenBranch()); }
    }

    /** The third load may be the first one, though both are volatile. */
    static final class LoadsVolatileAgain extends Move {
        int a() { v = 1; x = 1; return 0; }
        int b() { int i = v, j = x, k = v; return 100 * i + 10 * j + k; }
        public static void main(String[] args) throws Exception { new LoadsVolatileAgain().run(new LoadsVolatileAgain()); }
    }

    /** With a load of another volatile between, or a fence, it may not. */
    static final class LoadsVolatileBehindAnother extends Move {
        int a() { v = 1; w = 1; return 0; }
        int b() { int i = v, j = w, k = v; return 100 * i + 10 * j + k; }
        public static void main(String[] args) throws Exception { new LoadsVolatileBehindAnother().run(new LoadsVolatileBehindAnother()); }
    }

    /** The first store is written over, behind a full fence. */
    static final class WritesOverBehindFence extends Move {
        int a() { x = 1; VarHandle.fullFence(); int i = y; x = 2; return i; }
        int b() { y = 1; VarHandle.fullFence(); return x; }
        public static void main(String[] args) throws Exception { new WritesOverBehindFence().run(new WritesOverBehindFence()); }
    }

    /** What stands between two volatile stores is a plain load. Java leaves it open when that is made. */
    static final class LoadBetweenVolatiles extends Move {
        int a() { v = 1; int i = y; w = 1; return i; }
        int b() { y = 1; VarHandle.fullFence(); return v; }
        public static void main(String[] args) throws Exception {
            new LoadBetweenVolatiles().run(new LoadBetweenVolatiles());
        }
    }

    /** The same with a monitor in the place of the second store. */
    static final class LoadBeforeMonitor extends Move {
        int a() { v = 1; int i = y; synchronized (this) { w = 1; } return i; }
        int b() { y = 1; VarHandle.fullFence(); return v; }
        public static void main(String[] args) throws Exception { new LoadBeforeMonitor().run(new LoadBeforeMonitor()); }
    }

    /** Nobody takes the value of the volatile load. */
    static final class Unused extends Move {
        int a() { v = 1; int unused = w; return y; }
        int b() { y = 1; VarHandle.fullFence(); return v; }
        public static void main(String[] args) throws Exception { new Unused().run(new Unused()); }
    }

    /** Nobody takes what the add gives. The other's store to the counter comes before it or behind. */
    static final class Adds extends Move {
        final AtomicInteger count = new AtomicInteger();
        int a() { count.getAndIncrement(); return y; }
        int b() { y = 1; count.set(5); return 0; }
        String end() { return r + " " + count; }
        public static void main(String[] args) throws Exception { new Adds().run(new Adds()); }
    }

    /** The same, and it takes that. */
    static final class AddsAndTakes extends Move {
        final AtomicInteger count = new AtomicInteger();
        int a() { x = count.getAndIncrement(); return y; }
        int b() { y = 1; count.set(5); return 0; }
        String end() { return r + " " + count; }
        public static void main(String[] args) throws Exception { new AddsAndTakes().run(new AddsAndTakes()); }
    }

    static final class AddsLongs extends Move {
        final AtomicLong count = new AtomicLong(1L << 40);
        int a() { count.getAndAdd(3); return (int) (count.incrementAndGet() >> 38); }
        int b() { return 0; }
        String end() { return r + " " + count; }
        public static void main(String[] args) throws Exception { new AddsLongs().run(new AddsLongs()); }
    }

    /** A new object is handed over between the store of its constructor and a later one to the same field. */
    static final class NewThenHandedOver extends Move {
        int a() { Shapes.Box t = new Shapes.Box(1); if (x == 0) { box = t; } t.in = 2; return 0; }
        int b() { Shapes.Box o = box; return o == null ? 9 : o.in; }
        public static void main(String[] args) throws Exception { new NewThenHandedOver().run(new NewThenHandedOver()); }
    }

    /** The same with no branch between the two stores. */
    static final class NewThenWrittenOver extends Move {
        int a() { Shapes.Box t = new Shapes.Box(1); box = t; t.in = 2; return 0; }
        int b() { Shapes.Box o = box; return o == null ? 9 : o.in; }
        public static void main(String[] args) throws Exception { new NewThenWrittenOver().run(new NewThenWrittenOver()); }
    }

    /** The second load is one call deeper in the same method. */
    static final class LoadsInItself extends Move {
        int a() { x = 1; y = 1; return 0; }
        int b() { return read(1); }
        final int read(int n) { if (n == 0) return x; return 10 * y + read(n - 1); }
        public static void main(String[] args) throws Exception { new LoadsInItself().run(new LoadsInItself()); }
    }
}
