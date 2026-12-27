package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;

/** One machine of a world, with a JVM. */
public final class Machine {
    private final World world;
    private final int number;

    Machine(World world, int number) {
        this.world = world;
        this.number = number;
    }

    /** What a machine is given before it starts. */
    public static final class Settings {
        private final World world;
        private final String files;
        private final String main;
        private final List<String> words = new ArrayList<>();

        Settings(World world, String files, String main) {
            this.world = world;
            this.files = files;
            this.main = main;
        }

        private Settings with(String name, Object value) {
            words.add(name + "=" + value);
            return this;
        }

        /** plain, x86, arm, arm-8.0, arm-neoverse, the ARM ones with -interpreted, or views. */
        public Settings memory(String name) {
            return with("memory", name);
        }

        /**
         * The directory of a JDK, from 21 on, whose classes are read. Without it, it is JAVA_HOME's. The machine has the system
         * that this JDK is for: Linux, macOS or Windows 11.
         */
        public Settings jdk(String home) {
            return with("jdk", home);
        }

        /** Names within the directory of files, with commas between. */
        public Settings classPath(String path) {
            return with("class_path", path);
        }

        public Settings arguments(String... all) {
            for (String a : all) {
                with("argument", a);
            }
            return this;
        }

        /** Of the {@code java} command: {@code -Dname=value} and those for modules. */
        public Settings options(String... all) {
            for (String o : all) {
                with("option", o);
            }
            return this;
        }

        /** A fault of the JVM or the system, by its name, on or off, whatever the JDK's release has. See {@link Machine#quirks}. */
        public Settings quirk(String name, boolean on) {
            return with("quirk", name + ":" + on);
        }

        public Settings name(String name) {
            return with("name", name);
        }

        /** Random bytes, identity hashes and the orders that Java leaves open follow from it. */
        public Settings seed(long seed) {
            return with("seed", seed);
        }

        /**
         * 32 for a processor of 32 bits, x86 or ARM by the memory. So it is anyway with a JDK for one, or on armv7. The JDK has
         * to be one for Linux.
         */
        public Settings bits(int n) {
            return with("bits", n);
        }

        /** How many processors a program is told of; 4 if it isn't said. */
        public Settings processors(int n) {
            return with("processors", n);
        }

        /** So many calls deep, then comes a StackOverflowError. */
        public Settings stack(int calls) {
            return with("stack", calls);
        }

        /** So many bytes of objects, then comes an OutOfMemoryError. */
        public Settings heap(long bytes) {
            return with("heap", bytes);
        }

        /** Whether {@link Machine#collect} can collect at any time; without it, only System.gc() does. */
        public Settings collects(boolean on) {
            return with("gc", on);
        }

        /**
         * The rules of a file system for what outlasts a power failure: {@code ext4} or {@code btrfs} of Linux, or macOS's
         * {@code apfs}. If it isn't said, all that is written is safe at once.
         */
        public Settings disk(String name) {
            return with("disk", name);
        }

        /** So many nanoseconds go by in each step. Without it, time stands still until nothing else can happen. */
        public Settings pace(long nanoseconds) {
            return with("pace", nanoseconds);
        }

        /** The JVM starts, and stands before the main class. */
        public Machine start() {
            return makes();
        }

        /** The JVM stands before its very first step. */
        public Machine unstarted() {
            with("start", false);
            return makes();
        }

        private Machine makes() {
            List<Object> all = new ArrayList<>(List.of(files, main));
            all.addAll(words);
            return new Machine(world, Integer.parseInt(world.ask("java", all.toArray()).get(0)));
        }
    }

    public int number() {
        return number;
    }

    public EmulatedThread main() {
        return new EmulatedThread(world, number + "/0/0");
    }

    /** Those that aren't gone. */
    public List<EmulatedThread> threads() {
        return world.threads().stream().filter(t -> t.number().startsWith(number + "/")).toList();
    }

    /** The thread of this name, of those that have begun and aren't gone. For one that is still to come see {@link #begin}. */
    public EmulatedThread thread(String name) {
        return threads().stream().filter(t -> t.name().equals(Optional.of(name))).findFirst().orElseThrow(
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
        List<String> before = threads().stream().flatMap(t -> t.name().stream()).filter(names::contains).toList();
        for (EmulatedThread t : threads()) {
            t.name().filter(names::contains).filter(n -> t.isAt(Point.begins())).ifPresent(n -> found.putIfAbsent(n, t));
        }
        while (!found.keySet().containsAll(names)) {
            World.Run run = world.run().hold(held).hold(found.values().toArray(EmulatedThread[]::new));
            names.stream().filter(n -> !found.containsKey(n)).forEach(n -> run.until(Point.begins(n)));
            Ended ended = run.go();
            if (ended.thread().isEmpty() || !ended.at().machine().equals(this)) {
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
        List<Object> words = new ArrayList<>(List.of(number, method));
        words.addAll(List.of(ways));
        return world.ask("compile", words.toArray());
    }

    /**
     * HotSpot's quick compiler C1 compiles a method: calls from now on run that code. It keeps the order of loads and stores
     * and leaves nothing to choose. But a load can get what the thread itself has stored in that field before, even if a
     * volatile load between the two shows that another thread has stored something newer (JDK-8391181).
     */
    public void compileQuickly(String method) {
        world.ask("compile quickly", number, method);
    }

    /** The method's compiled code is thrown away; threads in it leave it at their next poll or return. */
    public void discard(String method) {
        if (!world.truth("discard", number, method)) {
            throw new IllegalStateException("nothing is compiled of " + method);
        }
    }

    /** The method's instructions, and those of all that was compiled of it, for a person. */
    public String code(String method) {
        return world.ask("code", number, method).get(0);
    }

    public String console() {
        return world.ask("console", number).get(0);
    }

    /** For a run until this machine writes this text to its console. */
    public Point says(String text) {
        return new Point(List.of("says", Integer.toString(number), text));
    }

    /** Somebody types this at the console. */
    public void type(String text) {
        world.ask("type", number, text);
    }

    /** With what the program ended; empty: it hasn't. */
    public OptionalInt status() {
        List<String> found = world.ask("status", number);
        return found.isEmpty() ? OptionalInt.empty() : OptionalInt.of(Integer.parseInt(found.get(0)));
    }

    /** The static field {@code Class.field} as memory has it now, in the types of {@link EmulatedObject#get}. */
    public Object get(String staticField) {
        List<String> found = world.ask("static", number, staticField);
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
        return found.get(0).equals("text") ? found.get(2) : new EmulatedObject(this, address);
    }

    List<String> thing(long address) {
        List<String> found = world.ask("thing", number, address);
        if (found.isEmpty()) {
            throw new IllegalArgumentException("there is no object at " + address);
        }
        return found;
    }

    /** The faults of real JVMs and systems that can be had here, by name, and whether this machine has them. */
    public Map<String, Boolean> quirks() {
        Map<String, Boolean> all = new TreeMap<>();
        for (String q : world.ask("quirks", number)) {
            int at = q.indexOf(':');
            all.put(q.substring(0, at), q.endsWith(":true"));
        }
        return all;
    }

    /** The names on its disk but for the JDK's, as programs see them. */
    public List<String> files() {
        return world.ask("files", number);
    }

    public Optional<byte[]> file(String path) {
        return world.ask("file", number, path).stream().findFirst().map(t -> t.getBytes(StandardCharsets.ISO_8859_1));
    }

    /**
     * What can be in this directory if the power fails now: the files by their paths, once for each way in which the disk may have done
     * what waits, or a part of it. The first is that where it did nothing more. It looks at so many states of the disk at most, and if
     * that isn't enough, it is an error.
     */
    public List<Map<String, byte[]>> afterPowerCuts(String directory, int most) {
        List<Map<String, byte[]>> found = new ArrayList<>();
        for (Iterator<String> told = world.ask("after power cuts", number, directory, most).iterator(); told.hasNext(); ) {
            Map<String, byte[]> files = new TreeMap<>();
            for (int n = Integer.parseInt(told.next()); n > 0; n--) {
                files.put(told.next(), told.next().getBytes(StandardCharsets.ISO_8859_1));
            }
            found.add(files);
        }
        return found;
    }

    /** A file that was there before anything ran. */
    public void put(String path, byte[] contents) {
        world.ask("put", number, path, new String(contents, StandardCharsets.ISO_8859_1));
    }

    /** Time goes by, on this machine alone. */
    public void tick(Duration time) {
        world.step("tick " + number + "/" + time.toNanos());
    }

    /** Somebody puts the wall clock forward by so much, or back. */
    public void shiftClock(Duration by) {
        world.step("set " + number + "/" + by.toNanos());
    }

    /**
     * Its disk is full but for so many pages of 4096 bytes. A write that finds room for a part of its bytes writes only
     * these; the next one fails. Below 0: there is always room again. Only on Linux.
     */
    public void hasRoom(long pages) {
        world.step("room " + number + "/" + pages);
    }

    /** The power fails and the machine starts again, with what its disk kept. */
    public void failPower() {
        world.step("power " + number);
    }

    /** The same, and the disk kept these files in the directory: one of the ways of {@link #afterPowerCuts}. */
    public void failPower(String directory, Map<String, byte[]> files) {
        failPower();
        List<Object> words = new ArrayList<>(List.of(number, directory));
        files.forEach((path, contents) -> words.addAll(List.of(path, new String(contents, StandardCharsets.ISO_8859_1))));
        world.ask("replace", words.toArray());
    }

    /** The garbage collector lets go of what nobody can reach. Needs {@link Settings#collects}. */
    public void collect() {
        world.step("collect " + number + "/0");
    }

    /** The state of a component, for a person to read. {@link World#components} has their names. */
    public String look(String component) {
        return world.ask("look", number, component).get(0);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Machine m && m.world == world && m.number == number;
    }

    @Override
    public int hashCode() {
        return number;
    }

    @Override
    public String toString() {
        return "machine " + number;
    }
}
