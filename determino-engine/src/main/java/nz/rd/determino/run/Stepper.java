package nz.rd.determino.run;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import nz.rd.determino.internal.engine.Body;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Engine;

/**
 * A run driven from outside, one stop at a time: each choice of the run is handed to the caller's thread, and the run waits
 * for the answer. The run goes on a thread of its own; between calls it is
 * waiting at a stop or has ended. Its departures are recorded as any oracle's are, so {@link Outcome#schedule}
 * replays a stepped run. Used from one thread at a time.
 *
 * <pre>{@code
 * Stepper run = scenario.start();   // parked at the first stop, or ended
 * run.runUntil(s -> s.offers("t.1"));
 * run.step("t.1");
 * Outcome o = run.finish();
 * }</pre>
 */
public final class Stepper implements AutoCloseable {
    /** Where the run waits for the caller: before a step, nothing it describes has happened yet. */
    public sealed interface Stop {
        Choice.Key key();

        /** Whether an agent of this name or id could be chosen here. */
        default boolean offers(String agent) {
            return false;
        }

        /** Which enabled agent steps. */
        record Next(Choice.Next choice) implements Stop {
            public Choice.Key key() {
                return choice.key();
            }

            public List<Choice.View> enabled() {
                return choice.enabled();
            }

            @Override
            public boolean offers(String agent) {
                return index(agent) >= 0;
            }

            int index(String agent) {
                for (int i = 0; i < choice.size(); i++) {
                    Choice.View v = choice.enabled().get(i);
                    if (v.name().equals(agent) || v.id().equals(agent)) {
                        return i;
                    }
                }
                return -1;
            }

            @Override
            public String toString() {
                return "next " + choice.enabled() + (choice.blocked().isEmpty() ? "" : ", blocked " + choice.blocked());
            }
        }

        /** How the step being taken turns out. */
        record Resolve(Choice.Resolve choice) implements Stop {
            public Choice.Key key() {
                return choice.key();
            }

            @Override
            public String toString() {
                return choice.agent() + ": " + choice.what() + " " + choice.options();
            }
        }

        /** A step taken without a choice (the only agent that can go, or one fairness forces): only with {@code everyStep}. */
        record Step(Choice.View agent, Choice.Key key) implements Stop {
            @Override
            public String toString() {
                return "step " + agent;
            }
        }
    }

    private static final Object ABORT = new Object();

    private final boolean everyStep;
    private final List<Schedule.Departure> departures = new ArrayList<>();
    private Thread runner;
    private volatile Thread caller;
    private volatile Thread waiter;
    private volatile Engine engine;
    private volatile Stop stop;
    private volatile Object answer;
    private volatile boolean ended;
    private volatile Outcome outcome;
    private volatile Throwable failure;

    /** @param everyStep stop before every step, not only at choices */
    private Stepper(boolean everyStep) {
        this.everyStep = everyStep;
    }

    /** Starts {@code body} under {@code config} with a new stepper as its oracle, and returns it at its first stop. */
    static Stepper start(Body body, Config config, boolean everyStep) {
        Stepper s = new Stepper(everyStep);
        return s.start(body, everyStep ? s.config(config).listeningFirst(s.driven) : s.config(config));
    }

    /** {@code config} with this stepper's {@link #driven} as its oracle. */
    private Config config(Config config) {
        return new Config(
                driven,
                config.fairness(),
                config.stepLimit(),
                config.listeners(),
                config.oldestFirst(),
                config.timeLimit(),
                config.busyTime(),
                config.spinWaits(),
                config.holding(),
                config.loops(),
                config.options(),
                config.edition());
    }

    /** Starts the run on a thread of its own and returns at its first stop. */
    private Stepper start(Body body, Config config) {
        caller = Thread.currentThread();
        runner = new Thread(
                () -> {
                    try {
                        outcome = Engine.run(
                                ctx -> {
                                    engine = Engine.of(ctx);
                                    body.run(ctx);
                                },
                                config);
                    } catch (Throwable t) {
                        failure = t;
                    } finally {
                        ended = true;
                        LockSupport.unpark(caller);
                    }
                },
                "determino-stepper");
        runner.setDaemon(true);
        runner.start();
        awaitStop();
        return this;
    }

    // ---- the caller's side ----

    /** Where the run waits now; null once it has ended. */
    public Stop pending() {
        return ended ? null : stop;
    }

    /** Takes the usual option (or goes on, at a step) and returns the next stop, or null at the end. */
    public Stop next() {
        return answer(0);
    }

    /** Chooses the enabled agent of this name or id at a {@link Stop.Next}. */
    public Stop step(String agent) {
        if (!(pendingOrEnded() instanceof Stop.Next n)) {
            throw new IllegalStateException("not at a choice of who steps: " + pending());
        }
        int i = n.index(agent);
        if (i < 0) {
            throw new IllegalArgumentException(agent + " can't step now; enabled: " + n.enabled());
        }
        return answer(i);
    }

    /** Takes option {@code i} of the choice here. */
    public Stop choose(int i) {
        Stop s = pendingOrEnded();
        int size = s instanceof Stop.Next n
                ? n.choice().size()
                : s instanceof Stop.Resolve r ? r.choice().size() : 1;
        if (i < 0 || i >= size) {
            throw new IllegalArgumentException("no option " + i + " at " + s);
        }
        return answer(i);
    }

    /** Takes the option of this text at a {@link Stop.Resolve}. */
    public Stop choose(String option) {
        if (!(pendingOrEnded() instanceof Stop.Resolve r)) {
            throw new IllegalStateException("not at an outcome choice: " + pending());
        }
        int i = r.choice().options().indexOf(option);
        if (i < 0) {
            throw new IllegalArgumentException(
                    "no option " + option + " in " + r.choice().options());
        }
        return answer(i);
    }

    /** Takes the usual options until a stop {@code where} holds for (returned, not answered), or the end (null). */
    public Stop runUntil(Predicate<Stop> where) {
        Stop s = pending();
        while (s != null && !where.test(s)) {
            s = next();
        }
        return s;
    }

    /** Takes the usual options to the end. */
    public Outcome finish() {
        while (pending() != null) {
            next();
        }
        return outcome();
    }

    /** Ends the run where it is, and every thread of it with it. */
    public Outcome abort() {
        if (!ended) {
            Engine e = engine;
            if (e != null) {
                e.spi().endFromOutside(Outcome.Kind.PRUNED, "aborted by the stepper");
            }
            answer(ABORT);
        }
        join();
        return outcome();
    }

    @Override
    public void close() {
        abort();
    }

    /** How the run ended; null while it goes. */
    public Outcome outcome() {
        if (failure != null) {
            throw new IllegalStateException("the run failed", failure);
        }
        return ended ? outcome : null;
    }

    /** The departures so far; once ended, the outcome's. */
    public Schedule schedule() {
        Outcome o = ended ? outcome : null;
        return o != null ? o.schedule() : new Schedule(departures);
    }

    /** What the run has printed so far. */
    public List<String> output() {
        Outcome o = ended ? outcome : null;
        if (o != null) {
            return o.output();
        }
        Engine e = engine;
        return e == null ? List.of() : e.outputSoFar();
    }

    /** The run's virtual time, in nanoseconds. */
    public long now() {
        Engine e = engine;
        return e == null ? 0 : e.spi().now();
    }

    /** Where the run waits now; if it has ended, an exception saying so and how. */
    private Stop pendingOrEnded() {
        Stop s = pending();
        if (s == null) {
            Outcome o = outcome();
            throw new IllegalStateException("the run has ended"
                    + (o == null ? "" : ", " + o.kind() + (o.detail() == null ? "" : ": " + o.detail()))
                    + "; there is nothing to choose");
        }
        return s;
    }

    private Stop answer(Object a) {
        if (ended) {
            return null;
        }
        stop = null;
        caller = Thread.currentThread();
        answer = a;
        LockSupport.unpark(waiter);
        if (a == ABORT) {
            return null;
        }
        awaitStop();
        return pending();
    }

    private void awaitStop() {
        while (stop == null && !ended) {
            LockSupport.park(this);
        }
        if (ended) {
            join();
            if (failure != null) {
                throw new IllegalStateException("the run failed", failure);
            }
        }
    }

    private void join() {
        try {
            runner.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- the run's side ----

    private final Driven driven = new Driven();

    /** What asks the caller at each choice, and, for {@link Stop.Step}s, before each step. */
    private final class Driven implements Oracle, Engine.Listener {
        @Override
        public int next(Choice.Next c) {
            int i = ask(new Stop.Next(c));
            if (i != 0) {
                departures.add(new Schedule.Departure(
                        c.key(),
                        c.enabled().get(i).id(),
                        c.enabled().get(i) + " goes before " + c.enabled().get(0)));
            }
            return i;
        }

        @Override
        public int resolve(Choice.Resolve c) {
            int i = ask(new Stop.Resolve(c));
            if (i != 0) {
                departures.add(new Schedule.Departure(
                        c.key(),
                        i,
                        c.agent() + ": " + c.what() + ": " + c.options().get(i) + " (usually: "
                                + c.options().get(0) + ")"));
            }
            return i;
        }

        private boolean chose;

        @Override
        public void onStep(Choice.View agent) {
            // Called after every step's agent is picked; a step that was a choice has had its stop already.
            if (!everyStep) {
                return;
            }
            if (chose) {
                chose = false;
                return;
            }
            ask(new Stop.Step(agent, new Choice.Key(agent.id(), -1, -1)));
        }

        private int ask(Stop s) {
            chose = s instanceof Stop.Next;
            Engine e = engine;
            Object blocker = e != null ? e : Stepper.this;
            if (e != null) {
                e.waitingForHost(true);
            }
            try {
                waiter = Thread.currentThread();
                answer = null;
                stop = s;
                LockSupport.unpark(caller);
                Object a;
                while ((a = answer) == null) {
                    LockSupport.park(blocker);
                }
                answer = null;
                if (a == ABORT) {
                    throw Engine.prune();
                }
                return (Integer) a;
            } finally {
                if (e != null) {
                    e.waitingForHost(false);
                }
            }
        }
    }
}
