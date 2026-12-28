package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.IntStream;

/**
 * One machine of a world, with a JVM. What it says of threads, objects and code is about its first process, but for
 * {@link #threads}; see {@link #processes} for others.
 */
public final class Machine extends Runs {
    private final int number;

    Machine(World world, int number) {
        super(world, number + "/0");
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

        /** plain, x86, arm, arm-8.0, arm-neoverse, the ARM ones with -interpreted, views, or jam. */
        public Settings memory(String name) {
            return with("memory", name);
        }

        /**
         * The directory of a JDK, from 21 on, whose classes are read. Without it, it is JAVA_HOME's, or if that isn't set
         * the one that the test runs on. The machine has the system that this JDK is for: Linux, macOS or Windows 11.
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

        /** A variable that {@link System#getenv} tells of. */
        public Settings environment(String name, String value) {
            return with("environment", name + "=" + value);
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

        /**
         * {@code hotspot}, or {@code openj9} for OpenJ9's rules under the JDK's classes: who gets a monitor and a notice, how
         * references come, and what the JVM says. It is hotspot if it isn't said.
         */
        public Settings jvm(String name) {
            return with("jvm", name);
        }

        /** The machine has IPv6 too, with ::1 for itself, as most real ones have. It is off if it isn't said. */
        public Settings ipv6(boolean on) {
            return with("ipv6", on);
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
            boolean isSaid = System.getenv("JAVA_HOME") != null || words.stream().anyMatch(w -> w.toString().startsWith("jdk="));
            if (!isSaid && Runtime.version().feature() >= 21) {
                all.add("jdk=" + System.getProperty("java.home"));
            }
            return new Machine(world, Integer.parseInt(world.ask("java", all.toArray()).get(0)));
        }
    }

    public int number() {
        return number;
    }

    /**
     * Another process with a JVM, of the same JDK and with the same disk, network, clocks and console. If the power fails, only the first starts again.
     */
    public ProcessSettings java(String main) {
        return new ProcessSettings(this, main);
    }

    /** What another process is given before it starts. */
    public static final class ProcessSettings {
        private final Machine machine;
        private final String main;
        private final List<Object> words = new ArrayList<>();

        ProcessSettings(Machine machine, String main) {
            this.machine = machine;
            this.main = main;
        }

        private ProcessSettings with(String name, Object value) {
            words.add(name + "=" + value);
            return this;
        }

        /** A directory of more class files, or a jar, to put onto the disk. */
        public ProcessSettings files(String path) {
            return with("files", path);
        }

        /** As {@link Settings#classPath}. If it isn't said, it is that of the first process. */
        public ProcessSettings classPath(String path) {
            return with("class_path", path);
        }

        public ProcessSettings arguments(String... all) {
            for (String a : all) {
                with("argument", a);
            }
            return this;
        }

        /** As {@link Settings#environment}. If none is said, those of the first process. */
        public ProcessSettings environment(String name, String value) {
            return with("environment", name + "=" + value);
        }

        /** As {@link Settings#options}. */
        public ProcessSettings options(String... all) {
            for (String o : all) {
                with("option", o);
            }
            return this;
        }

        /** As {@link Settings#seed}. */
        public ProcessSettings seed(long seed) {
            return with("seed", seed);
        }

        /** As {@link Settings#stack}. */
        public ProcessSettings stack(int calls) {
            return with("stack", calls);
        }

        /** As {@link Settings#heap}. */
        public ProcessSettings heap(long bytes) {
            return with("heap", bytes);
        }

        /** The JVM starts, and stands before the main class. */
        public EmulatedProcess start() {
            return makes();
        }

        /** The JVM stands before its very first step. */
        public EmulatedProcess unstarted() {
            with("start", false);
            return makes();
        }

        private EmulatedProcess makes() {
            List<Object> all = new ArrayList<>(List.of(machine.number, main));
            all.addAll(words);
            return new EmulatedProcess(machine.world, machine.world.ask("java on", all.toArray()).get(0));
        }
    }

    /**
     * There is a program at this path, and the test plays it: if a program under test starts it, as by {@link ProcessBuilder}, the
     * new process does nothing until it is told, and {@link #processes} has it as a {@link PlayedProcess} at the end.
     */
    public void program(String path) {
        world.ask("program", number(), path);
    }

    /**
     * Another process, that the test plays: what it does is what a {@link PlayedProcess} is told. The name and the arguments are what
     * others see of it, as {@link ProcessHandle#info()} gives them.
     */
    public PlayedProcess process(String name, String... arguments) {
        List<Object> words = new ArrayList<>(List.of(number, name));
        words.addAll(List.of(arguments));
        return new PlayedProcess(world, world.ask("plays", words.toArray()).get(0));
    }

    /** All since it was switched on, with those that have ended. */
    public List<EmulatedProcess> processes() {
        int n = Integer.parseInt(world.ask("processes", number).get(0));
        return IntStream.range(0, n).mapToObj(p -> EmulatedProcess.of(world, number + "/" + p)).toList();
    }

    /** Those of all its processes that aren't gone. */
    public List<EmulatedThread> threads() {
        return world.threads().stream().filter(t -> t.number().startsWith(number + "/")).toList();
    }

    /** What all its processes wrote to it. */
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
