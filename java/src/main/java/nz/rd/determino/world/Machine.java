package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.IntStream;

/**
 * A machine in a world, with a JVM. Information and operations for threads, objects and code apply to its first
 * process, except {@link #threads}; see {@link #processes} for other processes.
 */
public final class Machine extends AbstractProcess {
    private final int number;

    Machine(World world, int number) {
        super(world, number + "/0");
        this.number = number;
    }

    /** Configuration given to a machine before it starts. */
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

        /**
         * Sets the memory behaviour: plain, x86, arm, arm-8.0, arm-neoverse, the ARM variants with -interpreted, views,
         * or jam.
         */
        public Settings memory(String name) {
            return with("memory", name);
        }

        /**
         * Sets the directory of a JDK, from version 21 onward, whose classes are read. If unset, it defaults to
         * JAVA_HOME, or to the JDK running the test if JAVA_HOME is not set. The machine uses the system that this JDK
         * targets: Linux, macOS or Windows 11.
         */
        public Settings jdk(String home) {
            return with("jdk", home);
        }

        /** Comma-separated names within the directory of files. */
        public Settings classPath(String path) {
            return with("class_path", path);
        }

        public Settings arguments(String... all) {
            for (String a : all) {
                with("argument", a);
            }
            return this;
        }

        /** Sets an environment variable returned by {@link System#getenv}. */
        public Settings environment(String name, String value) {
            return with("environment", name + "=" + value);
        }

        /** Command-line options for the {@code java} command: {@code -Dname=value} and module options. */
        public Settings options(String... all) {
            for (String o : all) {
                with("option", o);
            }
            return this;
        }

        /**
         * Enables or disables a named fault of the JVM or system, overriding the JDK release default. See
         * {@link Machine#quirks}.
         */
        public Settings quirk(String name, boolean on) {
            return with("quirk", name + ":" + on);
        }

        public Settings name(String name) {
            return with("name", name);
        }

        /** Sets the seed that determines random bytes, identity hashes and the orders that Java leaves unspecified. */
        public Settings seed(long seed) {
            return with("seed", seed);
        }

        /**
         * Sets 32 for a 32-bit processor, x86 or ARM according to the memory setting. This applies automatically with a
         * 32-bit JDK or on armv7. The JDK must be for Linux.
         */
        public Settings bits(int n) {
            return with("bits", n);
        }

        /**
         * Sets the JVM to {@code hotspot} or {@code openj9}. {@code openj9} uses OpenJ9's rules under the JDK's
         * classes: who gets a monitor and a notice, how references come, and what the JVM says. Defaults to
         * {@code hotspot}, and to {@code art} where the JDK is the directory of an Android 17 system. No other JVM
         * runs Android's class library.
         */
        public Settings jvm(String name) {
            return with("jvm", name);
        }

        /** Enables IPv6 on the machine as well, as most real ones have. Defaults to off. */
        public Settings ipv6(boolean on) {
            return with("ipv6", on);
        }

        /** Sets how many processors a program is told of. Defaults to 4. */
        public Settings processors(int n) {
            return with("processors", n);
        }

        /** Sets the number of the user that programs run as. Defaults to 1000, on macOS to 501. 0 is root, whom file permissions don't bind. */
        public Settings user(int number) {
            return with("user", number);
        }

        /**
         * Sets the directory that programs start in: an absolute path, created if missing. Defaults to {@code /app}, or
         * {@code C:\app} on Windows, where their own files are.
         */
        public Settings workingDirectory(String path) {
            return with("working_directory", path);
        }

        /** Sets the call depth at which a StackOverflowError occurs. */
        public Settings stack(int calls) {
            return with("stack", calls);
        }

        /** Sets the limit in bytes of objects before an OutOfMemoryError occurs. */
        public Settings heap(long bytes) {
            return with("heap", bytes);
        }

        /** Controls whether {@link Machine#collect} can collect at any time. When off, only System.gc() collects. */
        public Settings autoCollect(boolean on) {
            return with("gc", on);
        }

        /**
         * Sets the file system persistence rules for power failures: {@code ext4} or {@code btrfs} on Linux, or
         * {@code apfs} on macOS. If unset, all written data is persisted immediately.
         */
        public Settings disk(String name) {
            return with("disk", name);
        }

        /** Sets how many nanoseconds pass in each step. If unset, time stands still until nothing else can happen. */
        public Settings pace(long nanoseconds) {
            return with("pace", nanoseconds);
        }

        /** Sets what the wall clock says at first. If unset, it is 1 January 2026, 00:00 UTC, and never the real time. */
        public Settings startTime(Instant time) {
            return with("start_time", time);
        }

        /** Starts the JVM, positioned before the main class. */
        public Machine start() {
            return make();
        }

        /** Returns the machine with the JVM positioned before its very first step. */
        public Machine unstarted() {
            with("start", false);
            return make();
        }

        private Machine make() {
            List<Object> all = new ArrayList<>(List.of(files, main));
            all.addAll(words);
            boolean namesJdk = System.getenv("JAVA_HOME") != null || words.stream().anyMatch(w -> w.toString().startsWith("jdk="));
            if (!namesJdk && Runtime.version().feature() >= 21) {
                all.add("jdk=" + System.getProperty("java.home"));
            }
            Cached.noteInput(files);
            all.stream().map(Object::toString).filter(w -> w.startsWith("jdk=")).forEach(w -> Cached.noteInput(w.substring(4)));
            return new Machine(world, Integer.parseInt(world.ask("java", all.toArray()).get(0)));
        }
    }

    public int number() {
        return number;
    }

    /**
     * Configures another JVM process using the same JDK, disk, network, clocks and console. If power fails, only the
     * first process restarts.
     */
    public ProcessSettings java(String main) {
        return new ProcessSettings(this, main);
    }

    /** Configuration given to another process before it starts. */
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

        /** Adds a directory of extra class files, or a jar, to place on the disk. */
        public ProcessSettings files(String path) {
            Cached.noteInput(path);
            return with("files", path);
        }

        /** As {@link Settings#classPath}. Defaults to the class path of the first process. */
        public ProcessSettings classPath(String path) {
            return with("class_path", path);
        }

        public ProcessSettings arguments(String... all) {
            for (String a : all) {
                with("argument", a);
            }
            return this;
        }

        /** As {@link Settings#environment}. If none are set, uses those of the first process. */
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

        /** Starts the JVM, positioned before the main class. */
        public EmulatedProcess start() {
            return make();
        }

        /** Returns the process with the JVM positioned before its very first step. */
        public EmulatedProcess unstarted() {
            with("start", false);
            return make();
        }

        private EmulatedProcess make() {
            List<Object> all = new ArrayList<>(List.of(machine.number, main));
            all.addAll(words);
            return new EmulatedProcess(machine.world, machine.world.ask("java on", all.toArray()).get(0));
        }
    }

    /**
     * Registers a scripted program at this path. If a program under test starts it, such as via {@link ProcessBuilder},
     * the new process does nothing until instructed, and {@link #processes} includes it as a {@link ScriptedProcess} at
     * the end.
     */
    public void registerProgram(String path) {
        world.ask("program", number(), path);
    }

    /**
     * A scripted process whose behaviour is controlled through {@link ScriptedProcess}. The name and arguments are what
     * others see of it, as returned by {@link ProcessHandle#info()}.
     */
    public ScriptedProcess scriptedProcess(String name, String... arguments) {
        List<Object> words = new ArrayList<>(List.of(number, name));
        words.addAll(List.of(arguments));
        return new ScriptedProcess(world, world.ask("add scripted", words.toArray()).get(0));
    }

    /** Returns all processes since the machine was switched on, including those that have ended. */
    public List<EmulatedProcess> processes() {
        int n = Integer.parseInt(world.ask("processes", number).get(0));
        return IntStream.range(0, n).mapToObj(p -> EmulatedProcess.of(world, number + "/" + p)).toList();
    }

    /** Returns all threads across all its processes that have not ended. */
    public List<EmulatedThread> threads() {
        return world.threads().stream().filter(t -> t.id().startsWith(number + "/")).toList();
    }

    /** Returns all output written to the console by its processes. */
    public String console() {
        return world.ask("console", number).get(0);
    }

    /** Returns a point for running until this machine writes this text to its console. */
    public Point outputs(String text) {
        return new Point(List.of("says", Integer.toString(number), text));
    }

    /**
     * Makes the console a terminal of the given size on Linux. Programs can then read single keys, set terminal modes with
     * {@code stty}, and open {@code /dev/tty}. Input from {@link #sendInput} passes through those modes: typed text is
     * echoed, and {@code "\\u0003"} is Ctrl+C. If the console is already a terminal, this resizes it and sends SIGWINCH.
     */
    public void setTerminal(int columns, int rows) {
        world.ask("terminal", number, columns, rows);
    }

    /** The lines displayed by the {@linkplain #setTerminal terminal}, without colours. */
    public List<String> screen() {
        return world.ask("screen", number);
    }

    /** A place on the {@linkplain #screen screen}, zero-based. */
    public record Cursor(int row, int column) {}

    /** The position of the {@linkplain #setTerminal terminal's} cursor. */
    public Cursor cursor() {
        List<String> place = world.ask("cursor", number);
        return new Cursor(Integer.parseInt(place.get(0)), Integer.parseInt(place.get(1)));
    }

    /** Sends this text as typed input at the console. */
    public void sendInput(String text) {
        world.ask("type", number, text);
    }

    /** Returns the faults of real JVMs and systems available here, by name, mapped to whether this machine has them. */
    public Map<String, Boolean> quirks() {
        Map<String, Boolean> all = new TreeMap<>();
        for (String q : world.ask("quirks", number)) {
            int at = q.indexOf(':');
            all.put(q.substring(0, at), q.endsWith(":true"));
        }
        return all;
    }

    /** Returns the file names on the disk excluding JDK files, as seen by programs. */
    public List<String> files() {
        return world.ask("files", number);
    }

    /**
     * Returns each file, directory, and link at and under a directory, excluding JDK files, sorted by path: as programs
     * see it, and what a power failure now would leave of it.
     */
    public List<FileState> listFiles(String directory) {
        List<String> found = world.ask("list files", number, directory);
        List<FileState> all = new ArrayList<>();
        for (int i = 0; i < found.size(); i += 13) {
            String kept = found.get(i + 10);
            all.add(new FileState(
                    found.get(i),
                    Long.parseLong(found.get(i + 1)),
                    found.get(i + 2),
                    Integer.parseInt(found.get(i + 3)),
                    Integer.parseInt(found.get(i + 4)),
                    Integer.parseInt(found.get(i + 5)),
                    Integer.parseInt(found.get(i + 6)),
                    Long.parseLong(found.get(i + 7)),
                    Integer.parseInt(found.get(i + 8)),
                    Boolean.parseBoolean(found.get(i + 9)),
                    kept.isEmpty() ? OptionalLong.empty() : OptionalLong.of(Long.parseLong(kept)),
                    Boolean.parseBoolean(found.get(i + 11)),
                    found.get(i + 12)));
        }
        return List.copyOf(all);
    }

    public Optional<byte[]> readFile(String path) {
        return world.ask("file", number, path).stream().findFirst().map(t -> t.getBytes(StandardCharsets.ISO_8859_1));
    }

    /**
     * Returns what can be in this directory if power fails now: maps of files by path, one for each way the disk may
     * have applied all or part of its pending operations. The first map is the state where nothing more was applied.
     * Checks at most the given number of disk states; if that is not enough, an error occurs.
     */
    public List<Map<String, byte[]>> afterPowerCuts(String directory, int maxStates) {
        return afterPowerCuts(directory, String.valueOf(maxStates));
    }

    /**
     * Returns some of the states that {@link #afterPowerCuts} returns, for a program that writes too much at once to try them
     * all. Their number grows with the amount of pending data and not with its combinations. They are the states in which
     * the disk did nothing more, did everything in order up to each step (with and without the changes to names and sizes),
     * or wrote every pending page but one, or only that one.
     */
    public List<Map<String, byte[]>> afterRepresentativePowerCuts(String directory) {
        return afterPowerCuts(directory, "representative");
    }

    /**
     * Runs a copy of the world to its end, and cuts this machine's power before each system call that changes a file in the
     * directory, and at the end. For each state that the disk can have kept ({@link #afterPowerCuts}), a copy restarts the
     * machine with it, and {@code outcome} says what the program makes of it. The baseline is what it makes of the files when
     * all that was written is safe. The machine needs a disk with a file system's rules, such as {@code ext4}.
     *
     * @param outcome runs the world it is given and returns what matters, compared with {@code equals}. An exception or a
     *     failed assertion is an outcome too. The console still has what the program printed before the cut.
     * @throws IllegalStateException if the program does not end by itself
     */
    public <O> FaultSweep<O> eachPowerCut(String directory, Function<? super World, ? extends O> outcome) {
        return FaultSweeps.eachPowerCut(this, directory, m -> m.afterPowerCuts(directory, 10_000), outcome);
    }

    /** The same with a subset of the states at each call, as {@link #afterRepresentativePowerCuts} describes. */
    public <O> FaultSweep<O> eachRepresentativePowerCut(String directory, Function<? super World, ? extends O> outcome) {
        return FaultSweeps.eachPowerCut(this, directory, m -> m.afterRepresentativePowerCuts(directory), outcome);
    }

    private List<Map<String, byte[]>> afterPowerCuts(String directory, String most) {
        List<Map<String, byte[]>> found = new ArrayList<>();
        for (Iterator<String> words = world.ask("after power cuts", number, directory, most).iterator(); words.hasNext(); ) {
            Map<String, byte[]> files = new TreeMap<>();
            for (int n = Integer.parseInt(words.next()); n > 0; n--) {
                files.put(words.next(), words.next().getBytes(StandardCharsets.ISO_8859_1));
            }
            found.add(files);
        }
        return found;
    }

    /** Places a file on the disk before anything runs. */
    public void writeFile(String path, byte[] contents) {
        world.ask("put", number, path, new String(contents, StandardCharsets.ISO_8859_1));
    }

    /**
     * Moves this machine's clocks forward, the monotonic clock and the wall clock. No thread runs and no other machine's clocks
     * move. Everything that falls due in between is due at once, as after a pause of a virtual machine;
     * {@link World#advanceTime} stops at each instead.
     *
     * @throws IllegalArgumentException if the time is negative: the monotonic clock never goes back
     */
    public void advanceClock(Duration time) {
        if (time.isNegative()) {
            throw new IllegalArgumentException("the monotonic clock never goes back; shiftWallClock moves the wall clock alone");
        }
        world.ask("tick", number, time.toNanos());
    }

    /** Moves the wall clock alone, forward or back. */
    public void shiftWallClock(Duration by) {
        world.step("set " + number + "/" + by.toNanos());
    }

    /** Sets the wall clock to a time. */
    public void setWallClock(Instant time) {
        world.ask("set wall clock", number, time);
    }

    /** The machine's IPv4 address, for example {@code "10.0.0.1"}. */
    public String address() {
        return world.ask("address", number).get(0);
    }

    /** The IPv6 address other machines reach this one at, for example {@code "fd00::1"}; empty without IPv6. */
    public Optional<String> ipv6Address() {
        return world.ask("ipv6 address", number).stream().findFirst();
    }

    /** Changes the number of processors the machine's programs see from now on, like changing a running container's limit. */
    public void setProcessors(int count) {
        world.step("processors " + number + "/" + count);
    }

    /**
     * Limits free disk space to the given number of 4096-byte pages. On Linux, a write that finds room for only
     * part of its bytes writes that part, and the next write fails; on macOS and Windows, a write that does not fit writes
     * nothing. Values below 0 restore unlimited space.
     */
    public void limitDiskSpace(long pages) {
        world.step("disk-space " + number + "/" + pages);
    }

    /**
     * Sets how long each call takes that waits for the machine's drive: {@code FileChannel.force}, {@code FileDescriptor.sync},
     * {@code MappedByteBuffer.force}, and writes to a file opened with {@code SYNC} or {@code DSYNC}. Other reads and writes
     * use the page cache and take no time. The data is safe on the drive only when the call returns. It stays after a power
     * failure; zero removes it.
     */
    public void setDiskLatency(Duration latency) {
        world.step("disk-latency " + number + "/" + latency.toNanos());
    }

    /** Returns the latency that {@link #setDiskLatency} has set. */
    public Duration diskLatency() {
        return Duration.ofNanos(Long.parseLong(world.ask("disk latency", number).get(0)));
    }

    /**
     * Limits how much data the machine's drive writes per second. A call that waits for the drive ({@link #setDiskLatency}) then
     * also takes the time to write its data: for {@code FileChannel.force} the file's dirty pages, for a file opened with {@code SYNC}
     * the bytes of the write. The calls share the drive and are served one after another, so a small {@code force} waits for a large
     * one that began before it. Dirty pages are known only on a disk with the rules of a file system, such as {@code disk("ext4")}.
     *
     * @param bytesPerSecond zero removes the limit
     */
    public void limitDiskBandwidth(long bytesPerSecond) {
        world.step("disk-bandwidth " + number + "/" + bytesPerSecond);
    }

    /** Returns the limit that {@link #limitDiskBandwidth} has set, in bytes per second. Empty without a limit. */
    public OptionalLong diskBandwidth() {
        long limit = Long.parseLong(world.ask("disk latency", number).get(1));
        return limit == 0 ? OptionalLong.empty() : OptionalLong.of(limit);
    }

    /** Returns the machine's processor cycles, monotonic clock and wall clock. */
    public ClockState clock() {
        long[] all = world.ask("clock", number).stream().mapToLong(Long::parseLong).toArray();
        return new ClockState(all[0], all[1], all[2], Duration.ofNanos(all[3]), Instant.EPOCH.plusNanos(all[4]));
    }

    /** Flushes all pending stores to memory, so that all threads see them. */
    public void flushStores() {
        world.step("settle " + number);
    }

    /**
     * Limits how many files, sockets and pipes each process of the machine can have open, like {@code ulimit -n}. At the
     * limit, opening another fails with "Too many open files"; on Windows, a file fails with "The system cannot open the
     * file". A limit below what is already open closes nothing. It stays after a power failure. Values below 0 restore the
     * usual limit of 1024.
     */
    public void limitOpenFiles(int count) {
        world.step("open-files " + number + "/" + count);
    }

    /**
     * Sets what happens from now on with the memory outside the heap of the machine's JVMs. A new world has {@code false} for
     * all three.
     *
     * @param goesOn after a wrong access or a wrong free the run goes on where it can, and {@link #nativeMemoryErrors} has the
     *     error; otherwise {@link NativeMemoryException} is thrown
     * @param reuseAddresses an allocation gets the block that was freed last, if it had about the same size, with the bytes it
     *     still holds; otherwise no address is ever given out twice
     * @param uninitializedReads reading a byte that nobody has written since it was allocated is an error, too
     */
    public void checkNativeMemory(boolean goesOn, boolean reuseAddresses, boolean uninitializedReads) {
        int number = (goesOn ? 1 : 0) + (reuseAddresses ? 2 : 0) + (uninitializedReads ? 4 : 0);
        world.step("native-memory " + this.number + "/" + number);
    }

    /**
     * Flips one bit (0 to 7) of a byte of a file on the machine's drive, as when stored data decays. No program wrote it:
     * every later read returns the changed byte, and it survives a power failure. Works on a disk where every write is
     * durable at once, and on ext4 for a byte whose page is not waiting to be written.
     *
     * @throws IllegalStateException if the byte cannot be changed
     */
    public void flipBit(String path, long at, int bit) {
        List<String> file = world.ask("file-number", number, path);
        if (file.isEmpty()) {
            throw new IllegalStateException(path + " is not a file on the disk of machine " + number);
        }
        world.step("rot " + number + "/" + file.get(0) + "/" + at + "/" + bit);
    }

    /** Simulates a power failure and restarts the machine with what its disk kept. */
    public void failPower() {
        world.step("power " + number);
    }

    /**
     * Simulates a power failure and restarts the machine, keeping these files in the directory (one of the outcomes
     * from {@link #afterPowerCuts}).
     */
    public void failPower(String directory, Map<String, byte[]> files) {
        failPower();
        List<Object> words = new ArrayList<>(List.of(number, directory));
        files.forEach((path, contents) -> words.addAll(List.of(path, new String(contents, StandardCharsets.ISO_8859_1))));
        world.ask("replace", words.toArray());
    }

    /** Returns a human-readable state of a component. See {@link World#components} for component names. */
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
