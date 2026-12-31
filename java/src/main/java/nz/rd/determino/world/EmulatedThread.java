package nz.rd.determino.world;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** A thread of a machine. It identifies one thread, and each query checks its current state. */
public final class EmulatedThread {
    /** After this many steps alone, a thread is assumed not to reach where it is to stop. */
    private static final long MOST = 10_000_000;
    /** After this many steps, a thread that is asked what it touches stops if nothing else is said. */
    private static final long TOUCHING = 100_000;

    final World world;
    private final String number;

    EmulatedThread(World world, String number) {
        this.world = world;
        this.number = number;
    }

    /** The {@code machine/process/thread} identifier, which is also its step. */
    public String id() {
        return number;
    }

    public EmulatedProcess process() {
        return EmulatedProcess.of(world, number.substring(0, number.lastIndexOf('/')));
    }

    public Machine machine() {
        return new Machine(world, Integer.parseInt(number.substring(0, number.indexOf('/'))));
    }

    /** The name of the virtual thread that it carries, if any. */
    public Optional<String> name() {
        return world.ask("name", number).stream().findFirst();
    }

    /**
     * Whether the thread has returned from {@code main} and waits for the other threads to end. Its Thread object has
     * ended; a thread dump of a JVM lists the thread as {@code DestroyJavaVM}, and {@link World#threadStates} gives it as
     * RUNNABLE.
     */
    public boolean endsJvm() {
        return world.truth("ends jvm", number);
    }

    public boolean isGone() {
        return world.truth("gone", number);
    }

    /** Whether the thread can take its next step now. It cannot if it is waiting or gone. */
    public boolean canGo() {
        return world.truth("can go", number);
    }

    /** The step that the thread is about to execute. */
    public String nextStep() {
        return world.describe(number).substring(number.length() + 1);
    }

    /** The calls the thread is currently in, innermost first. */
    public List<Call> calls() {
        return Call.all(process(), world.ask("calls", number));
    }

    /**
     * Whether one of the thread's current calls is of this method, named as a point names it: {@code Till.pay},
     * {@code shop.Till.pay}, or with its line, {@code Till.pay:15}.
     */
    public boolean onStack(String method) {
        int colon = method.indexOf(':');
        String name = colon < 0 ? method : method.substring(0, colon);
        String line = colon < 0 ? "" : method.substring(colon + 1);
        int dot = name.lastIndexOf('.');
        String of = dot < 0 ? "" : name.substring(0, dot);
        String wanted = name.substring(dot + 1);
        for (Call c : calls()) {
            String in = c.className();
            // `Map.Entry` is as good as `Map$Entry`.
            boolean isClass = Stream.of(in, in.replace('$', '.'))
                    .anyMatch(n -> n.equals(of) || n.endsWith("." + of) || n.endsWith("$" + of));
            boolean isLine = line.isEmpty() || (c.line().isPresent() && Integer.toString(c.line().getAsInt()).equals(line));
            if (isClass && c.method().equals(wanted) && isLine) {
                return true;
            }
        }
        return false;
    }

    public boolean isAt(Point point) {
        Object[] words = new Object[point.words().size() + 1];
        words[0] = number;
        for (int i = 1; i < words.length; i++) {
            words[i] = point.words().get(i - 1);
        }
        return world.truth("at", words);
    }

    /**
     * The call of a native method or C function that the thread is in, if a {@link NativeLibrary} has it. A test that holds
     * the thread there can do the call by hand, in parts between which other threads run, and then has it return
     * ({@link NativeCall#returnValue}). The thread's own earlier stores reach memory first, as in a run.
     */
    public Optional<NativeCall> nativeCall() {
        if (world.ask("native", number, "call").isEmpty()) {
            return Optional.empty();
        }
        while (!world.ask("waiting", number).get(0).equals("0")) {
            world.step("drain " + number);
        }
        // Only now are the arguments of a C function in memory.
        return Optional.of(new NativeCall(this, world.ask("native", number, "call")));
    }

    public EmulatedThread step() {
        if (!canGo() && world.play(this)) {
            return this;
        }
        world.step(number);
        return this;
    }

    /**
     * Runs the thread alone until it stands at one of the given points; it may already stand there. Other threads do
     * not run, so anything it waits for must already be done. Its stores reach memory only when it cannot continue
     * otherwise.
     */
    public EmulatedThread until(Point... points) {
        Ended ended = world.run().only(this).until(points).maxSteps(MOST).go();
        if (ended.thread().isEmpty()) {
            throw new NotReachedException(this + " did not reach " + List.of(points) + ": next step is " + nextStep()
                    + ended.diagnostics().stream().map(h -> "; " + h).collect(Collectors.joining()));
        }
        return this;
    }

    /** Runs the thread alone to the next line of source, over the methods that it calls. */
    public EmulatedThread nextLine() {
        return line("next line", "over");
    }

    /** Runs the thread alone to the next line of source, or to the first line of a method that it calls. */
    public EmulatedThread stepInto() {
        return line("next line", "into");
    }

    /** Runs the thread alone until its current call has returned to its caller. */
    public EmulatedThread stepOut() {
        return line("next line", "out");
    }

    private EmulatedThread line(String what, String goes) {
        List<String> ended = world.ask(what, number, goes);
        while (ended.get(0).equals("native") && world.play(this)) {
            ended = world.ask(what, number, goes, ended.get(1), ended.get(2));
        }
        if (!Boolean.parseBoolean(ended.get(0))) {
            throw new NotReachedException(this + (what.startsWith("replay") ? ": no later line in the history"
                    : " did not come to another line: next step is " + (isGone() ? "none" : nextStep())));
        }
        return this;
    }

    /**
     * Steps back to the beginning of the previous source line, in the same call or its caller. From within a line, steps
     * back to its beginning. Requires {@link World#recordHistory}, as do all methods that go back or replay.
     */
    public EmulatedThread reverseNextLine() {
        return travel("reverse line", "no earlier line in the history");
    }

    /**
     * Steps back to the beginning of the previous source line, as {@link #reverseNextLine}, or into a method that was
     * called in between, to the last line that it began.
     */
    public EmulatedThread reverseStepInto() {
        return travel("reverse line into", "no earlier line in the history");
    }

    /** Steps back to before the thread's last step: a memory access, a lock, or a system operation. */
    public EmulatedThread reverseStep() {
        return travel("reverse step", "no earlier step in the history");
    }

    /** Steps back to where the current call was made: the thread stands before the call, in the method that made it. */
    public EmulatedThread reverseStepOut() {
        return travel("reverse out", "its caller is not in the history");
    }

    /**
     * Replays forward through rewound history to this thread's next source line, over the methods that it calls. All threads
     * act as they did. If the thread comes to no further line, throws {@link NotReachedException}, and the world is at the
     * end of its history.
     */
    public EmulatedThread replayNextLine() {
        world.requireHistory();
        return line("replay line", "over");
    }

    /** Replays forward until the current call has returned, as {@link #replayNextLine}. */
    public EmulatedThread replayStepOut() {
        world.requireHistory();
        return line("replay line", "out");
    }

    /** Replays forward to before this thread's next step, as {@link #replayNextLine}. */
    public EmulatedThread replayStep() {
        return travel("replay step", "no later step in the history");
    }

    private EmulatedThread travel(String how, String why) {
        world.requireHistory();
        if (!world.truth(how, number)) {
            throw new NotReachedException(this + ": " + why);
        }
        return this;
    }

    /**
     * Returns what this thread would touch if it ran alone from here until it stands at one of these points: each value
     * it would load or store, and each object whose monitor it would use. The world stays as it is; the thread runs in a
     * copy. {@link Accesses#conflictsWith} compares two such results and lists where the two threads can affect each other,
     * which are the places to hold one of them at. The thread stops after 100,000 steps if it has not reached a point;
     * {@link Accesses#reached} tells.
     */
    public Accesses accesses(Point... until) {
        return accesses(TOUCHING, until);
    }

    /** As {@link #accesses(Point...)}, with the thread stopping after {@code maxSteps} steps. */
    public Accesses accesses(long maxSteps, Point... until) {
        List<Object> words = new ArrayList<>(List.of(number, maxSteps));
        for (Point p : until) {
            words.addAll(List.of("", p.words().size()));
            words.addAll(p.words());
        }
        List<String> found = world.ask("touches", words.toArray());
        List<AccessSummary> places = new ArrayList<>();
        for (int i = 2; i + 5 < found.size(); i += 6) {
            places.add(new AccessSummary(
                    Long.parseLong(found.get(i)),
                    found.get(i + 1),
                    Long.parseLong(found.get(i + 2)),
                    Long.parseLong(found.get(i + 3)),
                    Long.parseLong(found.get(i + 4)),
                    found.get(i + 5)));
        }
        return new Accesses(name().orElse(number), !found.get(0).isEmpty(), Long.parseLong(found.get(1)), places);
    }

    /** Runs the thread alone until it waits or is gone. */
    public EmulatedThread runAlone() {
        world.run().only(this).holdTime().go();
        return this;
    }

    /**
     * Executes the load or store that the thread stands before after what follows it. Applies to an ARM processor.
     *
     * @throws NotReachedException if the processor may not do that here
     */
    public EmulatedThread defer() {
        String later = "later " + number;
        if (!world.possibleSteps().contains(later)) {
            throw new NotReachedException(this + " cannot defer " + nextStep());
        }
        world.step(later);
        return this;
    }

    /**
     * Executes the load and returns not the newest value, but the one {@code back} values earlier.
     *
     * @throws NotReachedException if the processor cannot provide that here
     */
    public EmulatedThread loadOlder(int back) {
        String older = "older " + number + "/" + back;
        if (!world.possibleSteps().contains(older)) {
            throw new NotReachedException(this + " cannot get an older value of " + nextStep());
        }
        world.step(older);
        return this;
    }

    /**
     * On 32-bit, for the two halves of a plain long or double that the thread stands before, loads or stores the high
     * half first; the next step handles the other half.
     *
     * @throws NotReachedException if the thread does not stand before such an operation
     */
    public EmulatedThread accessHighFirst() {
        String high = "high " + number;
        if (!world.possibleSteps().contains(high)) {
            throw new NotReachedException(this + " is not at two halves; next step is " + nextStep());
        }
        world.step(high);
        return step();
    }

    /**
     * Within a vector instruction, loads or stores this element next instead of the lowest one left.
     *
     * @param element its place in the vector, from 0
     * @throws NotReachedException if the thread is in no vector instruction, or this element is done
     */
    public EmulatedThread accessElementFirst(int element) {
        String step = "element " + number + "/" + element;
        try {
            world.step(step);
        } catch (IllegalStateException e) {
            throw new NotReachedException(this + " is not at element " + element + " of a vector; next step is " + nextStep());
        }
        return step();
    }

    /**
     * Runs the thread alone until the loop it is in begins again; C2 then compiles the loop and what follows it, and
     * the thread switches to that code. The arguments are those of {@link Machine#compile}.
     */
    public List<String> compileLoop(String... ways) {
        List<Object> words = new ArrayList<>(List.of(number));
        words.addAll(List.of(ways));
        List<String> made = world.ask("compile loop", words.toArray());
        if (made.isEmpty()) {
            throw new NotReachedException(this + " left the method, or is waiting, before the loop began again: next step is " + nextStep());
        }
        return made;
    }

    /** Causes what the thread stands before to fail: a call, a new object, or a thread start. */
    public void fail() {
        world.step("fail " + number);
    }

    /**
     * Causes the system call that the thread stands before to fail with this error, such as {@code EIO}. The call has no
     * effect.
     */
    public void fail(String error) {
        world.step("fail " + number + "/" + error);
    }

    /**
     * Errors the system call that the thread stands before commonly returns on this system, the most likely first. Empty if
     * the thread is not at a system call that can fail.
     */
    public List<String> possibleErrors() {
        return world.ask("possible errors", number);
    }

    /**
     * Returns the value of a Java expression in the thread's innermost active call. See {@link #evaluate(int, String)}.
     */
    public Object evaluate(String expression) {
        return evaluate(0, expression);
    }

    /**
     * Returns the value of a Java expression in one of the thread's active calls (0 is the innermost), such as
     * {@code list.size() > 3} or {@code order.customer().name}. It can use local variables, {@code this}, fields, classes, and
     * method calls, and private members too. The result has the types of {@link EmulatedObject#get}.
     *
     * <p>This world does not change: the methods that the expression calls run in a copy, where all other threads stand still.
     * If they changed anything, a returned object belongs to that copy. Not supported: assignments, lambdas, and
     * {@code new int[3]}.
     */
    public Object evaluate(int call, String expression) {
        World copy = world.copy();
        List<String> found = copy.ask("evaluate", number, call, expression);
        World of = copy.stateEquals(world) ? world : copy;
        return new EmulatedThread(of, number).process().value(found.get(0), found.get(1));
    }

    /**
     * Makes the thread return from the method that it is in, without the rest of it, as "Force Return" in a debugger does. At the
     * start of a method, the call does nothing: {@code world.runTo(Point.method("Mailbox.offer")).forceReturn(true)}.
     *
     * <p>The lock of a {@code synchronized} method is released, or not taken at the start of one. {@code finally} blocks do not run,
     * and the thread cannot return from within a {@code synchronized} block.
     *
     * @param value what the method returns: a number, a boolean, a string, an {@link EmulatedObject}, or null. A method with a primitive
     *     type returns 0 or false for null
     */
    public void forceReturn(Object value) {
        if (value == null) {
            world.ask("force return", number);
        } else {
            List<String> given = NativeCall.given(value);
            world.ask("force return", number, given.get(0), given.get(1));
        }
    }

    /** The same for a method without a result, or with 0, false or null as its result. */
    public void forceReturn() {
        forceReturn(null);
    }

    /**
     * At the start of a method: the thread makes this call twice, one after the other, with the same arguments, and goes on with what
     * the second returns. If the first throws an exception, there is no second. A constructor cannot be repeated.
     */
    public void repeatCall() {
        world.ask("repeat call", number);
    }

    /**
     * At the start of a method: a new thread makes this call, and this one returns from it at once, as if the call were done. So a
     * message can arrive late while its sender goes on:
     *
     * <pre>{@code
     * EmulatedThread late = world.runTo(Point.method("Mailbox.offer")).detachCall(true);
     * world.run().hold(late).go();
     * }</pre>
     *
     * <p>The new thread is a daemon thread of the JVM, named {@code detached call}. If the call throws an exception, that is the new
     * thread's, and nobody catches it. A constructor cannot be detached.
     *
     * @param value what this thread's call returns, as for {@link #forceReturn(Object)}
     * @return the new thread, which stands before the call
     */
    public EmulatedThread detachCall(Object value) {
        // What can't be done is found out in a copy, before anything has changed.
        try (World copy = world.copy()) {
            new EmulatedThread(copy, number).repeatCall();
        }
        try (World copy = world.copy()) {
            new EmulatedThread(copy, number).forceReturn(value);
        }
        List<String> it = world.ask("evaluate here", number, "new java.lang.Thread(\"detached call\")");
        world.ask("evaluate here", number, "it.setDaemon(true)", it.get(0), it.get(1));
        List<EmulatedThread> before = world.threads();
        world.ask("evaluate here", number, "it.start()", it.get(0), it.get(1));
        EmulatedThread other = world.threads().stream().filter(t -> !before.contains(t)).findFirst().orElseThrow();
        other.until(Point.method("Thread.run"));
        world.ask("give call", number, other.number);
        forceReturn(value);
        return other;
    }

    /** The same for a method without a result, or with 0, false or null as its result. */
    public EmulatedThread detachCall() {
        return detachCall(null);
    }

    /**
     * Makes the thread throw an exception where it stands, in place of the instruction it stands before, as "Throw Exception" in a
     * debugger does: at the start of a method, the method throws it and does nothing. At the start of a {@code synchronized} method,
     * the thread takes the lock first.
     *
     * @param exception the full name of a class that the method where the thread stands can load; it is made by the constructor that
     *     takes a message, or by the one without parameters
     * @param message its message, or null
     */
    public void throwException(String exception, String message) {
        if (canGo() && (nextStep().startsWith("lock ") || nextStep().startsWith("try lock "))) {
            step();
        }
        world.step("throw " + number + "/" + exception + (message == null ? "" : ": " + message));
    }

    /**
     * Makes the system call that the thread is about to make (such as a read or name lookup) take this long. The call takes
     * effect when that time elapses; until then, the thread stays blocked in it. Zero ends the delay.
     */
    public void delay(Duration time) {
        world.step("delay " + number + "/" + time.toNanos());
    }

    /** Ends the park or {@code Object.wait} this thread is in for no reason, as Java allows. */
    public void spuriousWakeup() {
        world.step("wake " + number);
    }

    /** How many of the thread's stores are not in memory yet. */
    public int pendingStores() {
        return Integer.parseInt(world.ask("pending stores", number).get(0));
    }

    /**
     * On Linux, performs the next {@code count} bytes of the file read or write the thread stands before and pauses in the middle, so
     * others see what has been written so far. If that cannot happen, {@link NotReachedException}: there are no more than
     * {@code count} bytes, or an extending file would not end on a page boundary.
     */
    public EmulatedThread stepIo(int count) {
        if (!world.truth("step", "partly " + number + "/" + count)) {
            throw new NotReachedException(this + " cannot perform " + count + " bytes of " + nextStep());
        }
        return this;
    }

    /**
     * What the system call that the thread stands before changes on the disk, or empty if it is none that does. Its number is 1.
     */
    public Optional<Syscall> fileSyscall() {
        List<String> words = world.ask("file syscall", number);
        return words.isEmpty() ? Optional.empty() : Optional.of(Syscall.of(world, 1, words));
    }

    /** Performs the read or write the thread stands before, but transfers at most this many bytes, as systems may do. */
    public void shortIo(int count) {
        world.step("short " + number + "/" + count);
    }

    /**
     * Runs the thread alone until {@link #fail} can make a call ({@code stack}), a new object ({@code heap}), a
     * {@code start}, or a {@code system call} fail.
     */
    public EmulatedThread untilItCanFail(String what) {
        if (!world.truth("can fail", number, what)) {
            throw new NotReachedException(this + " did not reach such a place: next step is " + nextStep());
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
