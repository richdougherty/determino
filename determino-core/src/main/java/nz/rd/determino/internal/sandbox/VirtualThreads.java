package nz.rd.determino.internal.sandbox;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * The run's virtual threads and the carriers they run on. A virtual thread runs only while mounted on a carrier, and
 * gives its carrier up when it blocks unless it is pinned (on JDK 21, while it holds a monitor), so with every carrier
 * pinned the threads waiting for one deadlock as they do on the JDK. Every blocking call of the machine waits through
 * {@link #block}, which also makes the thread's later loads no older than its waking.
 */
final class VirtualThreads {
    private final Machine machine;

    VirtualThreads(Machine machine) {
        this.machine = machine;
    }

    /** The virtual threads (by id); those mounted on a carrier now, in the order they mounted; those blocked pinned. */
    private final Set<String> virtualThreads = new HashSet<>();

    private final Set<Ctx> mounted = new LinkedHashSet<>();
    private final Set<Ctx> pinned = new HashSet<>();
    /**
     * What mounting and unmounting change, for the search: who can run next depends on it. Each process (a node's JVM)
     * has carriers of its own. By the node's name, not an object of this run's: a search compares runs' steps.
     */
    private record Carriers(String node, boolean pinned) {
        @Override
        public String toString() { // A deadlock's detail names the pinning it assumed.
            return pinned
                    ? "virtual threads' carriers, pinned (JDK 21 rules; set virtualThreads(.., 25))"
                    : "virtual threads' carriers";
        }
    }

    private Object carriersOf(Ctx ctx) {
        Nodes.Node jvm = jvm(ctx);
        return new Carriers(jvm == null ? null : jvm.name, machine.config.jvm().monitorsPin());
    }

    private Nodes.Node jvm(Ctx ctx) {
        Nodes.Node n = machine.world.nodes.node(ctx);
        return n == null ? null : n.jvm();
    }

    /** Whether {@code t} is a virtual thread of the run's ({@code ThreadBuilders.Virtual}). */
    static boolean isVirtual(Thread t) {
        return t.getClass().getName().equals("nz.rd.determino.internal.guest.ThreadBuilders$Virtual");
    }

    private int carriers() {
        return machine.config.jvm().carriers() > 0
                ? machine.config.jvm().carriers()
                : machine.config.jvm().processors();
    }

    /**
     * Whether a carrier of the thread's process is free. One is taken by each mounted virtual thread that can run or is blocked pinned; one
     * blocked anywhere else than {@link #block} (I/O, the network) is taken as having given its carrier up, though it
     * doesn't wait for one to go on: a miss at worst, never a false deadlock.
     */
    private boolean carrierFree(Ctx ctx) {
        int taken = 0;
        Nodes.Node jvm = jvm(ctx);
        for (Ctx t : mounted) {
            if (jvm(t) != jvm) {
                continue; // Another process's.
            }
            if (pinned.contains(t) || ctx.blockedOn(t) == null) {
                taken++;
            }
        }
        return taken < carriers();
    }

    /**
     * A thread begins: a virtual one waits for a carrier. As the JDK's scheduler, a carrier is never taken from a thread
     * that is running: only a thread that parks, sleeps or blocks gives it up. A step of its own also if one is free: who
     * takes it first is what the search has to know of.
     */
    void began(Ctx ctx) {
        if (virtualThreads.contains(ctx.id())) {
            mount(ctx);
        }
    }

    private void mount(Ctx ctx) {
        ctx.await(
                Op.change("mount on one of the " + carriers(), carriersOf(ctx)),
                () -> carrierFree(ctx),
                Engine.NEVER);
        mounted.add(ctx);
    }

    /**
     * {@code ctx.await}, for a call that blocks: a virtual thread that isn't pinned gives up its carrier while it
     * waits, and goes on only once it has one again. {@code pins}: true, the wait pins it whatever it holds (on JDK
     * 21, a monitor's entry); false, it never does (JDK 21's {@code Object.wait} pins, but the scheduler makes up for
     * it with another carrier, which comes to the same); null, holding a monitor does, on JDK 21. With every carrier
     * pinned, the virtual threads waiting for one wait for ever: the deadlock the JDK 21 pinning gives.
     */
    boolean block(Ctx ctx, Op op, BooleanSupplier guard, long deadline, Boolean pins) {
        if (virtualThreads.isEmpty() || !mounted.contains(ctx) || guard.getAsBoolean()) {
            return woken(ctx, ctx.await(op, guard, deadline));
        }
        if (pins != null ? pins : machine.config.jvm().monitorsPin() && machine.monitors.holdsMonitor(ctx)) {
            pinned.add(ctx);
            try {
                return woken(ctx, ctx.await(op, guard, deadline));
            } finally {
                pinned.remove(ctx);
            }
        }
        mounted.remove(ctx);
        boolean held =
                ctx.await(op.changing(carriersOf(ctx)), () -> guard.getAsBoolean() && carrierFree(ctx), deadline);
        if (carrierFree(ctx)) {
            mounted.add(ctx); // Part of the step that ended the wait, which changes who has the carriers.
        } else {
            mount(ctx); // The deadline ended it.
        }
        return woken(ctx, held);
    }

    /** After a wait (a join, a park, a lock), what the thread loads is no older than its waking: a compiler barrier. */
    boolean woken(Ctx ctx, boolean held) {
        machine.compiler.loadBarrier(ctx);
        return held;
    }

    /** A thread the run has just started: noted if it is a virtual thread. */
    void made(Ctx child, Thread t) {
        if (isVirtual(t)) {
            virtualThreads.add(child.id());
        }
    }

    /** A thread whose process died: it holds no carrier any more. */
    void dismount(Ctx t) {
        mounted.remove(t);
    }

    /** A thread's last step: a virtual thread gives its carrier back. */
    void ended(Ctx c) {
        if (mounted.contains(c)) {
            c.step(Op.change("give back one of the", carriersOf(c)));
            mounted.remove(c);
        }
    }
}
