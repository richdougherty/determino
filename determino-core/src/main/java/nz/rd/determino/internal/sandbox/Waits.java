package nz.rd.determino.internal.sandbox;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;

/**
 * What the threads of a deadlock wait for, in words: which lock, and which thread has it; and which of them wait in a
 * circle. One per run, asked as it ends.
 */
final class Waits {
    private final Machine machine;
    /** What threads are parked for, numbered by class as they are named ({@code ReentrantLock#1}): the same in each run. */
    private final Map<Object, String> named = new IdentityHashMap<>();

    Waits(Machine machine) {
        this.machine = machine;
    }

    /** What the thread {@code id}, before {@code step}, waits to do; null where the step says it as well. */
    String to(String id, Op step) {
        String to = what(id, step);
        return isTheOnlyWorker(id)
                ? (to == null ? step.toString() : to)
                        + " (it is the common pool's only worker, with 2 processors: processors(3) gives it two)"
                : to;
    }

    /** A task that waits for another in a pool of one: right, and a surprise to whoever set the processors for another reason. */
    private boolean isTheOnlyWorker(String id) {
        if (machine.config.jvm().processors() != 2) {
            return false;
        }
        for (Ctx c : machine.threads.ctxOf.values()) {
            if (c.id().equals(id)) {
                return c.name().startsWith("ForkJoinPool.commonPool-worker-");
            }
        }
        return false;
    }

    private String what(String id, Op step) {
        if (step.what().equals("lock") && step.target() != null) {
            Ctx owner = machine.monitors.ownerOf(step.target());
            return owner == null ? null : "lock " + step.target() + ", held by " + owner.name();
        }
        if (step.what().equals("join") && step.target() != null) {
            Ctx joined = joined(step);
            return joined == null ? null : "join thread " + joined.name();
        }
        if (!step.what().equals("park")) {
            return null;
        }
        Object blocker = blockerOf(id);
        if (blocker == null) {
            return "be unparked";
        }
        Ctx owner = ownerOf(blocker);
        return owner == null
                ? "be unparked, parked for " + name(blocker)
                : "lock " + name(blocker) + ", held by " + owner.name();
    }

    /**
     * Whether the thread {@code id}, before {@code step}, can never go on, whatever any other does: it waits for a lock, a
     * class's initialiser or the end of a thread, whose thread waits so for another, round in a circle.
     */
    boolean inACycle(String id, Op step) {
        Set<String> seen = new HashSet<>();
        Ctx next = waitsFor(id, step);
        while (next != null && seen.add(next.id())) {
            Op its = next.blockedOn(next);
            next = its == null ? null : waitsFor(next.id(), its);
        }
        return next != null;
    }

    /** The one thread that can let the thread {@code id} go on, before {@code step}: null if any might. */
    private Ctx waitsFor(String id, Op step) {
        if (step.target() == null) {
            return null;
        }
        return switch (step.what()) {
            case "lock" -> machine.monitors.ownerOf(step.target());
            case "initialise" -> machine.classInit.initialiserOf(step.target());
            case "join" -> joined(step);
            case "park" -> {
                Object blocker = blockerOf(id);
                yield blocker == null ? null : ownerOf(blocker);
            }
            default -> null;
        };
    }

    private Ctx joined(Op step) {
        String target = step.target().toString();
        for (Ctx c : machine.threads.ctxOf.values()) {
            if (target.equals("thread " + c.id())) {
                return c;
            }
        }
        return null;
    }

    private Object blockerOf(String id) {
        for (Map.Entry<Thread, Ctx> e : machine.threads.ctxOf.entrySet()) {
            if (e.getValue().id().equals(id)) {
                return machine.parking.blockerOf(e.getKey());
            }
        }
        return null;
    }

    private String name(Object blocker) {
        String known = named.get(blocker);
        if (known != null) {
            return known;
        }
        // A synchroniser parks for a class of its own inside: ReentrantLock$NonfairSync, CountDownLatch$Sync.
        String cls = blocker.getClass().getName();
        cls = cls.substring(Math.max(cls.lastIndexOf('.'), cls.lastIndexOf('/')) + 1)
                .replaceAll("\\$\\w*Sync$", "");
        cls = cls.substring(cls.lastIndexOf('$') + 1);
        String prefix = cls + "#";
        String name = prefix
                + (1 + named.values().stream().filter(n -> n.startsWith(prefix)).count());
        named.put(blocker, name);
        return name;
    }

    /** Who holds {@code blocker}, if it is a lock of java.util.concurrent.locks that one thread has; else null. */
    private Ctx ownerOf(Object blocker) {
        for (Class<?> c = blocker.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getSimpleName().equals("AbstractOwnableSynchronizer")) {
                try {
                    Field f = c.getDeclaredField("exclusiveOwnerThread");
                    f.setAccessible(true);
                    return f.get(blocker) instanceof Thread t ? machine.threads.ctxOf.get(t) : null;
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null; // The JDK's own, left outside.
                }
            }
        }
        return null;
    }
}
