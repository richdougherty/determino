package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Thrown;

/**
 * The engine as the layer above sees it from inside a run ({@link Engine.Spi}), and what that layer has left with it:
 * its services, how it tells its frames from the program's, the exceptions that killed threads, the checks that can
 * discard the run, and what to do once the run is over. One per run.
 */
final class RunSpi implements Engine.Spi {
    private final Engine engine;
    private final Map<Class<?>, Object> services = new HashMap<>();
    /** How frames are told apart ({@link Engine.Spi#frames}): read by the host too. */
    volatile Engine.Frames frames = Engine.Frames.ENGINE;
    /** Guarded by the engine: the run's end copies it. */
    private final List<Thrown> uncaught = new ArrayList<>();
    /** See {@link #discardIf}. */
    private BooleanSupplier discard;
    /** What the layer above runs once the run is over ({@link #whenOver}); guarded by the engine. */
    private final List<Consumer<Boolean>> overActions = new ArrayList<>();

    RunSpi(Engine engine) {
        this.engine = engine;
    }

    @Override
    public <T> void attach(Class<T> type, T service) {
        services.put(type, type.cast(service));
    }

    @Override
    public <T> T service(Class<T> type) {
        return type.cast(services.get(type));
    }

    @Override
    public void frames(Engine.Frames f) {
        frames = f;
    }

    @Override
    public void add(Engine.Internal agent) {
        engine.order.add(agent);
    }

    @Override
    public long now() {
        return engine.now;
    }

    @Override
    public long choices() {
        return engine.choices;
    }

    @Override
    public long steps() {
        return engine.steps;
    }

    @Override
    public void busy() {
        engine.watchdog.busy();
    }

    @Override
    public void unseen(Op touches) {
        for (Engine.Listener l : engine.config.listeners()) {
            l.unseen(touches);
        }
    }

    @Override
    public boolean asksUses() {
        for (Engine.Listener l : engine.config.listeners()) {
            if (l instanceof SearchRun search && search.asksUses()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void uses(Op touches) {
        for (Engine.Listener l : engine.config.listeners()) {
            if (l instanceof SearchRun search) {
                search.uses(touches);
            }
        }
    }

    @Override
    public void sharesUnseen() {
        for (Engine.Listener l : engine.config.listeners()) {
            if (l instanceof SearchRun search) {
                search.sharesUnseen();
            }
        }
    }

    @Override
    public boolean over() {
        return engine.aborted;
    }

    @Override
    public void caught(Throwable e) {
        if (e instanceof Engine.Abort over) {
            over.throwOn();
        }
    }

    @Override
    public void kill(Ctx thread) {
        ProgramThread t = (ProgramThread) thread;
        engine.ended(t); // Its carrier, if it has one, stays where it waits for the baton until the run ends.
        if (t == Engine.current()) {
            // Killing itself (its process exits, its node crashes): it hands the baton on, as an ending thread does,
            // and its carrier waits there, running nothing more, until the run is over and it unwinds. (Unwinding
            // at once would run the guest's handlers and finally blocks beside the thread that has the baton.)
            engine.dispatch(t);
            while (!engine.aborted) {
                LockSupport.park(engine); // The run's end unparks every carrier.
            }
            throw new Engine.Abort();
        }
    }

    @Override
    public void fail(Outcome.Kind kind, String detail) {
        engine.finish(kind, detail);
    }

    @Override
    public void exit(int status) {
        engine.finish(Outcome.Kind.EXITED, "status " + status, java.util.OptionalInt.of(status));
    }

    @Override
    public void endFromOutside(Outcome.Kind kind, String detail) {
        engine.end(kind, detail);
    }

    @Override
    public void outputPending(Supplier<List<String>> lines) {
        outputPending = lines;
    }

    private Supplier<List<String>> outputPending = List::of;

    List<String> outputPending() {
        return outputPending.get();
    }

    @Override
    public void discardIf(BooleanSupplier notARun) {
        BooleanSupplier before = discard;
        discard = before == null ? notARun : () -> before.getAsBoolean() || notARun.getAsBoolean();
    }

    /** Whether a check given to {@link #discardIf} says the run is not a run of the program. */
    boolean discards() {
        return discard != null && discard.getAsBoolean();
    }

    @Override
    public void uncaught(String thread, Throwable t) {
        if (engine.aborted) {
            return; // A thread unwinding from the run's end: nothing it throws now is the program's.
        }
        Thrown copy = ThrownCopy.of(t, thread, frames);
        synchronized (engine) {
            uncaught.add(copy);
        }
    }

    /** The copies {@link #uncaught} has made so far. The caller holds the engine's lock. */
    List<Thrown> uncaught() {
        return List.copyOf(uncaught);
    }

    @Override
    public void whenOver(Consumer<Boolean> action) {
        synchronized (engine) {
            overActions.add(action);
        }
    }

    /** Runs what {@link #whenOver} was given, told whether the run is {@code clean}. */
    void over(boolean clean) {
        List<Consumer<Boolean>> actions;
        synchronized (engine) {
            actions = new ArrayList<>(overActions);
            overActions.clear();
        }
        for (Consumer<Boolean> a : actions) {
            a.accept(clean);
        }
    }
}
