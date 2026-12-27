package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** A thread of a machine. It is a name for one, and each question is about how that thread is now. */
public final class EmulatedThread {
    /** After so many steps alone a thread isn't thought to come to where it is to stop. */
    private static final long MOST = 10_000_000;

    private final World world;
    private final String number;

    EmulatedThread(World world, String number) {
        this.world = world;
        this.number = number;
    }

    /** {@code machine/process/thread}, which is also its step. */
    public String number() {
        return number;
    }

    public EmulatedProcess process() {
        return EmulatedProcess.of(world, number.substring(0, number.lastIndexOf('/')));
    }

    public Machine machine() {
        return new Machine(world, Integer.parseInt(number.substring(0, number.indexOf('/'))));
    }

    /** Of the virtual thread, if it carries one. */
    public Optional<String> name() {
        return world.ask("name", number).stream().findFirst();
    }

    public boolean isGone() {
        return world.truth("gone", number);
    }

    /** It could do its next step now. No: it waits, or is gone. */
    public boolean canGo() {
        return world.truth("can go", number);
    }

    /** The step that it is about to do. */
    public String stands() {
        return world.describe(number).substring(number.length() + 1);
    }

    /** The calls that it is in, the innermost first. */
    public List<Call> calls() {
        return Call.all(process(), world.ask("calls", number));
    }

    /** Whether one of its calls is of this method, {@code Main.run} for example. */
    public boolean isIn(String method) {
        return world.truth("in", number, method);
    }

    public boolean isAt(Point point) {
        Object[] words = new Object[point.words().size() + 1];
        words[0] = number;
        for (int i = 1; i < words.length; i++) {
            words[i] = point.words().get(i - 1);
        }
        return world.truth("at", words);
    }

    public EmulatedThread step() {
        world.step(number);
        return this;
    }

    /**
     * Alone until it stands at one of these; it may stand there already. Other threads don't go on, so what it waits for must
     * have been done. Its stores reach memory only when it can't go on without.
     */
    public EmulatedThread until(Point... points) {
        Ended ended = world.run().only(this).until(points).most(MOST).go();
        if (ended.thread().isEmpty()) {
            throw new NotReachedException(this + " didn't come to " + List.of(points) + ": it stands before " + stands());
        }
        return this;
    }

    /** Until it waits or is gone. */
    public EmulatedThread alone() {
        world.run().only(this).holdTime().go();
        return this;
    }

    /**
     * What it stands before, a load or a store, is done later than what comes after it. Of an ARM processor.
     *
     * @throws NotReachedException if the processor may not do that here
     */
    public EmulatedThread putOff() {
        String later = "later " + number;
        if (!world.can().contains(later)) {
            throw new NotReachedException(this + " can't put off " + stands());
        }
        world.step(later);
        return this;
    }

    /**
     * It loads, and gets not the newest value but one so many before.
     *
     * @throws NotReachedException if the processor can't give that here
     */
    public EmulatedThread older(int back) {
        String older = "older " + number + "/" + back;
        if (!world.can().contains(older)) {
            throw new NotReachedException(this + " can't get an older value of " + stands());
        }
        world.step(older);
        return this;
    }

    /**
     * Of the two halves of a plain long or double that it stands before on 32 bits, it loads or stores the high one; the next
     * step is the other.
     *
     * @throws NotReachedException if it doesn't stand before such a one
     */
    public EmulatedThread highFirst() {
        String high = "high " + number;
        if (!world.can().contains(high)) {
            throw new NotReachedException(this + " doesn't stand before two halves, but before " + stands());
        }
        world.step(high);
        return step();
    }

    /**
     * Alone until the loop that it is in begins again; there C2 compiles the loop and what follows it, and the thread goes
     * over to that code. The words are those of {@link Machine#compile}.
     */
    public List<String> compileLoop(String... ways) {
        List<Object> words = new ArrayList<>(List.of(number));
        words.addAll(List.of(ways));
        List<String> made = world.ask("compile loop", words.toArray());
        if (made.isEmpty()) {
            throw new NotReachedException(this + " left the method, or waits, before a loop of it began again: it stands before " + stands());
        }
        return made;
    }

    /** What the thread stands before fails: a call, a new object, or a thread's start. */
    public void fail() {
        world.step("fail " + number);
    }

    /** Alone until {@link #fail} can let a call ({@code stack}), a new object ({@code heap}) or a {@code start} fail. */
    public EmulatedThread untilItCanFail(String what) {
        if (!world.truth("can fail", number, what)) {
            throw new NotReachedException(this + " came to no such place: it stands before " + stands());
        }
        return this;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EmulatedThread t && t.world == world && t.number.equals(number);
    }

    @Override
    public int hashCode() {
        return number.hashCode();
    }

    @Override
    public String toString() {
        return "thread " + number + name().map(n -> " " + n).orElse("") + (isGone() ? ", gone" : "");
    }
}
