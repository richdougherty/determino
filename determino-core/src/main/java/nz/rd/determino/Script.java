package nz.rd.determino;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.run.Choice;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Steering;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.internal.sandbox.Rt;

/**
 * One schedule, driven by hand: run this thread until it is about to do that, then that thread to its end...
 *
 * <pre>{@code
 * Script script = new Script()
 *     .runUntil("adder", Script.at("DefaultPromise.dispatchOrAddCallbacks").and(Script.about("AtomicReference.")))
 *     .runToEnd("completer")
 *     .runToEnd("adder");
 * scenario.run(script);
 * script.assertFinished();
 * }</pre>
 *
 * A condition is about the step a thread is <em>about to take</em>: its {@link Choice.View}, which says what it does, to
 * what, and where in the program. So a thread is stopped exactly before the step, with no stack to walk. A thread
 * that a later step of the script names is <em>held</em>: it isn't chosen while anything else can step. If nothing
 * else can, virtual time passes if it can, and otherwise a held thread runs and the log says so. A held thread that
 * could step also takes a step once the others have taken 20,000 without it, an ordinary run's bound; the log says
 * that too. So have it start late, or hold it from late on ({@link #startWhen}, {@link #holdFrom}).
 *
 * <p>Threads are named by their names in the program; a thread left unnamed (or with the JVM's own {@code Thread-N})
 * is named by its place: the main thread's first child is {@code t.0}, its second {@code t.1}, and {@code t.0}'s
 * first child {@code t.0.0}.
 *
 * <p>Besides who steps next, a step can turn out more than one way: which write a read sees, whether a weak
 * compare-and-set fails spuriously, where the compiler puts a store. These are <em>resolve</em> choices, and while
 * the steps last each takes its usual option unless {@link #choose} or {@link #sees} says otherwise. A thread's
 * stores under X86_64 reach memory soon after it makes them, unless {@link #holdStores} keeps them in its buffer;
 * {@link #drainStores} makes them reach it at once.
 *
 * <p>A script is an ordinary {@link Oracle} that also sees every step, including those taken without a choice. It
 * is used up as it runs, so make a new one for each run.
 */
public final class Script implements Oracle {
    /** What the engine is given: this script, with what it asks of the engine and sees besides an oracle's choices. */
    private final class Driving implements Oracle, Engine.Listener, Steering {
        @Override
        public int next(Choice.Next c) {
            return Script.this.next(c);
        }

        @Override
        public int resolve(Choice.Resolve c) {
            return Script.this.resolve(c);
        }

        @Override
        public int keptPatience() {
            return maxHeldSteps;
        }

        @Override
        public boolean keeps(String thread) {
            return startThread == null && Script.this.holds(thread);
        }

        @Override
        public void onStep(Choice.View agent) {
            Script.this.onStep(agent);
        }

        @Override
        public void onStep(Choice.View agent, java.util.function.Supplier<List<Choice.View>> blocked) {
            Script.this.onStep(agent, blocked);
        }
    }

    private final Driving driving = new Driving();

    /** {@code oracle} as the engine takes it. */
    static Oracle driving(Oracle oracle) {
        return oracle instanceof Script s ? s.driving : oracle;
    }

    Engine.Listener listener() {
        return driving;
    }

    private sealed interface Step {
        String thread();
    }

    private static final class RunUntil implements Step {
        final String thread;
        final Condition condition;
        final String description;
        int remaining;
        /** Whether its pending step has been counted already: arriving counts once however long it is held there. */
        boolean there;

        RunUntil(String thread, Condition condition, String description, int occurrence) {
            this.thread = thread;
            this.condition = condition;
            this.description = description;
            this.remaining = occurrence;
        }

        @Override
        public String thread() {
            return thread;
        }

        @Override
        public String toString() {
            return thread + " until " + description;
        }
    }

    private record RunToEnd(String thread, boolean untilEnded) implements Step {}

    private record DrainStores(String thread) implements Step {
        @Override
        public String toString() {
            return "drain " + thread + "'s stores";
        }
    }

    private record RunUntilBlocked(String thread, Condition condition) implements Step {
        @Override
        public String toString() {
            return thread + " until blocked " + condition;
        }
    }

    /** A resolve choice to make ({@link #choose}): the first the thread makes, in a step the condition holds for, that offers the option. */
    private record Choose(String thread, Condition step, String what, String option) {
        @Override
        public String toString() {
            return thread + (what == null ? " chooses " + option : " sees " + option) + " " + step;
        }
    }

    /** A condition on a thread at a point where it could step, with a description for the log. */
    public interface Condition extends Predicate<Choice.View> {
        default Condition and(Condition other) {
            Condition self = this;
            return new Condition() {
                @Override
                public boolean test(Choice.View v) {
                    return self.test(v) && other.test(v);
                }

                @Override
                public void stepped(Choice.View taken) {
                    self.stepped(taken);
                    other.stepped(taken);
                }

                @Override
                public String toString() {
                    return self + " and " + other;
                }
            };
        }

        /** Told of each step taken (after it is tested for that step), for a condition that remembers ({@link #calls}). */
        default void stepped(Choice.View taken) {}
    }

    private static Condition named(String description, Predicate<Choice.View> test) {
        return new Condition() {
            @Override
            public boolean test(Choice.View v) {
                return test.test(v);
            }

            @Override
            public String toString() {
                return description;
            }
        };
    }

    /** Anywhere: every step. */
    public static Condition anywhere() {
        return named("anywhere", v -> true);
    }

    /**
     * About to take a step that is at {@code "Class.method"} or {@code "Class.method:line"} (simple class name; a
     * nested class as {@code "Outer$Inner"} or {@code "Inner"}). A step's site is its own: a read made inside a call
     * from that line is at the called method's site, so {@code at("Receiver.next:173")} holds only for the line's own
     * steps (a field write after the call, say). To stop inside the call, use {@link #under} for both methods.
     */
    public static Condition at(String site) {
        return named("at " + site, v -> {
            String here = v.site();
            if (here == null) {
                return false;
            }
            if (here.equals(site) || here.startsWith(site + ":")) {
                return true;
            }
            String inner = innerName(here);
            return inner != null && (inner.equals(site) || inner.startsWith(site + ":"));
        });
    }

    /**
     * Whether a frame of {@code className}'s {@code methodName} is {@code method}, {@code "Class.method"}: the class's
     * simple name, and for a nested class either {@code "Outer$Inner"} or {@code "Inner"}.
     */
    static boolean names(String method, String className, String realName) {
        String simple = className.substring(className.lastIndexOf('.') + 1);
        String methodName = realName.equals("$determino$clinit") ? "<clinit>" : realName; // called by the run
        if (method.equals(simple + "." + methodName)) {
            return true;
        }
        int nested = simple.lastIndexOf('$');
        return nested >= 0 && method.equals(simple.substring(nested + 1) + "." + methodName);
    }

    /** {@code "Outer$Inner.method:line"} as {@code "Inner.method:line"}; null for a site with no nested class. */
    private static String innerName(String site) {
        int dot = site.indexOf('.');
        int nested = dot < 0 ? -1 : site.lastIndexOf('$', dot);
        return nested < 0 ? null : site.substring(nested + 1);
    }

    /**
     * About to do something whose name starts with this: {@code "AtomicReference.compareAndSet"}, {@code "write"},
     * {@code "lock"}. A field or element access made by a call ({@code Unsafe}, a VarHandle, an atomic) is named for
     * the call, {@code "Unsafe.putReference"} or {@code "VarHandle.setRelease"}, under every model; an instruction's is
     * {@code "read"} or {@code "write"} ({@code "store"} under X86_64). A prefix matches the longer names too:
     * {@code "Unsafe.putReference"} also matches {@code "Unsafe.putReferenceRelease"}.
     */
    public static Condition about(String what) {
        return named("about to " + what, v -> v.what().startsWith(what));
    }

    /**
     * About to use or change this target: a static field {@code "RacyCounter.count"}, or any instance's field by its
     * class and field, {@code "MpscArrayQueue.consumerIndex"}, whose target names the instance as well
     * ({@code "MpscArrayQueue@t.0#1.consumerIndex"}); or one instance's, by the target in full. An instance's class is
     * its own (simple name), not the one that declares the field: Guava's {@code allAsList} future's {@code futures}
     * is {@code "ListFuture.futures"}, not {@code "AggregateFuture.futures"}.
     */
    public static Condition on(String target) {
        return named(
                "on " + target,
                v -> AgentView.of(v).op().target() instanceof String t && (target.equals(t) || target.equals(withoutInstance(t))));
    }

    /** {@code "Class@thread#n.field"} as {@code "Class.field"}: the instance's name ({@code @thread#n}) left out. */
    static String withoutInstance(String target) {
        return INSTANCE.matcher(target).replaceFirst("");
    }

    /** An object's name after its class: {@code @}, the id of the thread that named it, {@code #} and a number. */
    private static final java.util.regex.Pattern INSTANCE = java.util.regex.Pattern.compile("@[^@#]*#\\d+");

    /**
     * The innermost frame of the program's own code (not the JDK's, inside the sandbox or not, nor determino's) is
     * {@code "Class.method"} (named as for {@link #at}): the thread is in that method, or in JDK code it called from there. For a step inside
     * a JDK class brought into the sandbox ({@link Sandbox#treat}), whose own site says only where in the JDK it
     * is. Walks the thread's stack, so put a cheaper condition first in an {@code and} where there is one.
     */
    public static Condition in(String method) {
        return named("in " + method, v -> {
            boolean below = false; // Below the hook the thread is in: above it are the sandbox's own frames.
            for (StackTraceElement e : v.stack()) {
                String c = e.getClassName();
                if (Rt.isHook(c)) {
                    below = true;
                    continue;
                }
                if (!below
                        || c.startsWith("java.")
                        || c.startsWith("jdk.")
                        || c.startsWith("sun.")
                        || c.startsWith("determino.")
                        || c.startsWith("nz.rd.determino.")
                        || e.getMethodName().startsWith("$determino$")
                                && !e.getMethodName().equals("$determino$clinit")) {
                    continue;
                }
                return names(method, c, e.getMethodName());
            }
            return false;
        });
    }

    /**
     * The thread is in a call of {@code "Class.method"} (as {@link #under}) that it had not stepped in before: its
     * first step in each call. So {@code runUntil("t", calls("Queue.offer"), 2)} stops at t's first step in its
     * second offer, where {@code runUntil("t", under("Queue.offer"), 2)} stops at its second step in any offer. A call
     * is told from the one before by where it was called from (the frames outside it), or by a step outside the
     * method in between: calls made one after another from one line, in a loop, with no step between them, count
     * as one. Walks the thread's stack at every step it takes.
     */
    public static Condition calls(String method) {
        java.util.Map<String, List<String>> last = new java.util.HashMap<>();
        return new Condition() {
            @Override
            public boolean test(Choice.View v) {
                List<String> call = callOf(method, v);
                return call != null && !call.equals(last.get(v.name()));
            }

            @Override
            public void stepped(Choice.View taken) {
                last.put(taken.name(), callOf(method, taken));
            }

            @Override
            public String toString() {
                return "calls " + method;
            }
        };
    }

    /**
     * A stack without the frames on top of the hook the thread is in: how determino holds the real thread, at times in
     * the JDK's {@code LockSupport.park}, where the program isn't waiting.
     */
    private static StackTraceElement[] below(StackTraceElement[] stack) {
        int hook = 0;
        while (hook < stack.length && !Rt.isHook(stack[hook].getClassName())) {
            hook++;
        }
        int from = hook;
        if (hook == stack.length) {
            // In no hook, before its first step say: what is on top is the JDK's and determino's.
            from = 0;
            while (from < stack.length
                    && (stack[from].getModuleName() != null
                            || stack[from].getClassName().startsWith("nz.rd.determino."))) {
                from++;
            }
        }
        return java.util.Arrays.copyOfRange(stack, from, stack.length);
    }

    /** Where the thread's outermost call of {@code method} was made from (the frames outside it), or null if it is in none. */
    private static List<String> callOf(String method, Choice.View v) {
        StackTraceElement[] stack = below(v.stack());
        for (int i = stack.length - 1; i >= 0; i--) {
            String c = stack[i].getClassName();
            if (names(method, c, stack[i].getMethodName())) {
                List<String> from = new ArrayList<>();
                for (int j = i + 1; j < stack.length; j++) {
                    from.add(stack[j].toString());
                }
                return from;
            }
        }
        return null;
    }

    /**
     * Some frame of the thread's stack, at any depth, is {@code "Class.method"} (named as for {@link #at}), the JDK's
     * included: {@code under("LinkedBlockingQueue.take")} holds for a thread anywhere inside a take. A frame is named
     * for the class that declares the method, not the object's: {@code getInt} on an Agrona {@code UnsafeBuffer} is
     * {@code "AbstractMutableDirectBuffer.getInt"}. With {@link #runUntilBlocked}, where a thread waits. Walks the thread's stack, so put a cheaper condition first in an
     * {@code and} where there is one.
     */
    public static Condition under(String method) {
        return named("under " + method, v -> {
            for (StackTraceElement e : below(v.stack())) {
                String c = e.getClassName();
                if (names(method, c, e.getMethodName())) {
                    return true;
                }
            }
            return false;
        });
    }

    private final Deque<Step> steps = new ArrayDeque<>();
    /** Why the run wasn't the one meant, found as it ran ({@link #runUntilBlocked}'s thread ended); null if nothing. */
    private String failed;

    private final Set<String> seen = new HashSet<>();
    private final Set<String> ended = new HashSet<>();
    private final List<String> log = new ArrayList<>();
    private Oracle afterwards = Oracle.usual();
    private Oracle before = Oracle.usual();
    /** Until this thread is where the condition holds, no step runs and nothing is held ({@link #startWhen}). */
    private String startThread;

    private Condition startCondition;
    /** Threads held for their later steps only from where a condition holds, and those that have got there. */
    private final java.util.Map<String, Condition> holdFrom = new java.util.HashMap<>();

    private final Set<String> arrived = new HashSet<>();
    /** The resolve choices still to make, in the order given. */
    private final List<Choose> choices = new ArrayList<>();
    /** The step each agent is taking (or took last), by name: what its resolve choices are about. */
    private final java.util.Map<String, Choice.View> stepping = new java.util.HashMap<>();
    /** The threads whose stores stay in their buffers while the steps last ({@link #holdStores}). */
    private final Set<String> holdingStores = new HashSet<>();
    /** Thread ids by name: a buffer is named for its thread's id. */
    private final java.util.Map<String, String> ids = new java.util.HashMap<>();
    /** The run's virtual clock, given by {@link Scenario#run(Script)}; null when run some other way (no time limits then). */
    private java.util.function.LongSupplier clock;

    private long maxHeldNanos = Long.MAX_VALUE;
    /** Virtual time passed while every thread that could run was held; -1 once the limit is reached. */
    private long heldNanos;
    /** When time last began to pass while held, until the next choice counts it; else -1. */
    private long heldFrom = -1;

    private long maxStepNanos = java.time.Duration.ofMinutes(10).toNanos();
    /** Virtual time at the current step's first choice, or -1 before it. */
    private long stepStarted = -1;

    /**
     * Has {@code thread} take {@code option} at the first resolve choice it makes, in a step the condition holds for,
     * that offers an option of that name: {@code choose("t2", about("VarHandle.weakCompareAndSet"), "fails
     * spuriously")}. Not a step: it applies from the start (or {@link #startWhen}), whichever step is under way,
     * and after the steps too; {@link #assertFinished} fails if it never applied. Given twice, the second applies
     * at the next such choice after the first. A choice's options are named as the run's schedule shows them
     * ("succeeds", "fails spuriously"; a read's options are the values it may see).
     */
    public Script choose(String thread, Condition step, String option) {
        choices.add(new Choose(thread, step, null, option));
        return this;
    }

    /**
     * Has {@code thread}'s first read, in a step the condition holds for, that may see {@code value} see it: as
     * {@link #choose}, for a read's choice of which write it sees ({@code "read of ..."}). The value as text:
     * {@code sees("T1", on("Shared.y"), "0")}. Only where the memory model lets a read see an older write (not
     * under X86_64, where a store waits in a buffer instead: {@link #holdStores}).
     */
    public Script sees(String thread, Condition step, String value) {
        choices.add(new Choose(thread, step, "read of ", value));
        return this;
    }

    /**
     * Keeps {@code thread}'s stores in its store buffer (under X86_64) while the steps last: they reach memory only
     * when the thread itself drains them (a volatile store, a locked instruction, a monitor, its end), or once the
     * steps are done. Otherwise a buffered store reaches memory within a few steps, however the script holds its
     * thread. Under other models there are no buffers, and this does nothing. The hold is no departure, but the
     * run's schedule records it, a {@code hold} line for each stretch the buffer was held over, and a replay of the
     * schedule alone holds the buffer over the same stretches.
     */
    public Script holdStores(String thread) {
        if (steps.stream()
                .anyMatch(st -> st instanceof DrainStores d && d.thread().equals(thread))) {
            throw new IllegalArgumentException("holdStores(" + thread + "): a step drains its stores (drainStores)");
        }
        holdingStores.add(thread);
        return this;
    }

    /**
     * Lets {@code thread}'s buffered stores reach memory now, oldest first, while the thread stays where it is: for a
     * run where another thread must see a store before the first goes on. Under X86_64 a store otherwise reaches
     * memory when fairness gets to its buffer, and a thread that reads it within a few steps sees the old value.
     * Under the other models a store is in memory once made, and this does nothing. Not with {@link #holdStores},
     * which keeps the thread's stores until the steps are done.
     */
    public Script drainStores(String thread) {
        if (holdingStores.contains(thread)) {
            throw new IllegalArgumentException("drainStores(" + thread + "): its stores are held (holdStores)");
        }
        steps.add(new DrainStores(thread));
        return this;
    }

    /** Runs {@code thread} until it is about to take a step the condition holds for. */
    public Script runUntil(String thread, Condition condition) {
        return runUntil(thread, condition, 1);
    }

    /** The {@code occurrence}th time, counting from this step, that the thread is about to take a step the condition holds for. */
    public Script runUntil(String thread, Condition condition, int occurrence) {
        if (occurrence < 1) {
            throw new IllegalArgumentException("runUntil: occurrence " + occurrence + " (the first is 1)");
        }
        steps.add(new RunUntil(thread, condition, condition.toString(), occurrence));
        return this;
    }

    /** Until the thread ends or blocks; the log says which. */
    public Script runToEnd(String thread) {
        steps.add(new RunToEnd(thread, false));
        return this;
    }

    /** Until the thread has ended; while it is blocked the threads no later step names run. */
    public Script runUntilEnded(String thread) {
        steps.add(new RunToEnd(thread, true));
        return this;
    }

    /** Until the thread is blocked (parked, waiting for a lock, a join, a sleep...); {@link #assertFinished} fails if it ends first. */
    public Script runUntilBlocked(String thread) {
        return runUntilBlocked(thread, anywhere());
    }

    /**
     * Until the thread is blocked where the condition holds for the step it waits to take: {@code runUntilBlocked("t",
     * Script.under("LinkedBlockingQueue.take"))}. While it is blocked elsewhere the threads no later step names run.
     * {@link #assertFinished} fails if it ends first.
     */
    public Script runUntilBlocked(String thread, Condition condition) {
        steps.add(new RunUntilBlocked(thread, condition));
        return this;
    }

    /**
     * Begin the steps only once {@code thread} is about to take a step the condition holds for. Until then no thread
     * is held and no step runs: everything goes as usual, or as {@link #before}'s oracle decides. For a program that
     * has to start up first (a pool's workers, an actor system's dispatchers): holding a thread a later step names
     * from the very start can stall that start-up.
     */
    public Script startWhen(String thread, Condition condition) {
        startThread = thread;
        startCondition = condition;
        return this;
    }

    /**
     * Hold {@code thread} for the later steps that name it only from where {@code condition} holds: until it gets
     * there it runs freely, like a thread no step names. By default a thread a later step names is held from the start.
     */
    public Script holdFrom(String thread, Condition condition) {
        holdFrom.put(thread, condition);
        return this;
    }

    /**
     * Let time pass while every thread that could run is held for at most about {@code limit} of virtual time in all
     * (by default, no limit); once it has, a held thread runs instead, as when no time can pass, and the log says so.
     * Stops a run spinning through virtual time when holding a thread blocks what the script waits for.
     * {@code Duration.ZERO}: a held thread runs at once, for when a held thread starts (or unblocks) the one a step
     * waits for. Counted in whole ticks of the clock, so the limit may be passed by the last one.
     */
    public Script maxHeldTime(java.time.Duration limit) {
        maxHeldNanos = limit.toNanos();
        return this;
    }

    private int maxHeldSteps;

    /**
     * Let the other threads take up to {@code steps} steps in a row while a thread is held, before it runs all the same
     * (20,000 by default, which is also the least). The log says so when it does. Ask for more if a program does much
     * while a thread is held: a server that starts, say. A thread that spins until the held one goes on takes them all.
     */
    public Script maxHeldSteps(int steps) {
        if (steps < Engine.Fairness.DEFAULT.threadPatience()) {
            throw new IllegalArgumentException(
                    "maxHeldSteps " + steps + " is less than " + Engine.Fairness.DEFAULT.threadPatience());
        }
        maxHeldSteps = steps;
        return this;
    }

    /**
     * End the run {@code DIVERGED} when one step waits longer than {@code limit} of virtual time (10 minutes by
     * default) for its thread to get there (already past the condition, ended, or blocked by a held thread), naming
     * the step. Without it, such a run lasts until the time limit whenever another thread keeps time moving.
     */
    public Script maxStepTime(java.time.Duration limit) {
        maxStepNanos = limit.toNanos();
        return this;
    }

    private boolean used;

    /** Gives the script the run's clock: {@link #maxHeldTime} and {@link #maxStepTime} need it. */
    void clock(java.util.function.LongSupplier now) {
        clock = now;
    }

    /** Marks the script as driving a run: its steps are used up as it runs, so a second run would drive nothing. */
    void claim() {
        if (used) {
            throw new IllegalStateException("a Script drives one run: build a new one for the next");
        }
        used = true;
    }

    /** Who decides before {@link #startWhen}'s start (by default, the usual). */
    public Script before(Oracle oracle) {
        this.before = oracle;
        return this;
    }

    /** Whether the steps have begun; and, at a choice, notes who has got to where they are held from. */
    private boolean started(Choice.Next c) {
        for (Choice.View v : c.enabled()) {
            arrive(v);
        }
        return startThread == null;
    }

    private void arrive(Choice.View v) {
        if (startThread != null && v.name().equals(startThread) && startCondition.test(v)) {
            log.add("started: " + startThread + " reached " + startCondition);
            startThread = null;
        }
        Condition from = holdFrom.get(v.name());
        if (from != null && !arrived.contains(v.name()) && from.test(v)) {
            arrived.add(v.name());
        }
    }

    /** Who decides once the steps are done (by default, the usual). */
    public Script afterwards(Oracle oracle) {
        this.afterwards = oracle;
        return this;
    }

    @Override
    public int next(Choice.Next c) {
        asked = true;
        if (!started(c)) {
            return before.next(c);
        }
        if (heldFrom >= 0) {
            heldNanos += clock.getAsLong() - heldFrom;
            heldFrom = -1;
        }
        while (!steps.isEmpty()) {
            Step step = steps.peek();
            checkStepTime(step);
            int i = indexOf(c, step.thread());
            if (i >= 0) {
                seen.add(step.thread());
            }
            if (step instanceof RunUntil u) {
                if (i >= 0 && u.condition.test(c.enabled().get(i)) && !u.there) {
                    u.there = true;
                    if (--u.remaining == 0) {
                        log.add(u.thread + " is " + u.description + ": "
                                + c.enabled().get(i).step());
                        pop();
                        continue;
                    }
                }
                return i >= 0 ? i : others(c);
            }
            if (step instanceof DrainStores d) {
                String id = ids.get(d.thread());
                for (int b = 0; id != null && b < c.size(); b++) {
                    if (c.enabled().get(b).id().equals(BUFFER + id)) {
                        return b;
                    }
                }
                log.add(d.thread() + "'s stores are in memory");
                pop();
                continue;
            }
            if (step instanceof RunUntilBlocked b) {
                if (i >= 0) {
                    return i;
                }
                if (blockedThere(b, c.blocked()) || endedUnblocked(b)) {
                    continue;
                }
                return others(c);
            }
            RunToEnd e = (RunToEnd) step;
            if (i >= 0) {
                return i;
            }
            if (ended.contains(e.thread()) || (seen.contains(e.thread()) && !e.untilEnded())) {
                log.add(e.thread()
                        + (ended.contains(e.thread()) ? " ran to the end" : " ran until it blocked, not to the end"));
                pop();
                continue;
            }
            return others(c);
        }
        return afterwards.next(c);
    }

    @Override
    public int resolve(Choice.Resolve c) {
        if (startThread != null) {
            return before.resolve(c);
        }
        int chosen = chosen(c);
        if (chosen >= 0) {
            return chosen;
        }
        return steps.isEmpty() ? afterwards.resolve(c) : 0;
    }

    /** The option a {@link #choose} still to make picks at {@code c}, which it is then used up by; else -1. */
    private int chosen(Choice.Resolve c) {
        Choice.View step = stepping.get(c.agent());
        for (int k = 0; k < choices.size(); k++) {
            Choose ch = choices.get(k);
            int i = c.options().indexOf(ch.option());
            if (i >= 0
                    && ch.thread().equals(c.agent())
                    && (ch.what() == null || c.what().startsWith(ch.what()))
                    && step != null
                    && ch.step().test(step)) {
                choices.remove(k);
                log.add(ch.thread() + (ch.what() == null ? " chose " : " saw ") + ch.option() + ": " + c.what() + " "
                        + c.options() + ", at " + step.step());
                return i;
            }
        }
        return -1;
    }

    /**
     * Why a thread's store buffer may not let a store reach memory now ({@link #holdStores}), else what
     * {@code other} says (the run's own hold, if it has one): the hold {@link Scenario#run(Script)} runs under.
     */
    Engine.Hold holding(Engine.Hold other) {
        if (holdingStores.isEmpty()) {
            return other;
        }
        return new Engine.Hold() {
            @Override
            public String held(String agent, nz.rd.determino.internal.engine.Op op) {
                if (agent.startsWith(BUFFER) && startThread == null && !steps.isEmpty()) {
                    for (String t : holdingStores) {
                        if (agent.equals(BUFFER + ids.get(t))) {
                            return "the script holds " + t + "'s stores";
                        }
                    }
                }
                return other == null ? null : other.held(agent, op);
            }

            @Override
            public nz.rd.determino.internal.engine.Op declares(String thread, nz.rd.determino.internal.engine.Op op) {
                return other == null ? op : other.declares(thread, op);
            }
        };
    }

    /** What a thread's store buffer is called, before the thread's id. */
    private static final String BUFFER = "buffer of ";

    private void onStep(Choice.View agent) {
        stepped(agent);
        for (Step st : steps) {
            if (st instanceof RunUntil u && u.thread.equals(agent.name())) {
                u.condition.stepped(
                        agent); // After the step has been tested: what the condition remembers is the step before.
            }
        }
        for (Choose ch : choices) {
            if (ch.thread().equals(agent.name())) {
                ch.step().stepped(agent);
            }
        }
    }

    /** Whether the step being taken was the script's to choose: not if it was the only one, or overdue. */
    private boolean asked;

    /** Says so when a thread that the script holds takes a step that the script wasn't asked about. */
    private void noteUnasked(Choice.View agent) {
        if (!asked && startThread == null && agent.isThread() && holds(agent.name())) {
            note("held thread " + agent.name()
                    + " took a step (the others had taken too many without it: maxHeldSteps; or none could): "
                    + agent.step());
        }
        asked = false;
    }

    /** Whether a later step of the script than the one it is at keeps {@code thread} waiting. */
    private boolean holds(String thread) {
        boolean later = false;
        boolean first = true;
        for (Step s : steps) {
            if (s.thread().equals(thread)) {
                if (first) {
                    return false;
                }
                later = true;
            }
            first = false;
        }
        return later && (!holdFrom.containsKey(thread) || arrived.contains(thread));
    }

    private void stepped(Choice.View agent) {
        noteUnasked(agent);
        stepping.put(agent.name(), agent);
        if (agent.isThread()) {
            ids.put(agent.name(), agent.id());
        }
        if (agent.what().equals("end")) {
            ended.add(agent.name());
        }
        seen.add(agent.name());
        arrive(agent); // Seen getting there even while it runs alone.
        if (startThread != null) {
            return;
        }
        if (!steps.isEmpty()) {
            checkStepTime(steps.peek()); // Time may pass with no choice: one thread and the clock, taking turns.
        }
        if (steps.peek() instanceof RunUntil u && u.thread.equals(agent.name())) {
            if (!u.there && u.condition.test(agent)) {
                // It took the step without being offered as a choice: nothing else could run, so there was nobody to
                // run instead.
                if (--u.remaining == 0) {
                    log.add(u.thread + " passed " + u.description + " while nothing else could run: " + agent.step());
                    pop();
                    return;
                }
            }
            u.there = false;
        }
        // Its end may leave one thread, and so no choice at which to see that the step is over: the next step starts
        // now.
        while (steps.peek() instanceof RunToEnd e && ended.contains(e.thread())) {
            log.add(e.thread() + " ran to the end");
            pop();
        }
    }

    /**
     * Sees every step, and with it who can't step: a thread that a "to its end" step is running may block and be let
     * go on again with no choice in between (the others running alone), and the step is over when it blocks.
     */
    private void onStep(Choice.View agent, java.util.function.Supplier<List<Choice.View>> blocked) {
        onStep(agent);
        if (startThread == null && steps.peek() instanceof RunUntilBlocked b) {
            if (agent.name().equals(b.thread())) {
                endedUnblocked(b);
            } else {
                blockedThere(b, blocked.get());
            }
            return;
        }
        if (startThread == null
                && steps.peek() instanceof RunToEnd e
                && !e.untilEnded()
                && seen.contains(e.thread())
                && !ended.contains(e.thread())
                && !agent.name().equals(e.thread())) {
            for (Choice.View b : blocked.get()) {
                if (b.name().equals(e.thread())) {
                    log.add(e.thread() + " ran until it blocked, not to the end");
                    pop();
                    return;
                }
            }
        }
    }

    /** Whether the step's thread is among {@code blocked}, where its condition holds: then the step is over. */
    private boolean blockedThere(RunUntilBlocked b, List<Choice.View> blocked) {
        for (Choice.View v : blocked) {
            if (v.name().equals(b.thread()) && b.condition().test(v)) {
                log.add(b.thread() + " is blocked " + b.condition() + ": " + v.step());
                pop();
                return true;
            }
        }
        return false;
    }

    /** Whether the step's thread has ended without blocking there: the step is over, and the run not the one meant. */
    private boolean endedUnblocked(RunUntilBlocked b) {
        if (!ended.contains(b.thread())) {
            return false;
        }
        String why = b.thread() + " ended without blocking " + b.condition();
        log.add(why);
        if (failed == null) {
            failed = why;
        }
        pop();
        return true;
    }

    private void pop() {
        steps.pop();
        stepStarted = -1;
    }

    private void checkStepTime(Step step) {
        if (clock == null) {
            return;
        }
        long now = clock.getAsLong();
        if (stepStarted < 0) {
            stepStarted = now;
        } else if (now - stepStarted > maxStepNanos) {
            throw new Engine.Diverged("script stuck at step \"" + step + "\" for " + (now - stepStarted) / 1_000_000
                    + " ms of virtual time (limit: maxStepTime); "
                    + (seen.contains(step.thread())
                            ? step.thread() + " ran, but has not got there (already past it, ended, or blocked?)"
                            : step.thread() + " has never been runnable")
                    + "; reached " + log);
        }
    }

    /** Whether time may pass now that every thread that could run is held: logs it the first time it may not. */
    private boolean heldTimeLeft() {
        if (heldNanos < 0) {
            return false;
        }
        if (clock != null && heldNanos >= maxHeldNanos) {
            Step step = steps.peek();
            log.add("stopped holding: held time limit reached after " + heldNanos / 1_000_000 + " ms"
                    + (step == null ? "" : " waiting for step \"" + step + "\"")
                    + (step instanceof RunUntil u && u.description.contains("at ")
                            ? " (a line with no scheduling point, e.g. no"
                                    + " shared field access, lock or call into instrumented code, is never where a thread is about to"
                                    + " step: pick a nearby line that has one, or use in)"
                            : ""));
            heldNanos = -1;
            return false;
        }
        return true;
    }

    private static int indexOf(Choice.Next c, String thread) {
        for (int i = 0; i < c.size(); i++) {
            if (c.enabled().get(i).name().equals(thread)) {
                return i;
            }
        }
        return -1;
    }

    /** Something no step still has plans for: the usual one of those. If everything is held, a held thread, and the log says so. */
    private int others(Choice.Next c) {
        Set<String> held = new HashSet<>();
        for (Step s : steps) {
            if (!holdFrom.containsKey(s.thread()) || arrived.contains(s.thread())) {
                held.add(s.thread()); // Held from the start, or from where it has now got to.
            }
        }
        int lazy = -1;
        for (int i = 0; i < c.size(); i++) {
            if (!held.contains(c.enabled().get(i).name())) {
                if (AgentView.of(c.enabled().get(i)).rank() == Engine.Rank.LAZY) {
                    lazy = i; // Time: the threads first, if held time is up.
                    break;
                }
                return i;
            }
        }
        boolean heldThread = c.enabled().stream().anyMatch(v -> v.isThread());
        if (lazy >= 0 && (!heldThread || heldTimeLeft())) {
            if (heldThread) {
                note("time passed while every thread that could run was held");
                heldFrom = clock == null ? -1 : clock.getAsLong();
            }
            return lazy;
        }
        // Everything is held: the held thread the script needs last (it can go on furthest without getting ahead of
        // a step), rather than the one it has just stopped.
        List<String> order = new ArrayList<>();
        for (Step st : steps) {
            order.remove(st.thread());
            order.add(st.thread());
        }
        int pick = 0;
        int rank = -1;
        for (int i = 0; i < c.size(); i++) {
            Choice.View v = c.enabled().get(i);
            int r = order.indexOf(v.name());
            if (v.isThread() && r > rank) {
                pick = i;
                rank = r;
            }
        }
        note("had to run held thread " + c.enabled().get(pick).name());
        return pick;
    }

    private void note(String what) {
        if (log.isEmpty() || !log.get(log.size() - 1).startsWith(what)) {
            log.add(what);
        }
    }

    /** What happened, step by step: where each thread stopped, and anything the script had to decide for itself. */
    public List<String> log() {
        return List.copyOf(log);
    }

    /** How its run ended, if badly; else empty. */
    private String badEnd = "";

    /** The run it drove has ended so. */
    void ranAs(nz.rd.determino.run.Outcome outcome) {
        badEnd = outcome.clean() ? "" : "; the run ended " + outcome.label();
    }

    /**
     * Fails unless every step happened: otherwise the run wasn't the one meant. If the run also ended badly (an
     * exception, something determino doesn't support), which may be why, the message says so.
     */
    public void assertFinished() {
        if (failed != null) {
            throw new AssertionError("script did not finish: " + failed + "; reached " + log + badEnd);
        }
        while (steps.peekLast() instanceof RunToEnd e && (e.untilEnded() ? ended : seen).contains(e.thread())) {
            steps.pollLast(); // Once a thread is the only one that can run, its end is nobody's choice.
        }
        if (!steps.isEmpty()) {
            throw new AssertionError("script did not finish; reached " + log + ", stuck at " + steps.peek() + badEnd);
        }
        if (!choices.isEmpty()) {
            throw new AssertionError("script did not finish: never made " + choices + "; reached " + log + badEnd);
        }
    }
}
