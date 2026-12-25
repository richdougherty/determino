package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.sched.Places;

/**
 * Holds an early initialization against what the program does before it first uses the class.
 *
 * <p>A class of the JDK's that earlier runs initialized while threads ran is initialized before the first thread
 * starts ({@code Places.early}). That moves its initializer forward, over everything the program does between the
 * first start and its first use of the class. The move changes nothing only if the two don't meet: the program
 * writes nothing there that the initializer read or wrote, and reads nothing that the initializer wrote. Where they
 * do meet, the run is one that no JVM has (a thread sets a property and then first uses a class whose initializer
 * reads it: early, the initializer read the property before it was set).
 *
 * <p>So the places an early initializer reads and writes are kept, but for what it made itself (objects it
 * allocated, statics of classes it initialized: the program can't have them before its first use), until the
 * program first uses the class. A program's access that meets one takes the class out of the early ones
 * ({@code Places.notEarly}); the search then starts over without it, and this run is not kept.
 *
 * <p>One exception is made by name: the JDK's set of thread containers ({@link #inTheSetOfContainers}).
 *
 * <p>Seen are the accesses that ask {@link Machine#visible} and the copies of arrays. What a model of a native does
 * to memory by itself is not seen, neither by the initializer nor by the program.
 */
final class EarlyWatch {
    private final Machine vm;
    /** The class whose early initialization runs now, with all that it sets off; null: none. */
    private Klass now;
    /** Objects of the first thread with a higher number were allocated by the early initializations. */
    private long madeFrom = -1;
    /** For each place an early initializer touched: which classes' did, and whether one wrote it. */
    private final Map<Long, Map<Integer, List<Touch>>> touched = new HashMap<>();
    /** How many classes are watched: initialized early and not yet used by the program. */
    private int open;

    /**
     * Off ({@code -Dinterp.earlyWatch=false}): a class stays early whatever the program does before it first uses it.
     * A search is then cheaper where the watch takes a class out whose initializer is long (ForkJoinPool, met by a
     * pool's thread that ends: both count in the set of thread containers), and may show an outcome that no JVM has.
     */
    private final boolean holds = !"false".equals(System.getProperty("interp.earlyWatch"));

    private record Touch(Klass by, boolean wrote) {}

    EarlyWatch(Machine vm) {
        this.vm = vm;
    }

    /** An early initialization begins: what happens until the next is its doing. */
    void begins(GuestThread t, Klass k) {
        if (madeFrom < 0) {
            madeFrom = ((long) t.stableId << 32) | t.allocations;
        }
        now = k;
        if (!k.earlyUnused) {
            k.earlyUnused = true;
            open++;
        }
    }

    /** The early initializations are over, and the program goes on. */
    void over() {
        now = null;
    }

    /** The class whose early initializer runs at this moment, or null: not one that has ended, with the next not begun. */
    Klass insideOne() {
        return now != null && now.init == Klass.Init.RUNNING ? now : null;
    }

    /** A class's initialization begins inside an early one: its statics are the early one's own making. */
    boolean running() {
        return now != null;
    }

    /** The program comes to a class that was initialized early: from here on the two are in the order of any run. */
    void used(Klass k) {
        if (now == null && k.earlyUnused) {
            k.earlyUnused = false;
            open--;
        }
    }

    /** An access of a field, a static or an element. */
    void access(GuestThread t, Loc.Holder holder, int index, boolean write) {
        if (now != null) {
            if (index >= 0 && !ownMaking(holder) && !inTheSetOfContainers(t)) {
                List<Touch> l = touched.computeIfAbsent(Places.holderId(holder), h -> new HashMap<>()).computeIfAbsent(index, i -> new ArrayList<>(1));
                if (l.stream().noneMatch(x -> x.by == now && (x.wrote || !write))) {
                    l.add(new Touch(now, write));
                }
            }
            return;
        }
        if (open == 0 || index < 0 || !holds) {
            return;
        }
        Map<Integer, List<Touch>> of = touched.get(Places.holderId(holder));
        List<Touch> l = of == null ? null : of.get(index);
        if (l == null) {
            return;
        }
        for (Touch x : l) {
            if (x.by.earlyUnused && (write || x.wrote)) {
                x.by.earlyUnused = false;
                open--;
                vm.places.notEarly(x.by.name);
            }
        }
    }

    /** As {@link #access}, for a run of elements or all fields: a copy. */
    void range(GuestThread t, Loc.Holder holder, int from, int n, boolean write) {
        if (now != null && !ownMaking(holder) || now == null && open > 0 && touched.containsKey(Places.holderId(holder))) {
            for (int i = 0; i < n; i++) {
                access(t, holder, from + i, write);
            }
        }
    }

    /**
     * The one exception, by name: what an early initializer does inside {@code ThreadContainers.registerContainer}
     * and {@code deregisterContainer} is not kept. The JDK holds every thread container in one set; ForkJoinPool's
     * initializer puts the common pool's there, and a thread that ends an executor takes that executor's out. Both
     * write the set's count, so they meet, and ForkJoinPool (which every wait on a Condition comes to) would be taken
     * out for any program that shuts a pool down in a thread. But each puts or takes its own key, in either order
     * the set holds the same, and a program reads the set only by a thread dump, which is not modelled.
     */
    private static boolean inTheSetOfContainers(GuestThread t) {
        for (int i = t.frames.size() - 1; i >= 0; i--) {
            Klass.Method m = t.frames.get(i).m;
            if (m.owner.name.equals("jdk/internal/vm/ThreadContainers") && (m.name.equals("registerContainer") || m.name.equals("deregisterContainer"))) {
                return true;
            }
        }
        return false;
    }

    private boolean ownMaking(Loc.Holder holder) {
        if (holder instanceof Ref r) {
            return r.id >>> 32 == madeFrom >>> 32 && r.id > madeFrom;
        }
        return holder instanceof Klass k && k.initInEarly;
    }
}
