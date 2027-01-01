package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;

/** Common base for a machine's first process and any other process. */
abstract class AbstractProcess {
    final World world;
    /** Machine and process, as in {@code 0/1}. */
    final String id;

    AbstractProcess(World world, String id) {
        this.world = world;
        this.id = id;
    }

    private boolean owns(EmulatedThread t) {
        return t.id().startsWith(id + "/");
    }

    /** Returns this process's threads that are not gone. */
    List<EmulatedThread> ownThreads() {
        return world.threads().stream().filter(this::owns).toList();
    }

    /**
     * The virtual threads of the JVM that were started and have not ended, oldest first, with those that no carrier runs.
     * {@code threads()} returns only the platform threads, among them the carriers.
     */
    public List<VirtualThread> virtualThreads() {
        List<String> words = world.ask("virtual threads", id);
        EmulatedProcess process = new EmulatedProcess(world, id);
        List<VirtualThread> all = new ArrayList<>();
        for (int i = 0; i + 4 < words.size(); i += 5) {
            all.add(new VirtualThread(new EmulatedObject(process, Long.parseLong(words.get(i))), words.get(i + 1),
                    Thread.State.valueOf(words.get(i + 2)), Optional.of(words.get(i + 3)).filter(o -> !o.isEmpty()),
                    Optional.of(words.get(i + 4)).filter(t -> !t.isEmpty()).map(t -> new EmulatedThread(world, t))));
        }
        return all;
    }

    public EmulatedThread main() {
        return new EmulatedThread(world, id + "/0");
    }

    /**
     * Returns the thread with this name among those that have begun and are not gone. For a thread that has not begun
     * yet, see {@link #begin}.
     *
     * @throws IllegalArgumentException if several threads have this name; {@code threads()} returns them, oldest first
     */
    public EmulatedThread thread(String name) {
        List<EmulatedThread> found = ownThreads().stream().filter(t -> t.name().equals(Optional.of(name))).toList();
        if (found.size() > 1) {
            throw new IllegalArgumentException("there are " + found.size() + " threads " + name + " on " + this);
        }
        return found.stream().findFirst().orElseThrow(
            () -> new NotReachedException("there is no thread " + name + " now on " + this));
    }

    /**
     * Returns the thread with this name at its very beginning. If it has not started yet, all threads except the held
     * ones continue until it begins.
     */
    public EmulatedThread begin(String name, EmulatedThread... held) {
        return begin(List.of(name), held).get(0);
    }

    /**
     * Returns the threads with these names, each at its very beginning and held there until all have begun, in whatever
     * order they begin.
     */
    public List<EmulatedThread> beginAll(String... names) {
        return begin(List.of(names));
    }

    private List<EmulatedThread> begin(List<String> names, EmulatedThread... held) {
        Map<String, EmulatedThread> found = new HashMap<>();
        List<String> before = ownThreads().stream().flatMap(t -> t.name().stream()).filter(names::contains).toList();
        for (EmulatedThread t : ownThreads()) {
            t.name().filter(names::contains).filter(n -> t.isAt(Point.begins())).ifPresent(n -> found.putIfAbsent(n, t));
        }
        while (!found.keySet().containsAll(names)) {
            World.Run run = world.run().hold(held).hold(found.values().toArray(EmulatedThread[]::new));
            names.stream().filter(n -> !found.containsKey(n)).forEach(n -> run.until(Point.begins(n)));
            Ended ended = run.go();
            if (ended.thread().isPresent() && !owns(ended.at())) {
                // Another's thread of that name: it goes on.
                ended.at().step();
                continue;
            }
            if (ended.thread().isEmpty()) {
                throw new NotReachedException("not all of " + names + " started on " + this + ": " + ended
                    + (before.isEmpty() ? "" : "; started earlier (`thread` returns them): " + before));
            }
            found.put(ended.at().name().get(), ended.at());
        }
        return names.stream().map(found::get).toList();
    }

    /**
     * HotSpot's C2 compiles a method ({@code Main.run}, or {@code Main.run(I)V} if there are several). Calls from now
     * on run that compiled code, which may have fewer loads and stores in another order. Paths the method has never
     * reached are left to the interpreter, so run it once beforehand.
     *
     * @param ways how each choice that C2 can make is handled, such as {@code "loop=1"}, or {@code "branch:Main.run=1"}
     *     for choices with this text; the last matching entry applies, and any unmatched choice uses way 0
     * @return the compilation number, then one line for each choice: what it was about, the way taken, out of how many,
     *     and where
     */
    public List<String> compile(String method, String... ways) {
        List<Object> words = new ArrayList<>(List.of(id, method));
        words.addAll(List.of(ways));
        return world.ask("compile", words.toArray());
    }

    /**
     * C1, HotSpot's quick compiler, compiles a method. Calls from now on run that compiled code. It preserves the order
     * of loads and stores and leaves no choices. However, a load can read what the thread itself previously stored in
     * that field, even if an intervening volatile load shows that another thread stored a newer value (JDK-8391181).
     */
    public void compileC1(String method) {
        world.ask("compile quickly", id, method);
    }

    /**
     * Returns the instructions for which the method's last compiled code has no code, each as one line with the reason, the
     * place, and the instruction. {@code unresolved}: the compiler does not know the class, field, or method
     * that it names: C2 if it has not run yet, C1 if the class is not loaded. {@code branch never taken}: a {@code branch} choice said so. A thread that reaches one continues in the
     * interpreter; C1's code first resolves what it names. Empty if the whole method is compiled.
     */
    public List<String> uncompiled(String method) {
        return world.ask("uncompiled", id, method);
    }

    /** Discards the method's compiled code. Threads in it leave it at their next poll or return. */
    public void discardCode(String method) {
        if (!world.truth("discard", id, method)) {
            throw new IllegalStateException("no compiled code for " + method);
        }
    }

    /**
     * Returns the JDK methods for which HotSpot has its own code implemented here, keyed by HotSpot's option names, and
     * how each is handled: {@code element}, {@code word}, {@code whole}, {@code vector} or {@code off}. On OpenJ9 also
     * {@code compiled}: compiled code runs OpenJ9's own code, and the interpreter the JDK's Java code.
     */
    public Map<String, String> intrinsics() {
        Map<String, String> all = new TreeMap<>();
        for (String i : world.ask("intrinsics", id)) {
            int at = i.indexOf(':');
            all.put(i.substring(0, at), i.substring(at + 1));
        }
        return all;
    }

    /**
     * Enables or disables HotSpot's own code for a JDK method from the next call onward. When off, the JDK's Java code
     * runs instead, doing the same work in many more steps. All are on initially. To disable one from the start, pass
     * HotSpot's option to the machine: {@code options("-XX:-UseSHA256Intrinsics")}. On OpenJ9, only those that OpenJ9
     * has are on initially, most of them for calls from compiled code only.
     *
     * @param name one of {@link #intrinsics}, a method such as {@code sun.security.provider.SHA2.implCompress0}, or
     *     {@code all}
     */
    public void intrinsic(String name, boolean on) {
        intrinsic(name, on ? "element" : "off");
    }

    /**
     * Configures HotSpot's own code for a JDK method, specifying how much of an array is taken in one step:
     * {@code element}, or for the sums of {@code java.util.zip} also {@code word} (as many bytes as HotSpot's code
     * takes with one instruction and processors do at once) and {@code whole} (all of it, so no other thread runs in
     * between). {@code off} uses the JDK's Java code.
     */
    public void intrinsic(String name, String steps) {
        world.step("intrinsic " + id + "/" + name + "/" + steps);
    }

    /**
     * When on, each load and store happens immediately and for all threads from now on, as if one processor executed
     * one operation after another; when off, they behave as the machine's processor does. That is one of the orders
     * every processor allows, and the quickest to run: nothing waits, and no old value can be seen. Both modes begin
     * with all stores in memory.
     */
    public void sequentiallyConsistent(boolean on) {
        world.step("order " + id + "/" + (on ? "plain" : "own"));
    }

    /**
     * For a part of a run that is not under test, such as a server's start:
     *
     * <pre>{@code
     * try (var quick = machine.fastForward()) {
     *     world.run().until(Point.outputs("ready")).go();
     * }
     * }</pre>
     *
     * Until closed, loads and stores happen in order ({@link #sequentiallyConsistent}), and every intrinsic that
     * can takes arrays whole. Threads still take turns, and everything that happens can happen on a real JVM. What is
     * omitted are orders that another run on a real JVM could take. Afterwards, everything is restored to how it was
     * before.
     */
    public Quick fastForward() {
        Map<String, String> before = intrinsics();
        boolean wasInOrder = world.truth("in-order", id);
        sequentiallyConsistent(true);
        intrinsic("all", "whole");
        return () -> {
            intrinsics().forEach((name, steps) -> {
                if (!steps.equals(before.get(name))) {
                    intrinsic(name, before.get(name));
                }
            });
            sequentiallyConsistent(wasInOrder);
        };
    }

    /** A part of a run that {@link #fastForward} began. */
    public interface Quick extends AutoCloseable {
        @Override
        void close();
    }

    /** Returns the instructions of the method, each with its number in the class file, which a point can take. */
    public List<Instruction> disassemble(String method) {
        List<String> found = world.ask("disassemble", id, method);
        List<Instruction> all = new ArrayList<>();
        for (int i = 0; i < found.size(); i += 4) {
            String line = found.get(i + 2);
            all.add(new Instruction(Integer.parseInt(found.get(i)), Integer.parseInt(found.get(i + 1)),
                    line.isEmpty() ? OptionalInt.empty() : OptionalInt.of(Integer.parseInt(line)), found.get(i + 3)));
        }
        return List.copyOf(all);
    }

    /** Returns a human-readable listing of the method's instructions and all compiled code for it. */
    public String code(String method) {
        return world.ask("code", id, method).get(0);
    }

    /** Returns the status the program ended with, or empty if it has not ended. */
    public OptionalInt status() {
        List<String> found = world.ask("status", id);
        return found.isEmpty() ? OptionalInt.empty() : OptionalInt.of(Integer.parseInt(found.get(0)));
    }

    /**
     * Returns the current value of the static field {@code Class.field} in memory, using the types of
     * {@link EmulatedObject#get}.
     */
    public Object staticField(String name) {
        List<String> found = world.ask("static", id, name);
        if (found.isEmpty()) {
            throw new IllegalArgumentException("no static field " + name + ", or its class is not loaded yet");
        }
        return value(found.get(0), found.get(1));
    }

    /**
     * Returns the static field {@code Class.field} as it is in memory, and as each thread sees it: what its next load may return, and
     * which of its own stores no other thread can see yet. They differ with {@code x86}, {@code arm} and {@code power} memory.
     */
    public Views views(String staticField) {
        return views(staticField, 0);
    }

    /** The same of a field of an object, or of an element of an array: {@code views(array, "3")}. */
    public Views views(EmulatedObject object, String part) {
        return views(part, object.address());
    }

    private Views views(String name, long object) {
        List<String> found = world.ask("views", id, name, object);
        if (found.isEmpty()) {
            throw new IllegalArgumentException("no field or element " + name + ", or its class is not loaded yet");
        }
        return viewsIn(found);
    }

    /**
     * Returns the views of every field and element that the threads may see differently now, by address: a thread has a store to it
     * that others cannot see yet, or may still load an older value. Always empty with {@code plain} memory.
     */
    public List<Views> pendingViews() {
        return pendingViews(Integer.MAX_VALUE, true);
    }

    /**
     * Returns at most so many of what {@code pendingViews()} does: those with the highest addresses, which belong to the newest objects. A large
     * program has hundreds of thousands of them, since the JVM's own threads have loaded little.
     *
     * @param includeJdk false leaves out fields of the JDK's classes, and elements of byte arrays and of arrays of those classes
     */
    public List<Views> pendingViews(int limit, boolean includeJdk) {
        List<String> words = world.ask("pending views", id, limit, includeJdk);
        List<Views> all = new ArrayList<>();
        for (int i = 0; i < words.size();) {
            int end = i + 1 + Integer.parseInt(words.get(i));
            all.add(viewsIn(words.subList(i + 1, end)));
            i = end;
        }
        return all;
    }

    private Views viewsIn(List<String> words) {
        List<Views.View> threads = new ArrayList<>();
        for (int i = 5; i < words.size();) {
            int loads = Integer.parseInt(words.get(i + 1)), stores = Integer.parseInt(words.get(i + 2));
            List<Object> values = new ArrayList<>();
            for (int v = i + 3; v < i + 3 + 2 * (loads + stores); v += 2) {
                values.add(words.get(v).isEmpty() ? Views.UNKNOWN : value(words.get(v), words.get(v + 1)));
            }
            threads.add(new Views.View(new EmulatedThread(world, words.get(i)),
                    Collections.unmodifiableList(values.subList(0, loads)),
                    Collections.unmodifiableList(values.subList(loads, loads + stores))));
            i += 3 + 2 * (loads + stores);
        }
        return new Views(words.get(0), Long.parseLong(words.get(1)), Boolean.parseBoolean(words.get(2)),
                value(words.get(3), words.get(4)), List.copyOf(threads));
    }

    /** Returns the address of the static field {@code Class.field}, for {@link World#lastWriter}. */
    public long addressOf(String staticField) {
        return address(world.ask("address", id, staticField), staticField);
    }

    /** Returns the address of a field of an object by its name, or of an element of an array by its number. */
    public long addressOf(EmulatedObject of, String part) {
        return address(world.ask("address", id, part, of.address()), of + ", " + part);
    }

    private static long address(List<String> found, String what) {
        if (found.isEmpty()) {
            throw new IllegalArgumentException("no value for " + what);
        }
        return Long.parseLong(found.get(0));
    }

    /** Returns the object referenced by a static field. */
    public EmulatedObject object(String staticField) {
        return (EmulatedObject) staticField(staticField);
    }

    /**
     * Returns the places in memory that refer to an object: static fields, fields, and elements, by name, such as
     * {@code Till.first}, {@code Node@4096.next}, or {@code Object[3]@4096[1]}. The oldest object's come first, up to
     * {@code limit}. References in a thread's local variables, or in stores that have not reached memory, are not included.
     */
    public List<String> referencesTo(EmulatedObject object, int limit) {
        return world.ask("references", id, object.address(), limit);
    }

    /**
     * The live blocks of memory outside the heap, by address: those of {@code Unsafe.allocateMemory}, and so of direct buffers
     * and arenas, then the mapped files. The JDK has some of its own.
     */
    public List<NativeBlock> nativeBlocks() {
        List<String> found = world.ask("native blocks", id);
        List<NativeBlock> blocks = new ArrayList<>();
        for (int i = 0; i < found.size(); i += 5) {
            List<String> calls = found.get(i + 4).isEmpty() ? List.of() : List.of(found.get(i + 4).split("\n"));
            blocks.add(new NativeBlock(Long.parseLong(found.get(i)), Long.parseLong(found.get(i + 1)),
                    Boolean.parseBoolean(found.get(i + 2)), found.get(i + 3), calls));
        }
        return List.copyOf(blocks);
    }

    /**
     * Returns the bytes at an address, such as a {@link NativeBlock#address}, as they are in memory. Stores that have not
     * reached memory are not included. Bytes that nothing has stored to are 0.
     */
    public byte[] readMemory(long address, int size) {
        return world.ask("read memory", id, address, size).get(0).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /** The processor architecture as {@code os.arch} names it, such as {@code amd64} or {@code aarch64}. */
    public String architecture() {
        return world.ask("architecture", id).get(0);
    }

    /** The memory model, such as {@code x86} or {@code arm}. */
    public String memoryModel() {
        return world.ask("architecture", id).get(1);
    }

    /** What the program did wrong with native memory so far, oldest first. See {@link Machine#checkNativeMemory}. */
    public List<String> nativeMemoryErrors() {
        return world.ask("native errors", id);
    }

    /** What is at an address: null for 0, a String, or an EmulatedObject. */
    public Object objectAt(long address) {
        return value("reference", Long.toString(address));
    }

    /**
     * A library with native code that this process can load, whose native methods and C functions are functions of the test. Make it
     * before the program loads it. The name is the one given to {@code System.loadLibrary}, or the file name given to
     * {@code System.load} or {@code SymbolLookup.libraryLookup}, without its directory. {@code *} stands for anything, for
     * programs that unpack a library to a file with a random name: {@code "*store*"}. The name {@code c} adds functions to
     * the C library, or replaces those that are built in.
     */
    public NativeLibrary nativeLibrary(String name) {
        NativeLibrary library = new NativeLibrary(name);
        world.add(id, library);
        return library;
    }

    /** A value from the library's answer, using the types of {@link EmulatedObject#get}. */
    Object value(String kind, String text) {
        switch (kind) {
            case "truth":
                return Boolean.valueOf(text);
            case "char":
                return (char) Integer.parseInt(text);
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
        HeapEntry found = heapEntry(address);
        return found.kind() == HeapEntry.Kind.TEXT
            ? found.values().get(0)
            : new EmulatedObject(new EmulatedProcess(world, id), address);
    }

    HeapEntry heapEntry(long address) {
        return heapEntry(address, 0, 0);
    }

    /** Of an array, with its elements from {@code start} up to {@code end}. */
    HeapEntry heapEntry(long address, int start, int end) {
        List<String> found = world.ask("thing", id, address, start, end);
        if (found.isEmpty()) {
            throw new IllegalArgumentException("there is no object at " + address);
        }
        return HeapEntry.parse(found);
    }

    /**
     * What keeps an object from being collected: the shortest chain of references from a root to it. Each line is one
     * holder, such as a static field, a local, a field, an array element, or a class loader; the last line is the object. Empty if
     * a collection can take it. Weak references do not count; soft references do.
     */
    public List<String> gcRootPath(EmulatedObject object) {
        return world.ask("gc root path", id, object.address());
    }

    /** Runs the garbage collector to reclaim unreachable objects. Requires {@link Machine.Settings#autoCollect}. */
    public void collect() {
        world.step("collect " + id);
    }
}
