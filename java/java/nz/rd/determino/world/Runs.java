package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;

/** What a machine's first process and any other have in common. */
abstract class Runs {
    final World world;
    /** Machine and process, as in {@code 0/1}. */
    final String of;

    Runs(World world, String of) {
        this.world = world;
        this.of = of;
    }

    private boolean has(EmulatedThread t) {
        return t.number().startsWith(of + "/");
    }

    /** Its threads that aren't gone. */
    List<EmulatedThread> own() {
        return world.threads().stream().filter(this::has).toList();
    }

    public EmulatedThread main() {
        return new EmulatedThread(world, of + "/0");
    }

    /**
     * The thread of this name, of those that have begun and aren't gone. For one that is still to come see {@link #begin}.
     *
     * @throws IllegalArgumentException if there are several of the name: {@code threads()} has them, the oldest first
     */
    public EmulatedThread thread(String name) {
        List<EmulatedThread> found = own().stream().filter(t -> t.name().equals(Optional.of(name))).toList();
        if (found.size() > 1) {
            throw new IllegalArgumentException("there are " + found.size() + " threads " + name + " on " + this);
        }
        return found.stream().findFirst().orElseThrow(
            () -> new NotReachedException("there is no thread " + name + " now on " + this));
    }

    /** The thread of this name at its very beginning. If it isn't there yet, all go on until it begins, but for the held ones. */
    public EmulatedThread begin(String name, EmulatedThread... held) {
        return begin(List.of(name), held).get(0);
    }

    /** The threads of these names, each at its very beginning and held there until all have begun, in whatever order they do. */
    public List<EmulatedThread> beginAll(String... names) {
        return begin(List.of(names));
    }

    private List<EmulatedThread> begin(List<String> names, EmulatedThread... held) {
        Map<String, EmulatedThread> found = new HashMap<>();
        List<String> before = own().stream().flatMap(t -> t.name().stream()).filter(names::contains).toList();
        for (EmulatedThread t : own()) {
            t.name().filter(names::contains).filter(n -> t.isAt(Point.begins())).ifPresent(n -> found.putIfAbsent(n, t));
        }
        while (!found.keySet().containsAll(names)) {
            World.Run run = world.run().hold(held).hold(found.values().toArray(EmulatedThread[]::new));
            names.stream().filter(n -> !found.containsKey(n)).forEach(n -> run.until(Point.begins(n)));
            Ended ended = run.go();
            if (ended.thread().isPresent() && !has(ended.at())) {
                // Another's thread of that name: it goes on.
                ended.at().step();
                continue;
            }
            if (ended.thread().isEmpty()) {
                throw new NotReachedException("not all of " + names + " began on " + this + ": " + ended
                    + (before.isEmpty() ? "" : "; had begun before, so that `thread` gives them: " + before));
            }
            found.put(ended.at().name().get(), ended.at());
        }
        return names.stream().map(found::get).toList();
    }

    /**
     * HotSpot's C2 compiles a method ({@code Main.run}, or {@code Main.run(I)V} if there are several): calls from now on run
     * that code, whose loads and stores may be fewer and in another order. What the method has never come to is left to the
     * interpreter, so let it run once before.
     *
     * @param ways how each thing is done that C2 may do one way or another, as {@code "loop=1"}, or
     *     {@code "branch:Main.run=1"} for the choices with this text; the last that fits counts, and what none fits is done in way 0
     * @return the compile's number, then a line for each choice: what it was about, the way taken, of how many, and where
     */
    public List<String> compile(String method, String... ways) {
        List<Object> words = new ArrayList<>(List.of(of, method));
        words.addAll(List.of(ways));
        return world.ask("compile", words.toArray());
    }

    /**
     * HotSpot's quick compiler C1 compiles a method: calls from now on run that code. It keeps the order of loads and stores
     * and leaves nothing to choose. But a load can get what the thread itself has stored in that field before, even if a
     * volatile load between the two shows that another thread has stored something newer (JDK-8391181).
     */
    public void compileQuickly(String method) {
        world.ask("compile quickly", of, method);
    }

    /** The method's compiled code is thrown away; threads in it leave it at their next poll or return. */
    public void discard(String method) {
        if (!world.truth("discard", of, method)) {
            throw new IllegalStateException("nothing is compiled of " + method);
        }
    }

    /**
     * The methods of the JDK's for which HotSpot has code of its own that is here too, by the names of HotSpot's options, and
     * how each is done: {@code element} or {@code off}.
     */
    public Map<String, String> intrinsics() {
        Map<String, String> all = new TreeMap<>();
        for (String i : world.ask("intrinsics", of)) {
            int at = i.indexOf(':');
            all.put(i.substring(0, at), i.substring(at + 1));
        }
        return all;
    }

    /**
     * From the next call on HotSpot's own code runs in the place of a method of the JDK's, or if off the JDK's Java code, which
     * does the same in many more steps. All are on at first. To have one off from the start, give the machine HotSpot's option:
     * {@code options("-XX:-UseSHA256Intrinsics")}.
     *
     * @param name one of {@link #intrinsics}, a method as in {@code sun.security.provider.SHA2.implCompress0}, or {@code all}
     */
    public void intrinsic(String name, boolean on) {
        intrinsic(name, on ? "element" : "off");
    }

    /**
     * The same, with how much of an array is taken in one step: {@code element}, or for the sums of {@code java.util.zip}
     * also {@code word}, as many bytes as HotSpot's code takes with one instruction and processors do at once, and
     * {@code whole}, all of it, so that no other thread comes in between. {@code off} is the JDK's Java code.
     */
    public void intrinsic(String name, String steps) {
        world.step("intrinsic " + of + "/" + name + "/" + steps);
    }

    /**
     * From now on each load and store happens at once and for all threads, as if there were one processor that does one thing
     * after another; or again as the machine's processor does it. That is one of the orders that each processor allows, and the
     * quickest to run: nothing waits, and nothing old can be seen. Both begin with all stores in memory.
     */
    public void inOrder(boolean on) {
        world.step("order " + of + "/" + (on ? "plain" : "own"));
    }

    /**
     * For a part of a run that isn't under test, such as a server's start:
     *
     * <pre>{@code
     * try (var quick = machine.quick()) {
     *     world.run(until(says("ready")));
     * }
     * }</pre>
     *
     * Until it is closed loads and stores happen {@link #inOrder}, and each intrinsic that can takes an array whole. Threads
     * still take turns, and all that happens can happen on a real JVM. What is left out are orders that another run could
     * have there. Afterwards everything is as it was before.
     */
    public Quick quick() {
        Map<String, String> before = intrinsics();
        boolean wasInOrder = world.truth("in-order", of);
        inOrder(true);
        intrinsic("all", "whole");
        return () -> {
            intrinsics().forEach((name, steps) -> {
                if (!steps.equals(before.get(name))) {
                    intrinsic(name, before.get(name));
                }
            });
            inOrder(wasInOrder);
        };
    }

    /** A part of a run that {@link #quick} began. */
    public interface Quick extends AutoCloseable {
        @Override
        void close();
    }

    /** The method's instructions, and those of all that was compiled of it, for a person. */
    public String code(String method) {
        return world.ask("code", of, method).get(0);
    }

    /** With what the program ended; empty: it hasn't. */
    public OptionalInt status() {
        List<String> found = world.ask("status", of);
        return found.isEmpty() ? OptionalInt.empty() : OptionalInt.of(Integer.parseInt(found.get(0)));
    }

    /** The static field {@code Class.field} as memory has it now, in the types of {@link EmulatedObject#get}. */
    public Object get(String staticField) {
        List<String> found = world.ask("static", of, staticField);
        if (found.isEmpty()) {
            throw new IllegalArgumentException("no static field " + staticField + ", or its class isn't there yet");
        }
        return value(found.get(0), found.get(1));
    }

    /** A static field that refers to an object. */
    public EmulatedObject object(String staticField) {
        return (EmulatedObject) get(staticField);
    }

    /** What is at an address: null for 0, a String, or an EmulatedObject. */
    public Object at(long address) {
        return value("reference", Long.toString(address));
    }

    Object value(String kind, String text) {
        switch (kind) {
            case "truth":
                return Boolean.valueOf(text);
            case "char":
                return text.charAt(0);
            case "whole":
                return Long.valueOf(text);
            case "float":
                return Double.valueOf(text);
            default:
        }
        long address = Long.parseLong(text);
        if (address == 0) {
            return null;
        }
        List<String> found = thing(address);
        return found.get(0).equals("text") ? found.get(2) : new EmulatedObject(new EmulatedProcess(world, of), address);
    }

    List<String> thing(long address) {
        List<String> found = world.ask("thing", of, address);
        if (found.isEmpty()) {
            throw new IllegalArgumentException("there is no object at " + address);
        }
        return found;
    }

    /** The garbage collector lets go of what nobody can reach. Needs {@link Machine.Settings#collects}. */
    public void collect() {
        world.step("collect " + of);
    }
}
