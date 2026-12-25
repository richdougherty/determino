package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.Unmodelled;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.gc.Collector;
import nz.rd.determino.interp.jit.AccessCode;
import nz.rd.determino.interp.jit.MonitorCode;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import nz.rd.determino.interp.os.Os;
import nz.rd.determino.interp.sched.Chooser;
import nz.rd.determino.interp.sched.Places;
import nz.rd.determino.interp.sched.Promises;
import nz.rd.determino.interp.sched.Sleep;
import nz.rd.determino.interp.sched.Sleep.Footprint;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;

/**
 * One run's machine: the layers put together. Classes come from {@link ClassSource}; {@link Interp} steps bytecode;
 * each access goes through the JIT's {@link AccessCode} to the processor's {@link Memory}; this class is the runtime
 * between them (threads, monitors, parking, class initialization); {@link Natives} binds the JDK's native methods to
 * models; {@link Os} and {@link Collector} are the world outside. Every choice is the {@link Chooser}'s.
 */
public final class Machine {
    public final Platform platform;
    public final ClassSource source;
    public final Chooser chooser;
    public final Memory mem;
    /** What the platform's compiler knows of plain fields (jit.Knows), or null: set when the run starts, from {@link #compile}. */
    public nz.rd.determino.interp.jit.Knows knows;
    /** How many branches on unfinished loads each thread may predict in a run (see Interp.settled): a bound on the search. */
    public int predictions = Integer.getInteger("interp.predictions", 1);
    /** Whether compiled code uses what its compiler knows (jit.Knows): "choice" (each place in the code, once), "always", "never". */
    public String compile = System.getProperty("interp.compile", "choice");
    public final AccessCode access;
    /** What the platform's code takes of a thread's stack (jit.StackUse). */
    final nz.rd.determino.interp.jit.StackUse stackUse;
    public final Os os;
    public final Collector collector;
    /** What may happen besides the program's steps. Set before the run. */
    public nz.rd.determino.interp.World world = nz.rd.determino.interp.World.CALM;
    final Events events = new Events(this);
    /** The machine that was started after this one's power failed, if one was. */
    public Machine after;
    /** The power failed and the program has no recover(): the run's outcome is that. */
    public boolean crashed;
    public final Places places;
    final nz.rd.determino.interp.jit.MonitorCode monitors;
    final nz.rd.determino.interp.jit.CopyCode copies;
    final Natives natives = new Natives(this);
    final Interp interp = new Interp(this);
    final Indy indy = new Indy(this);

    final Map<String, Klass> klasses = new HashMap<>();
    final Map<String, Obj> interned = new HashMap<>();
    /** If set, the search goes by states seen and not by sleep sets. */
    public SeenStates seen;
    /** Whether a search leaves out a step that would only repeat a run already made (sched.Sleep). See Referee.sleepSets. */
    public boolean sleepSets = true;
    public final List<GuestThread> threads = new ArrayList<>();
    /** Natives and models met, with how often: the boundary this run touched. */
    public final Map<String, Integer> modelsMet = new TreeMap<>();
    public final StringBuilder stdout = new StringBuilder();
    /** What a machine-kept thing ({@link Obj#vmData}) holds of the heap: the collector follows it. */
    interface Holds {
        void refs(java.util.Collection<Object> into);
    }
    /** Objects the machine itself keeps alive (the method types and call-site targets it has linked). */
    final List<Object> held = new ArrayList<>();
    InvokeNatives invoke;
    /** Where each exception was made: for the machine's reports only; the program can't see it. */
    final Map<Ref, String> thrownAt = new java.util.IdentityHashMap<>();
    static final boolean DEBUG = Boolean.getBoolean("interp.sleep");
    public final StringBuilder debug = new StringBuilder();
    boolean concurrent;
    public long steps;
    public long maxSteps = 200_000_000L;
    /** The same for steps that are scheduled: a thread that goes round reading what another writes makes one each time, and they cost more. */
    public long maxTurns = Long.MAX_VALUE;
    long turns;
    /**
     * So many turns after a wait with a time limit began, it may end beside a thread that only counts, whatever the
     * limit: else a loop that counts would be cut beside a long sleep. A number of its own and no part of
     * {@link #maxTurns}, which differs from run to run of a search: a run told again would let time pass elsewhere.
     * Once time has passed so in a run, {@link Laps#VERY_LONG} times at one place are enough.
     */
    public long countingTurns = 10_000;
    int identityHashes = 1;
    /**
     * What the program's method returned, once it has: the run's outcome. Other threads may still run then, and two
     * states that differ only in this come to different outcomes, so it is part of the state ({@link MachineState}).
     */
    Object result;
    /** The thread whose turn it is. */
    GuestThread inHand;
    /** Fields and arrays that threads share without an order Java would keep, as this run met them: see {@link Unordered}. */
    public final java.util.Set<String> unordered = new java.util.TreeSet<>();
    /** How much longer than the first wait another may last and still end with it, in nanoseconds: see {@link #timePasses}. */
    public long wakeSlack;

    /**
     * Three things all threads share that are no field, as places: the clock (whoever reads it moves it on), the
     * counter of identity hashes (index 0; whoever first asks for an object's hash takes the next) with whether each
     * object has one (an index for each object, {@link #hashOf}), and the table of interned strings (an index for
     * each text). Nothing is ever stored in the cells: they are names.
     */
    private final Loc.Cell clockPlace = cell(Places.CLOCK), hashPlace = cell(Places.IDENTITY_HASHES), internPlace = cell(Places.INTERNED_STRINGS);

    private static Loc.Cell cell(long id) {
        Loc.Cell c = new Loc.Cell();
        c.id = id;
        return c;
    }

    /** Whether the thread may now read the clock: each reading is later than the one before, whoever made that. */
    boolean mayReadClock(GuestThread t) {
        return visible(t, clockPlace, 0, true);
    }

    private static int hashOf(Ref r) {
        return 1 + (Long.hashCode(r.id) & 0x3fffffff);
    }

    /**
     * Whether the thread may now ask for the object's identity hash. An object without one is given the next from a
     * counter, so the order of two threads' first askings shows in the numbers, whatever the objects: that writes
     * the counter's place and the object's. Finding the hash given reads the object's place: who gave it came first.
     */
    boolean mayTakeHash(GuestThread t, Ref r) {
        Loc its = new Loc(hashPlace, hashOf(r));
        // Stopped to take one, and another thread has given the object its hash meanwhile: the step is still that one.
        boolean takes = r.hash == 0 || (t.granted && t.next != null && t.next.touches(Places.IDENTITY_HASHES, 0));
        return takes ? visible(t, List.of(new Loc(hashPlace, 0), its), true) : visible(t, hashPlace, its.index, false);
    }

    /**
     * Whether the thread may now use the table of interned strings for this text. Whose object the table keeps is up
     * to who comes first. A constant's use counts as a read (two of them give the same object in either order), and
     * only once some run has had a thread intern a string of its own ({@code Places.interns}).
     */
    boolean mayIntern(GuestThread t, String text, boolean constant) {
        if (!concurrent) {
            return true;
        }
        if (!constant) {
            places.someInterns();
        }
        return (constant && !places.interns()) || visible(t, internPlace, text.hashCode() & Integer.MAX_VALUE, !constant);
    }

    /**
     * Somebody who looks on: called before each scheduled step with the steps that could come next, and once at the end
     * with none. The machine stands between two steps then. What it throws ends the run there, the machine as it is.
     */
    public interface Watch {
        void before(Machine vm, java.util.function.Supplier<List<Look.Option>> options);

        /** The one and then the other; either may be null. */
        static Watch both(Watch a, Watch b) {
            if (a == null || b == null) {
                return a == null ? b : a;
            }
            return new Watch() {
                @Override
                public void before(Machine vm, java.util.function.Supplier<List<Look.Option>> options) {
                    a.before(vm, options);
                    b.before(vm, options);
                }

                @Override
                public void after(Machine vm) {
                    a.after(vm);
                    b.after(vm);
                }
            };
        }

        /** The step is done, and nothing else yet: stores that no other thread can see may still go to memory before the next. */
        default void after(Machine vm) {}
    }

    /** What a {@link Watch} throws to end the run; the message is the run's outcome. */
    public static final class Ended extends RuntimeException {
        public Ended(String outcome) {
            super(outcome, null, false, false);
        }
    }

    public Watch watch;
    /** In place of a thread, for {@link #stopsEverywhere}: all of them, with what their processors and the JVM do for them. */
    public static final int EVERY = -1;
    /** Whether each access of this thread is to be a step now, at whatever place: for a script that has yet to say where it stops. Null: none. */
    public java.util.function.IntPredicate stopsEverywhere;
    /** Whether what can happen to the world is offered at every point, not only where it could make a difference: for a script, and for a run made again. */
    public boolean everyOffer;

    /** What the program's method is given: numbers, characters, booleans, Strings, nulls. They are made anew in this machine. */
    public List<Object> arguments = List.of();

    private Object fromOutside(GuestThread t, Object v, String desc) {
        if (v == null) {
            return null;
        }
        if (v instanceof String s) {
            return string(t, s);
        }
        Object raw = v instanceof Boolean b ? (Object) (b ? 1 : 0) : v instanceof Character c ? (Object) (int) c : v instanceof Byte || v instanceof Short ? (Object) ((Number) v).intValue() : v;
        if (desc.length() == 1) {
            return raw;
        }
        if (!(v instanceof Number || v instanceof Boolean || v instanceof Character) || !v.getClass().getName().startsWith("java.lang.")) {
            throw new IllegalArgumentException("can't be given to a program yet: a " + v.getClass().getName());
        }
        Obj boxed = newObject(t, klass(v.getClass().getName().replace('.', '/')));
        setField(boxed, "value", raw);
        return boxed;
    }

    public Machine(Platform platform, ClassSource source, Chooser chooser, Places places) {
        this(platform, source, chooser, places, Os.of(platform.os()));
    }

    /** A machine on an operating system that exists already: the next start after a power failure, with that disk and clock. */
    public Machine(Platform platform, ClassSource source, Chooser chooser, Places places, Os os) {
        this.platform = platform;
        this.source = source;
        this.chooser = chooser;
        this.mem = Memory.of(platform.arch(), chooser);
        this.access = events.laps.listening(AccessCode.of(platform, mem, chooser));
        if (mem instanceof nz.rd.determino.interp.cpu.Sequential s) {
            s.ask(new Unordered(this));
        }
        this.monitors = new MonitorCode(platform, mem);
        this.copies = new nz.rd.determino.interp.jit.CopyCode(platform);
        this.stackUse = nz.rd.determino.interp.jit.StackUse.of(platform);
        this.os = os;
        os.programFiles(source::resources, source::hasDirectory);
        natives.systemIsKnown();
        this.collector = new Collector(this);
        this.places = places;
        places.readsOrder(mem.readsOrder());
        mem.unshared(loc -> !places.loud(loc.base, loc.index));
        mem.tell((thread, loc, value) -> {
            if (places.loud(loc.base, loc.index)) {
                promises.made(new Promises.Store(threads.get(thread).stableId, Places.holderId(loc.base), loc.index, named(value)));
            }
        });
    }

    /** The stores a search offers as promises; none for a single run. */
    public Promises promises = Promises.NONE;
    final Map<Long, Ref> refs = new HashMap<>();

    /** What holds places under this name (see Places.holderId), or null. */
    Loc.Holder named(long id) {
        for (Klass k : klasses.values()) {
            if (k.id == id) {
                return k;
            }
        }
        return refs.get(id);
    }

    /** A value as it is the same in every run: an object by its name. */
    private static Object named(Object value) {
        return value instanceof Ref r ? new Promises.Named(r.id) : value;
    }

    /**
     * The promises that can be made now: each store on offer whose thread is running and owes nothing at that place,
     * whose place is loud and exists in this run, and whose value does. (An object is promised only once it exists.)
     *
     * <p>A promise is offered only together with a thread's step that it must come before to matter, as one step
     * "promise, then that step". A promise changes nothing of its thread's and nothing that a step sees which neither
     * stores nor touches the promised place: made before such a step or after it, the run is the same. So a promise
     * can always be put off until the next step that is a store (stores are in one list: before or after differs), or
     * another thread's access to the place. Left out as pointless: before its own thread's store to that place (that
     * is the store itself), and before its own thread's read of it (P22). -Dinterp.promiseAnywhere=true offers each
     * promise alone at every point instead; PromisesTest holds the two against each other.
     */
    private void promiseActors(Sleep sleep, List<Long> actors, List<Footprint> footprints, List<Runnable> steps) {
        int threadActors = actors.size();
        for (Promises.Store s : promises.offered()) {
            GuestThread t = null;
            for (GuestThread g : threads) {
                t = g.stableId == s.thread() && g.alive() ? g : t;
            }
            Loc.Holder holder = refs.get(s.holder());
            for (Klass k : klasses.values()) {
                holder = k.id == s.holder() ? k : holder;
            }
            Object value = s.value() instanceof Promises.Named n ? refs.get(n.id()) : s.value();
            if (t == null || holder == null || (value == null && s.value() != null) || !places.loudId(s.holder(), s.index())) {
                continue;
            }
            Loc loc = new Loc(holder, s.index());
            if (mem.owes(t.id, loc)) {
                continue;
            }
            GuestThread promiser = t;
            Runnable promise = () -> {
                mem.promise(promiser.id, loc, value);
                Ledger.accounted(loc.base, loc.index, true);
                places.loudAccess(promiser, loc.base, loc.index, true);
            };
            long name = (2L << 60) ^ ((long) t.id << 48) ^ (s.hashCode() & 0xffffffffL);
            Footprint write = Footprint.of(s.holder(), s.index(), true);
            if (promiseAnywhere) {
                if (sleep == null || !sleep.asleep(name)) {
                    actors.add(name);
                    footprints.add(write.by(t.id, true));
                    steps.add(promise);
                }
                continue;
            }
            for (int i = 0; i < threadActors; i++) {
                Footprint f = footprints.get(i);
                boolean own = actors.get(i) == t.id;
                boolean touches = f.touches(s.holder(), s.index());
                boolean matters = f.all() || (own ? f.writes() && !touches : f.writes() || touches);
                long actor = name ^ ((actors.get(i) + 1) << 40);
                if (matters && (sleep == null || !sleep.asleep(actor))) {
                    Runnable then = steps.get(i);
                    actors.add(actor);
                    footprints.add(f.and(s.holder(), s.index(), true));
                    steps.add(() -> {
                        promise.run();
                        then.run();
                    });
                }
            }
        }
    }

    /** Offer each promise alone at every point, without the rule above: for checking the rule. */
    public boolean promiseAnywhere = Boolean.getBoolean("interp.promiseAnywhere");

    // ---- classes ----

    public Klass klass(String name) {
        Klass k = klasses.get(name);
        if (k == null) {
            k = load(name);
            klasses.put(name, k);
            if (name.startsWith("java/lang/invoke/MethodHandles") || name.equals("java/lang/invoke/VarHandle") || name.equals("java/lang/invoke/MethodHandleImpl$ArrayAccessor")) {
                k.init = Klass.Init.DONE; // the machine's own: see VarHandles
            }
            if (k.node != null) {
                for (String i : k.node.interfaces) {
                    k.interfaces.add(klass(i));
                }
                prepare(k);
                if (name.equals("jdk/internal/misc/UnsafeConstants")) {
                    platformFacts(k);
                } else if (name.equals("jdk/internal/misc/VM") && k.field("classFileMajorVersion") != null) { // a JVM's start sets it, from its java.class.version (JDK 21 has the field, 25 has not)
                    k.poke(k.field("classFileMajorVersion").slot, (int) Double.parseDouble(os.property("java.class.version")));
                }
            } else if (k.isArray()) {
                k.interfaces.add(klass("java/lang/Cloneable"));
                k.interfaces.add(klass("java/io/Serializable"));
            }
        }
        return k;
    }

    private static long klassId(String name) {
        return (1L << 62) | (name.hashCode() & 0xffffffffL);
    }

    private Klass load(String name) {
        if (name.startsWith("[")) {
            String c = name.substring(1);
            Klass component = switch (c.charAt(0)) {
                case 'L' -> klass(c.substring(1, c.length() - 1));
                case '[' -> klass(c);
                default -> primitive(c.charAt(0));
            };
            return new Klass(name, null, klass("java/lang/Object"), component, false, klassId(name));
        }
        ClassNode node = source.find(name);
        if (node == null) {
            throw new GuestError("java/lang/NoClassDefFoundError", name);
        }
        return new Klass(name, node, node.superName == null ? null : klass(node.superName), null, false, klassId(name));
    }

    /** A class made while the program runs, by the machine or by the program: its node is no other class's of that name. */
    Klass define(ClassNode node) {
        Klass k = new Klass(node.name, node, klass(node.superName), null, false, klassId(node.name));
        klasses.put(node.name, k);
        for (String i : node.interfaces) {
            k.interfaces.add(klass(i));
        }
        prepare(k);
        return k;
    }

    /** The class's file as it stands, or null for a class that has none (an array's, a primitive type's, one that the machine wrote). */
    nz.rd.determino.interp.classes.ClassFile file(Klass k) {
        return k.file != null ? k.file : k.node == null || k.node != source.find(k.name) ? null : source.file(k.name);
    }

    public Klass primitive(char desc) {
        String name = switch (desc) {
            case 'Z' -> "boolean";
            case 'B' -> "byte";
            case 'C' -> "char";
            case 'S' -> "short";
            case 'I' -> "int";
            case 'J' -> "long";
            case 'F' -> "float";
            case 'D' -> "double";
            case 'V' -> "void";
            default -> throw new IllegalArgumentException("" + desc);
        };
        return klasses.computeIfAbsent(name, n -> new Klass(n, null, null, null, true, klassId(n)));
    }

    public Klass klassOfDescriptor(String desc) {
        return switch (desc.charAt(0)) {
            case 'L' -> klass(desc.substring(1, desc.length() - 1));
            case '[' -> klass(desc);
            default -> primitive(desc.charAt(0));
        };
    }

    public Klass arrayOf(Klass component) {
        if (component.primitive) {
            return klass("[" + switch (component.name) {
                case "boolean" -> "Z";
                case "byte" -> "B";
                case "char" -> "C";
                case "short" -> "S";
                case "int" -> "I";
                case "long" -> "J";
                case "float" -> "F";
                default -> "D";
            });
        }
        return klass(component.isArray() ? "[" + component.name : "[L" + component.name + ";");
    }

    /** Static fields with a constant in the class file have it from the start (JVMS 5.4.2, 5.5 step 6). */
    private void prepare(Klass k) {
        for (FieldNode f : k.node.fields) {
            if (f.value != null && (f.access & Opcodes.ACC_STATIC) != 0) {
                Object v = f.value instanceof String s ? intern(s) : f.value;
                k.statics[k.fields.get(f.name).slot] = v;
            }
        }
    }

    public Obj mirror(Klass k) {
        if (k.mirror == null) {
            Klass c = klass("java/lang/Class");
            k.mirror = new Obj(c, k.id ^ (1L << 61));
            k.mirror.vmData = k;
            if (k.isArray()) {
                setField(k.mirror, "componentType", mirror(k.component));
            }
        }
        return k.mirror;
    }

    /**
     * Whether {@code k} is ready for {@code t} to use. If not, its initializer (and its supers') is now on the
     * thread's stack, or the thread waits for another thread's, or it must first be scheduled: the thread's
     * instruction is done again afterwards (JLS 12.4.2; the spec's java-class-init.md).
     *
     * <p>How far a class's initialization is, is something threads share: who begins it, who finds it under way and
     * waits, who finds it done. So it is a place of the class ({@link Places#INITIALIZATION}), quiet until a run
     * shows two threads to race on it like any other: beginning and ending it write the place, finding it under way,
     * done or failed reads it. Left without a place, the order of two threads' first uses of a class went with the
     * steps before them, and searches lost who initializes a class, and two initializers that wait for each other.
     */
    boolean ensureInit(GuestThread t, Klass k) {
        if (k.earlyUnused) {
            early.used(k);
        }
        return knownReady(t, k) || (mayTouchInit(t, k) && init(t, k));
    }

    /**
     * As {@link #ensureInit}, for a caller that can't do its instruction again: the class of an exception that the
     * machine throws. The place is touched, for the search's clocks, but the thread is not stopped before it.
     */
    void initNow(GuestThread t, Klass k) {
        if (concurrent && !knownReady(t, k)) {
            touch(t, k, Places.INITIALIZATION, k.init == Klass.Init.NOT);
        }
        init(t, k);
    }

    /** Whether the thread has nothing to find out about the class's initialization: no access to its place. */
    private static boolean knownReady(GuestThread t, Klass k) {
        return k.init == Klass.Init.DONE ? !firstSeen(t, k) : k.init == Klass.Init.RUNNING && k.initThread == t;
    }

    /** Whether the thread finds the class initialized by another, while threads ran, for the first time. */
    private static boolean firstSeen(GuestThread t, Klass k) {
        return k.initThread != t && (k.initStamp != 0 || k.initClock != null) && !t.initsSeen.contains(k);
    }

    /**
     * Whether the thread may now look at how far the class's initialization is, and begin it if nobody has. Its supers
     * are begun after it, each in a step of its own ({@link #supersInitialized}). A class with nothing to run is
     * initialized at once, which makes the thread's stores reach memory ({@link #initDone}): so that too is a step
     * where some go to loud places.
     */
    private boolean mayTouchInit(GuestThread t, Klass k) {
        if (concurrent && t.oneStep == null && k.init == Klass.Init.NOT && places.oneStep(k.name)) {
            // The whole initializer is this step: it is offered with what earlier rounds saw it touch.
            if (places.wide(k.name)) {
                return visible(t, Footprint.ALL);
            }
            Footprint more = places.stepTouches(k.name);
            if (more != null) {
                return visible(t, more.and(Places.holderId(k), Places.INITIALIZATION, true));
            }
        }
        return !concurrent || visible(t, k, Places.INITIALIZATION, k.init == Klass.Init.NOT);
    }

    /** Whether the thread may now end the class's initialization: others may be waiting for it, and it waits for the thread's stores. */
    boolean mayEndInit(GuestThread t, Klass k) {
        return !concurrent || visible(t, k, Places.INITIALIZATION, true);
    }

    /** What {@link #ensureInit} does once the thread may: see there. */
    private boolean init(GuestThread t, Klass k) {
        switch (k.init) {
            case DONE:
                afterInitializer(t, k);
                return true;
            case RUNNING:
                if (k.initThread == t) {
                    return true;
                }
                block(t, "initialization of " + k.name, () -> k.init != Klass.Init.RUNNING);
                return false;
            case FAILED:
                afterInitializer(t, k);
                Klass around = klass("nz/rd/determino/guest/Initializing");
                invoke.push(t, around.methods.get("refuse(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)V"),
                        new Object[] {mirror(k), string(t, k.name.replace('/', '.')), k.failure == null ? null : string(t, k.failure), k.failedWith}, v -> { });
                return false;
            default:
                k.init = Klass.Init.RUNNING;
                k.initThread = t;
                k.initInEarly = early.running();
                if (concurrent) {
                    places.initializing(k.name);
                    if (t.oneStep == null && places.oneStep(k.name)) {
                        t.oneStep = k;
                    }
                }
                Klass.Method clinit = k.methods.get("<clinit>()V");
                boolean supersReady = supersOf(k).stream().allMatch(s -> knownReady(t, s));
                if (supersReady && clinit == null) {
                    initDone(t, k);
                    return true;
                }
                if (clinit != null) {
                    Frame f = new Frame(clinit, mem);
                    f.initializing = k;
                    push(t, f);
                }
                if (!supersReady) {
                    invoke.push(t, klass("nz/rd/determino/guest/Initializing").methods.get("supers(Ljava/lang/Class;)V"), new Object[] {mirror(k)}, null);
                    if (clinit == null) {
                        t.top().initializing = k; // the supers' are all there is to do
                    }
                }
                return false;
        }
    }

    /** Finding a class initialized, or failed, by another thread is seeing all that its initializer did (JLS 12.4.2's lock). */
    private void afterInitializer(GuestThread t, Klass k) {
        if (firstSeen(t, k)) {
            t.initsSeen.add(k);
            mem.observes(t.id, k.initStamp);
            places.after(t, k.initClock);
        }
    }

    /** Initializes what comes before a class's own initializer, one after another; false if the thread has something to run or to wait for first. */
    boolean supersInitialized(GuestThread t, Klass k) {
        for (Klass s : supersOf(k)) {
            if (!ensureInit(t, s)) {
                return false;
            }
        }
        return true;
    }

    /** A class's superclass, then its superinterfaces that declare a method with a body (JLS 12.4.1, JVMS 5.5 step 7). */
    private static List<Klass> supersOf(Klass k) {
        List<Klass> all = new ArrayList<>();
        if (!k.isInterface()) {
            if (k.superKlass != null) {
                all.add(k.superKlass);
            }
            interfacesWithBodies(k, all);
        }
        return all;
    }

    private static void interfacesWithBodies(Klass k, List<Klass> out) {
        for (Klass i : k.interfaces) {
            interfacesWithBodies(i, out);
            if (!out.contains(i) && i.methods.values().stream().anyMatch(m -> !m.isStatic() && !m.isAbstract())) {
                out.add(i);
            }
        }
    }

    void initDone(GuestThread t, Klass k) {
        if (t.oneStep == k) {
            t.oneStep = null;
        }
        k.init = Klass.Init.DONE;
        k.initStamp = concurrent ? mem.published(t.id) : 0;
        k.initClock = concurrent ? places.clockOf(t) : null;
    }

    /**
     * Before the first thread is started: initializes what the search wants initialized by then ({@code Places.early}).
     * False: not done yet; initializers are on the thread's stack, and the start is done again after them.
     */
    boolean earlyDone(GuestThread t) {
        if (concurrent) {
            return true;
        }
        Klass starts = early.insideOne();
        if (starts != null) {
            // An early initializer starts a thread itself. Its class is not taken early: the others would be
            // initialized here, inside it, and the thread would run beside the rest of them. The search starts over
            // (this run is not kept). No program is known that comes here: the JDK's classes that do it (the common
            // cleaner's) are reached by what ends by name first, memory outside the heap for one.
            places.notEarly(starts.name);
            early.over();
            return true;
        }
        for (String name : List.copyOf(places.early())) {
            Klass k = klass(name);
            if (k.init == Klass.Init.NOT) {
                early.begins(t, k);
                if (!init(t, k)) {
                    return false;
                }
            }
        }
        early.over();
        return true;
    }

    /** What the early initializations touched, held against what the program does before it uses their classes. */
    final EarlyWatch early = new EarlyWatch(this);

    /** Whether the object's monitor can't be taken now: some thread holds it, or its letting go has not reached memory. */
    public boolean monitorHeld(Ref o) {
        return o.monitor != null && !canBeTaken(o.monitor);
    }

    /** Whether some thread waits on the object (Object.wait). */
    public boolean monitorWaitedOn(Ref o) {
        return o.monitor != null && !o.monitor.waiters.isEmpty();
    }

    /** An initializer ended by an exception: what later uses of the class are told (JLS 12.4.2, step 10, and the words of HotSpot). */
    void initFailed(GuestThread t, Klass k, Obj thrown) {
        initDone(t, k);
        k.init = Klass.Init.FAILED;
        String message = hostString(getField(thrown, "detailMessage"));
        k.failure = "Exception " + thrown.klass.name.replace('/', '.') + (message == null ? "" : ": " + message)
                + " [in thread \"" + (t.object == null ? "main" : hostString(getField(t.object, "name"))) + "\"]";
        k.failedWith = thrown;
    }

    /** What a JVM writes into jdk.internal.misc.UnsafeConstants after that class's own initializer, which has zeros. */
    private static void platformFacts(Klass constants) {
        constants.init = Klass.Init.DONE;
        constants.poke(constants.field("ADDRESS_SIZE0").slot, 8);
        constants.poke(constants.field("PAGE_SIZE").slot, 4096);
        constants.poke(constants.field("BIG_ENDIAN").slot, 0);
        constants.poke(constants.field("UNALIGNED_ACCESS").slot, 1);
    }

    /** Every object allocated and not yet forgotten by the machine, reachable or not. */
    public java.util.Collection<Ref> allocated() {
        return refs.values();
    }

    // ---- heap ----

    private long nextId(GuestThread t) {
        GuestThread by = t != null ? t : threads.get(0);
        return ((long) by.stableId << 32) | ++by.allocations;
    }

    public Obj newObject(GuestThread t, Klass k) {
        Obj o = new Obj(k, nextId(t));
        refs.put(o.id, o);
        collector.allocated(o);
        return o;
    }

    public Arr newArray(GuestThread t, Klass arrayKlass, int length) {
        collector.roomFor(arrayKlass.name, length);
        Arr a = new Arr(arrayKlass, nextId(t), length);
        refs.put(a.id, a);
        collector.allocated(a);
        return a;
    }

    public Obj string(GuestThread t, String s) {
        Obj o = newObject(t, klass("java/lang/String"));
        boolean latin1 = s.chars().allMatch(c -> c < 256);
        Arr bytes = newArray(t, klass("[B"), latin1 ? s.length() : s.length() * 2);
        byte[] b = (byte[]) bytes.data;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (latin1) {
                b[i] = (byte) c;
            } else {
                b[2 * i] = (byte) c;
                b[2 * i + 1] = (byte) (c >> 8);
            }
        }
        setField(o, "value", bytes);
        setField(o, "coder", latin1 ? 0 : 1);
        return o;
    }

    public Obj intern(String s) {
        Obj o = interned.get(s);
        if (o == null) {
            o = string(null, s);
            interned.put(s, o);
        }
        return o;
    }

    public Obj internObj(Obj s) {
        return interned.computeIfAbsent(hostString(s), k -> s);
    }

    public String hostString(Object ref) {
        if (ref == null) {
            return null;
        }
        Obj s = (Obj) ref;
        byte[] b = (byte[]) ((Arr) getField(s, "value")).data;
        if ((Integer) getField(s, "coder") == 0) {
            return new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        char[] c = new char[b.length / 2];
        for (int i = 0; i < c.length; i++) {
            c[i] = (char) ((b[2 * i] & 0xff) | (b[2 * i + 1] << 8));
        }
        return new String(c);
    }

    /** The machine's own look at a field, past the processor: for building objects and reading results. */
    /** A static field's value, as it is in the heap now. */
    public Object getStatic(String className, String field) {
        Klass k = klass(className);
        return k.statics[k.field(field).slot];
    }

    public Object getField(Obj o, String name) {
        Ledger.touched(o, o.klass.field(name).slot, false);
        return o.fields[o.klass.field(name).slot];
    }

    public void setField(Obj o, String name, Object v) {
        Ledger.touched(o, o.klass.field(name).slot, true);
        o.fields[o.klass.field(name).slot] = v;
    }

    // ---- exceptions ----

    /** A fault the machine itself finds while linking; made into the program's exception where a thread is at hand. */
    static final class GuestError extends RuntimeException {
        final String klass;

        GuestError(String klass, String message) {
            super(message);
            this.klass = klass;
        }
    }

    /** Makes the exception, runs its constructor on the thread, and throws it there when the constructor is done. */
    Frame throwNew(GuestThread t, String className, String message) {
        if (className.equals("java/lang/NullPointerException") && t.top() != null && InvokeNatives.workings(t.top().m.owner.name)) {
            throw unmodelled(t.top().m.owner.name + "." + t.top().m.name + " (the JDK's workings of handles)"); // not the program's fault
        }
        Klass k = klass(className);
        Obj e = newObject(t, k);
        Klass.Method ctor = k.methods.get(message == null ? "<init>()V" : "<init>(Ljava/lang/String;)V");
        Frame f = new Frame(ctor, mem);
        f.locals[0] = e;
        if (message != null) {
            f.locals[1] = string(t, message);
        }
        f.onReturn = v -> t.pendingThrow = e;
        f.onReturnHolds = e;
        push(t, f);
        initNow(t, k);
        return f;
    }

    // ---- the stack ----

    /** Puts a frame on the thread's stack, which then holds that many bytes more (jit.StackUse). */
    void push(GuestThread t, Frame f) {
        f.bytes = stackUse.frameBytes(f.m.node.maxLocals, f.m.node.maxStack);
        t.stackBytes += f.bytes;
        t.frames.add(f);
    }

    Frame pop(GuestThread t) {
        Frame f = t.frames.remove(t.frames.size() - 1);
        t.stackBytes -= f.bytes;
        return f;
    }

    /**
     * Whether the thread's stack has room for a frame of {@code m}. If not, StackOverflowError is on its way (false).
     * The error is made in the part of the stack the JVM keeps back: until it is thrown the thread's calls are not
     * refused. Asked at each call the program makes; frames the runtime itself pushes (a class's initializer, an
     * exception's constructor, a method called by a model) are counted and not refused.
     */
    boolean roomFor(GuestThread t, Klass.Method m) {
        if (t.overflowing || t.stackBytes + stackUse.frameBytes(m.node.maxLocals, m.node.maxStack) <= t.stackLimit) {
            return true;
        }
        t.overflowing = true;
        Frame ctor = throwNew(t, "java/lang/StackOverflowError", null);
        java.util.function.Consumer<Object> thrown = ctor.onReturn;
        ctor.onReturn = v -> {
            t.overflowing = false;
            thrown.accept(v);
        };
        return false;
    }

    // ---- threads, monitors, parking ----

    void block(GuestThread t, String on, BooleanSupplier until) {
        block(t, on, null, until);
    }

    /** {@code waits}: the kind of wait, for Thread.getState; null where a real thread would still count as running. */
    void block(GuestThread t, String on, GuestThread.Waits waits, BooleanSupplier until) {
        t.waits = waits;
        t.blocker = until;
        if (t.deadline >= 0) {
            events.laps.waitBegins(t, threads, turns);
        }
        t.blockedOn = on;
        // When it can go on it does the same instruction again: what that touches is what this step touched, if known.
        t.next = t.doing != null ? t.doing : Footprint.ALL;
        if (t.oneStep != null) {
            // It waits inside its one step: what follows is a step of its own, which may touch anything.
            places.widen(t.oneStep.name);
            t.next = Footprint.ALL;
        }
    }

    /**
     * Whether the thread may now do something that other threads can see (an access to a place that is not quiet, a
     * monitor, a park). If not, the thread stops before it, and does it first thing when it is next chosen.
     */
    boolean visible(GuestThread t) {
        return visible(t, Footprint.NOTHING);
    }

    /**
     * {@link #visible(GuestThread)}, for Thread.yield and onSpinWait: the thread's next step is offered after those of
     * the others, the longest waiting first. It is offered all the same, so nothing is lost; but a search that tries
     * the first one offered first would else let a thread that spins go round until the bound, and nobody else go.
     */
    boolean letsOthersGo(GuestThread t) {
        if (t.oneStep != null && concurrent) {
            places.widen(t.oneStep.name); // it gives way inside its one step: the others must come to their turn here
        }
        boolean now = t.oneStep != null && concurrent ? asks(t, Footprint.ALL) : visible(t);
        if (now) {
            t.letOthersGo = turns;
        }
        return now;
    }

    private List<GuestThread> inOrderOffered() {
        for (GuestThread t : threads) {
            if (t.letOthersGo > 0) {
                List<GuestThread> l = new ArrayList<>(threads);
                l.sort(java.util.Comparator.comparingLong(x -> x.letOthersGo));
                return l;
            }
        }
        return threads;
    }

    /**
     * A thread that runs the initializer of a JDK class as one step ({@code Places.oneStep}) goes on without stopping:
     * nothing between the first use of the class and the end of its initializer is a step of its own. The search
     * loses nothing it has not already said it leaves out (what others do while a class of the JDK's is
     * initialized), and every run is one a JVM has. A leave the thread was given (it had waited inside, and was
     * chosen to go on) is spent here, as one for a step that may touch anything.
     */
    private boolean inOneStep(GuestThread t) {
        if (t.granted) {
            t.granted = false;
            t.doing = Footprint.ALL;
            t.next = null;
        }
        return true;
    }

    /** The one step comes to a place: if others stop there, the step's offer must name it. */
    private void stepTouches(GuestThread t, Loc.Holder holder, int index, boolean write) {
        if (places.loud(holder, index)) {
            places.stepTouches(t.oneStep.name, Places.holderId(holder), index, write);
        }
    }

    /** As {@link #visible(GuestThread)}, for a step that touches what {@code f} says. */
    boolean visible(GuestThread t, Footprint f) {
        if (!concurrent && !events.on()) {
            return true;
        }
        if (t.oneStep != null && concurrent) {
            if (f != Footprint.NOTHING) {
                places.widen(t.oneStep.name); // what this touches has no place that the class's offer could name
            }
            return inOneStep(t);
        }
        return asks(t, f);
    }

    private boolean asks(GuestThread t, Footprint f) {
        onlyForWhatWasAsked(t, f);
        if (t.granted) {
            t.granted = false;
            t.doing = f;
            t.next = null;
            return true;
        }
        t.next = f;
        t.wantsGrant = true;
        return false;
    }

    /**
     * A leave to go on is a leave to do what was asked, and nothing else. A thread asks with a footprint, the search
     * orders that step by it, and when the thread is chosen the leave is spent by the first thing that asks. That
     * may not be what was asked for: the load whose value was needed has finished by itself meanwhile, and the same
     * instruction goes on to something else that others can see. A leave spent on that would be a step that touches
     * what its offer did not say. (Found by holding each step's real accesses against its offer: a VarHandle swap,
     * with the thread's stores sent first, was done under a leave asked for one read.) So a leave that does not
     * cover what is now asked is given up, and the thread asks again.
     */
    private void onlyForWhatWasAsked(GuestThread t, Footprint now) {
        if (t.granted && t.grantedFor != null && !covers(t.grantedFor, now)) {
            t.granted = false;
        }
    }

    /** Whether every place of {@code now} is in {@code asked}, a write only where a write was asked. */
    private static boolean covers(Footprint asked, Footprint now) {
        if (asked.all()) {
            return true;
        }
        if (now.all()) {
            return false;
        }
        for (long[] p : now.places()) {
            boolean in = false;
            for (long[] q : asked.places()) {
                in |= q[0] == p[0] && q[1] == p[1] && (q[2] == 1 || p[2] == 0);
            }
            if (!in) {
                return false;
            }
        }
        return true;
    }

    /** Whether the step the thread is doing is one it was scheduled for: {@link #visible} found something for others to see. */
    boolean seenByOthers(GuestThread t) {
        return t.doing != null;
    }

    /** As {@link #visible(GuestThread)}, for an access to one place: nothing to see if the place is quiet. */
    boolean visible(GuestThread t, Loc.Holder holder, int index, boolean write) {
        return visible(t, holder, index, write, false);
    }

    /** {@code programs}: a field or array access of the program's, which a memory may finish later as a step of its own. */
    boolean visible(GuestThread t, Loc.Holder holder, int index, boolean write, boolean programs) {
        early.access(t, holder, index, write);
        if (!concurrent && !events.on()) {
            return true;
        }
        if (t.oneStep != null && concurrent) {
            if (write) {
                for (Loc l : mem.buffered(t.id)) {
                    stepTouches(t, l.base, l.index, true); // this write may send the thread's stores that are on their way
                }
            }
            if (!(holder == t.oneStep && index == Places.INITIALIZATION)) {
                stepTouches(t, holder, index, write);
            }
            if (write && knows != null && index >= 0 && !(holder instanceof Arr) && !(holder instanceof Loc.Cell)) {
                knows.written(t.id, new Loc(holder, index)); // as below: the compiler's model must know of this write too
            }
            touch(t, holder, index, write);
            return inOneStep(t);
        }
        if (stopsEverywhere != null && stopsEverywhere.test(t.id)) {
            places.stopAt(holder, index);
        }
        boolean loud = places.loud(holder, index) | events.watches(holder, index);
        onlyForWhatWasAsked(t, loud && programs && mem.finishesLater() ? Footprint.REACHES
                : Footprint.of(Places.holderId(holder), index, write || (loud && mem.readsOrderWrites())));
        if (write && knows != null && index >= 0 && !(holder instanceof Arr) && !(holder instanceof Loc.Cell) && !t.granted) {
            knows.written(t.id, new Loc(holder, index)); // once: not again when the step it asked for is granted
        }
        // A write, even to a quiet place, may be the instruction that sends the thread's pending stores to loud places.
        boolean sends = !loud && write && sends(t);
        if (!loud && !sends) {
            Ledger.accounted(holder, index, write);
            places.quietAccess(t, holder, index, write);
            return true;
        }
        Footprint f = loud && programs && mem.finishesLater() ? Footprint.REACHES : Footprint.of(Places.holderId(holder), index, write || (loud && mem.readsOrderWrites()));
        if (t.granted) {
            t.granted = false;
            t.doing = f;
            t.next = null;
            if (loud && write && index >= 0 && mem.owes(t.id, new Loc(holder, index))) {
                // Keeping a promise: the write took its place, for the search's ordering too, when it was promised.
            } else {
                touch(t, holder, index, write);
            }
            return true;
        }
        t.next = f;
        t.wantsGrant = true;
        return false;
    }

    /**
     * As {@link #visible(GuestThread, Loc.Holder, int, boolean)}, for a step of the runtime's that touches several
     * places of its own at once (classes' initializations, the identity hashes): nothing to see if all are quiet.
     */
    boolean visible(GuestThread t, List<Loc> all, boolean write) {
        if (!concurrent && !events.on()) {
            return true;
        }
        if (t.oneStep != null && concurrent) {
            for (Loc l : all) {
                stepTouches(t, l.base, l.index, write);
                touch(t, l.base, l.index, write);
            }
            return inOneStep(t);
        }
        boolean seen = write && sends(t);
        Footprint f = Footprint.NOTHING;
        for (Loc l : all) {
            seen |= places.loud(l.base, l.index);
            f = f.and(Places.holderId(l.base), l.index, write);
        }
        onlyForWhatWasAsked(t, f);
        if (seen && !t.granted) {
            t.next = f;
            t.wantsGrant = true;
            return false;
        }
        if (seen) {
            t.granted = false;
            t.doing = f;
            t.next = null;
        }
        for (Loc l : all) {
            touch(t, l.base, l.index, write);
        }
        return true;
    }

    /** Whether the thread has stores on their way to loud places: what makes them all reach memory is then for others to see. */
    private boolean sends(GuestThread t) {
        for (Loc l : mem.buffered(t.id)) {
            if (places.loud(l.base, l.index)) {
                return true;
            }
        }
        return false;
    }

    /** The access, on the search's clocks. */
    /**
     * What a waiting thread does when it goes on may touch more than what it did when it began to wait: a wait that
     * an interrupt ends clears the thread's interrupt status. Said after {@link #block}, it is part of the offer of
     * the step that goes on.
     */
    void goingOnTouches(GuestThread t, Loc.Holder holder, int index, boolean write) {
        if (t.next != null && !t.next.all()) {
            t.next = t.next.and(Places.holderId(holder), index, write);
        }
    }

    void touch(GuestThread t, Loc.Holder holder, int index, boolean write) {
        if (places.loud(holder, index)) {
            Ledger.accounted(holder, index, write);
            places.loudAccess(t, holder, index, write);
        } else {
            Ledger.accounted(holder, index, write);
            places.quietAccess(t, holder, index, write);
        }
    }

    Monitor monitor(Ref r) {
        if (r.monitor == null) {
            r.monitor = new Monitor();
        }
        return r.monitor;
    }

    /**
     * Takes the monitor, or leaves the thread waiting for it (false). The caller has asked {@link #visible}. What the
     * entry does to the lock word, and so orders, goes by the monitor's state: jit.MonitorCode.
     */
    boolean enter(GuestThread t, Ref r) {
        Monitor m = monitor(r);
        Ledger.touched(r, Places.MONITOR, true);
        if (m.owner == t) {
            m.count++;
            monitors.enter(t.id, m.word.loc(), m.inflated ? MonitorCode.State.INFLATED_NESTED : MonitorCode.State.THIN_NESTED, old -> old);
            return true;
        }
        if (!canBeTaken(m)) {
            m.inflated = true;
            if (!m.queued.contains(t)) {
                m.queued.add(t);
            }
            block(t, "monitor of " + r, GuestThread.Waits.MONITOR, () -> canBeTaken(m));
            return false;
        }
        boolean waited = m.queued.remove(t) || t.waitingOn == m;
        m.owner = t;
        m.count = 1;
        monitors.enter(t.id, m.word.loc(), waited ? MonitorCode.State.RUNTIME : m.inflated ? MonitorCode.State.INFLATED : MonitorCode.State.THIN, old -> t.id + 1);
        return true;
    }

    /**
     * Whether a thread may take the monitor now: nobody owns it, and the store by which its last owner let it go has
     * reached memory. Every way into a monitor asks this one question (two once asked only the first half:
     * a thread back from a wait, and a thread's end, went on without the monitor when the store was still on its way).
     */
    boolean canBeTaken(Monitor m) {
        return m.owner == null && free(m);
    }

    /**
     * Whether memory has the lock word free. Where an exit is a store (jit.MonitorCode), the thread has left the
     * monitor before that store reaches memory, and until it does nobody else can take it: their compare-and-swap
     * would fail. The stores made under the monitor reach memory before it, by the store's own order.
     */
    private static boolean free(Monitor m) {
        Object word = m.word.peek(0);
        return word == null || word.equals(0);
    }

    /** False if the thread doesn't own it. */
    boolean exit(GuestThread t, Ref r) {
        Monitor m = monitor(r);
        if (m.owner != t) {
            return false;
        }
        Ledger.touched(r, Places.MONITOR, true);
        if (--m.count == 0) {
            m.owner = null;
            // The monitor is free for others from here. What its exit orders goes by its state.
            monitors.exit(t.id, m.word.loc(), !m.queued.isEmpty() || t.waitingOn == m ? MonitorCode.State.RUNTIME
                    : m.inflated ? MonitorCode.State.INFLATED : MonitorCode.State.THIN, old -> 0);
        } else {
            monitors.exit(t.id, m.word.loc(), m.inflated ? MonitorCode.State.INFLATED_NESTED : MonitorCode.State.THIN_NESTED, old -> old);
        }
        return true;
    }

    /**
     * A number for the {@code n}th thread that a thread starts, which no other thread of the run has: the ids of the
     * objects a thread makes are made of it. By who started it and as which, so that it is the same in whatever order
     * threads start. Up to eight children of each, some nine generations deep, that is a numbering; past that it is
     * from a range of its own by a hash, and if another has that one already, the next.
     */
    private int stableId(int parent, int n) {
        if (n <= 8 && parent < 1 << 23) {
            return parent * 8 + n;
        }
        int hash = (parent * 31 + n) * 0x9E3779B9 >>> 5;
        while (true) {
            int id = 1 << 27 | hash & (1 << 27) - 1; // under 2^28, as an object's id has room for (nextId)
            if (threads.stream().noneMatch(t -> t.stableId == id)) {
                return id;
            }
            hash++;
        }
    }

    GuestThread start(GuestThread parent, Obj threadObject) {
        GuestThread t = new GuestThread(threads.size(), stableId(parent.stableId, ++parent.spawned));
        t.object = threadObject;
        t.stackLimit = stackUse.limit((Long) getField((Obj) getField(threadObject, "holder"), "stackSize"));
        t.daemon = Integer.valueOf(1).equals(getField((Obj) getField(threadObject, "holder"), "daemon"));
        threadObject.vmData = t;
        threads.add(t);
        Klass.Method run = threadObject.klass.select("run", "()V");
        Frame f = new Frame(run, mem);
        f.locals[0] = threadObject;
        push(t, f);
        if (!concurrent) {
            concurrent = true;
            mem.concurrent();
        }
        t.permitWord.id = (2L << 60) | t.stableId;
        places.started(parent, t);
        // Starting is a store that the new thread reads first: what the starter did before is seen by it (JLS 17.4.4).
        access.write(parent.id, t.lifeWord.loc(), 1, 0, 0, Mode.VOLATILE);
        mem.observes(t.id, mem.published(parent.id));
        t.started = true;
        threadStatus(parent, t, 5); // runnable
        return t;
    }

    /**
     * A thread's end, as HotSpot does it: with the Thread object's monitor held, the object stops being alive and all
     * who wait on it are notified. A step of its own: others may run between the thread's last instruction and this.
     * It waits for the thread's stores, so a quiet end too is a step where some are on their way to loud places:
     * others may see them in another order before (on AArch64, the later of a thread's last two stores and not the
     * earlier). False if it can't happen yet.
     */
    private boolean threadEnds(GuestThread t) {
        Klass.Field eetop = t.object.klass.field("eetop");
        Monitor m = monitor(t.object);
        if (concurrent) {
            boolean loud = places.loud(t.object, eetop.slot) | places.loud(t.object, -1) | sends(t);
            boolean endsAll = cutsDaemonsShort(t);
            Footprint touches = endsAll ? Footprint.ALL : Footprint.of(t.object.id, eetop.slot, true).and(t.object.id, -1, true);
            if ((loud || endsAll) && !t.granted) {
                t.next = touches;
                t.wantsGrant = true;
                return false;
            }
            t.doing = touches;
            t.next = null;
            if (!canBeTaken(m)) {
                block(t, "monitor of " + t.object, () -> canBeTaken(m));
                return false;
            }
            t.granted = false;
            touch(t, t.object, eetop.slot, true);
            touch(t, t.object, -1, true);
        }
        // Under the Thread object's monitor, so that a joiner that then takes the monitor has seen the thread's end.
        enter(t, t.object);
        access.write(t.id, new Loc(t.object, eetop.slot), 0L, 0, 0, Mode.VOLATILE);
        access.write(t.id, t.lifeWord.loc(), 2, 0, 0, Mode.VOLATILE);
        exit(t, t.object);
        for (GuestThread w : m.waiters) {
            w.notified = true;
        }
        m.waiters.clear();
        t.endStamp = concurrent ? mem.published(t.id) : 0;
        mem.ended(t.id);
        t.ended = true;
        threadStatus(t, t, 2); // terminated
        return true;
    }

    /**
     * Whether a thread that isn't a daemon is still going. When none is, the JVM ends (JLS 12.8; the API of Thread),
     * wherever the daemons are: what they would still have done isn't done, and one that waits is not stuck.
     */
    private boolean jvmGoesOn() {
        for (GuestThread t : threads) {
            if (t.alive() && !t.daemon) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether this thread's end ends the run while a daemon could still go on. Such an end comes before or after each
     * thing the daemon does, and is therefore a step ordered against everything.
     */
    private boolean cutsDaemonsShort(GuestThread t) {
        boolean daemonGoing = false;
        for (GuestThread o : threads) {
            if (o != t && o.alive() && !o.daemon) {
                return false;
            }
            daemonGoing |= o.daemon && o.canRun();
        }
        return daemonGoing && !t.daemon;
    }

    /** What Thread.getState reads, stored by the thread that starts or ends (of the states between, only runnable is kept). */
    private void threadStatus(GuestThread by, GuestThread of, int status) {
        Obj holder = (Obj) getField(of.object, "holder");
        access.write(by.id, new Loc(holder, holder.klass.field("threadStatus").slot), status, 0, 0, Mode.VOLATILE);
    }

    /** A thread that waited for another's end comes after all that the other did. */
    void joined(GuestThread joiner, GuestThread ended) {
        if (concurrent) {
            mem.observes(joiner.id, ended.endStamp);
            places.joined(joiner, ended);
        }
    }

    // ---- running ----

    /** How a run ended. */
    public record Result(Object value, String uncaught, List<String> stuck, long steps) {
        public boolean finished() {
            return uncaught == null && stuck.isEmpty();
        }
    }

    public Memory memory() {
        return mem;
    }

    /** With one thread able to run and nothing else able to happen, the machine came back to a state it was in. */
    public static final class Spins extends RuntimeException {
        Spins() {
            super("spins: comes back to the same state with nothing else able to happen", null, false, false);
        }
    }

    public static final class StepLimit extends RuntimeException {
        StepLimit(long n) {
            super("the run did not end within " + n + " steps");
        }
    }

    /** Runs a static method of no arguments as the program's main thread, with every other thread it starts, to the end. */
    public Result run(String className, String method, String desc) {
        try {
            return run0(className, method, desc);
        } catch (nz.rd.determino.interp.cpu.Squashed e) {
            // Wherever the processor found its prediction wrong (in a step, or where the runtime makes every access
            // finish: a call, a thread's end): no run of the program.
            if (Boolean.getBoolean("interp.squashes")) {
                System.out.println(e.getMessage());
            }
            throw new Sleep.Redundant();
        }
    }

    /** What a program may give that needs no code of its own to be told in words. */
    private static final java.util.Set<String> HAVE_WORDS = java.util.Set.of("java/lang/String", "java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte",
            "java/lang/Character", "java/lang/Boolean", "java/lang/Float", "java/lang/Double");

    private Result run0(String className, String method, String desc) {
        GuestThread main = new GuestThread(0, 1);
        main.stackLimit = stackUse.limit(0);
        threads.add(main);
        knows = compile.equals("never") ? null : nz.rd.determino.interp.jit.Knows.of(platform,
                compile.equals("always") ? nz.rd.determino.interp.jit.Knows.Use.ALWAYS : nz.rd.determino.interp.jit.Knows.Use.CHOICE, chooser);
        main.started = true;
        Klass k;
        try {
            bootMainThread(main);
            k = klass(className);
            Klass.Method m = desc != null ? k.methods.get(method + desc) : null;
            for (String key : k.methods.keySet()) {
                if (desc == null && key.startsWith(method + "()")) {
                    m = k.methods.get(key);
                }
            }
            if (m == null) {
                throw new IllegalArgumentException("no static method " + method + (desc == null ? "()" : desc) + " in " + className.replace('/', '.'));
            }
            Frame f = new Frame(m, mem);
            int slot = 0;
            for (int i = 0; i < m.args.length; i++) {
                if (arguments.size() != m.args.length || !m.isStatic()) {
                    throw new IllegalArgumentException(m.key() + " takes " + m.args.length + " arguments, and is given " + arguments.size());
                }
                f.locals[slot] = fromOutside(main, arguments.get(i), m.args[i].getDescriptor());
                slot += m.args[i].getSize();
            }
            f.onReturn = v -> {
                result = v;
                if (v instanceof Ref r && !HAVE_WORDS.contains(r.klass.name)) { // what came out is told by its own toString, which is code of the program's
                    Frame words = new Frame(r.klass.select("toString", "()Ljava/lang/String;"), mem);
                    words.locals[0] = r;
                    words.onReturn = w -> result = w;
                    push(main, words);
                }
            };
            push(main, f);
            ensureInit(main, k);
            // Of the JDK's own start-up (System.initPhase1 to 3) only this is run: the JDK's classes reach each other through it.
            // System.out and System.err, made once the JDK's classes can reach each other (frames run last pushed first).
            push(main, new Frame(klass("nz/rd/determino/guest/Console").methods.get("open()V"), mem));
            push(main, new Frame(klass("java/lang/System").methods.get("setJavaLangAccess()V"), mem));
            for (String boot : List.of("java/lang/reflect/AccessibleObject", "java/lang/ref/Reference", "java/lang/Thread", "java/lang/System", "java/lang/Class", "java/lang/String", "java/lang/Object")) {
                ensureInit(main, klass(boot));
            }
            loop();
        } catch (Events.PowerFailure e) {
            return startedAgain(className);
        } catch (GuestError e) {
            return new Result(null, e.klass.replace('/', '.') + ": " + e.getMessage(), List.of(), steps);
        }
        List<String> stuck = new ArrayList<>();
        if (jvmGoesOn()) {
            for (GuestThread t : threads) {
                if (t.alive()) {
                    stuck.add(t + (t.daemon ? " (a daemon)" : "") + " waits for " + t.blockedOn);
                }
            }
        }
        String uncaught = null;
        for (GuestThread t : threads) {
            if (t.uncaught != null && uncaught == null) {
                uncaught = t + ": " + describe(t.uncaught);
                if (Boolean.getBoolean("interp.stacks")) {
                    uncaught += "\n" + thrownAt.get(t.uncaught);
                }
            }
        }
        return new Result(result, uncaught, stuck, steps);
    }

    /** After a power failure: a new machine on the same disk runs the program's {@code recover()}, if it has one. */
    private Result startedAgain(String className) {
        boolean recovers = klass(className).methods.keySet().stream().anyMatch(m -> m.startsWith("recover()"));
        if (!recovers) {
            crashed = true;
            return new Result(null, null, List.of(), steps);
        }
        after = new Machine(platform, source, chooser, places, os);
        after.world = world;
        after.watch = watch;
        after.events.powerFailures = events.powerFailures + 1;
        after.maxSteps = maxSteps;
        after.maxTurns = maxTurns;
        after.stopsEverywhere = stopsEverywhere;
        after.everyOffer = everyOffer;
        after.wakeSlack = wakeSlack;
        return after.run(className, "recover", null);
    }

    public String describe(Ref exception) {
        Object msg = getField((Obj) exception, "detailMessage");
        return exception.klass.name.replace('/', '.') + (msg == null ? "" : ": " + hostString(msg));
    }

    private void bootMainThread(GuestThread main) {
        Klass threadKlass = klass("java/lang/Thread");
        Obj system = newObject(main, klass("java/lang/ThreadGroup"));
        setField(system, "name", intern("system"));
        setField(system, "maxPriority", 10);
        Obj group = newObject(main, klass("java/lang/ThreadGroup"));
        setField(group, "parent", system);
        setField(group, "name", intern("main"));
        setField(group, "maxPriority", 10);
        Obj thread = newObject(main, threadKlass);
        Obj holder = newObject(main, klass("java/lang/Thread$FieldHolder"));
        setField(holder, "group", group);
        setField(holder, "priority", 5);
        setField(holder, "threadStatus", 5);
        setField(thread, "holder", holder);
        setField(thread, "name", intern("main"));
        setField(thread, "tid", 1L);
        setField(thread, "eetop", 1L);
        setField(thread, "interruptLock", newObject(main, klass("java/lang/Object")));
        setField(thread, "contextClassLoader", mirror(threadKlass)); // stands for the application's loader until somebody asks: LoaderNatives
        thread.vmData = main;
        main.object = thread;
    }

    /** What steps really touch, held against what they offered: see {@link Ledger}. Null: not kept. */
    public Ledger ledger = Ledger.on ? new Ledger(this) : null;

    private void loop() {
        Sleep sleep = sleepSets && places.searching() && seen == null ? new Sleep(mem.storesOrdered()) : null;
        List<GuestThread> ready = new ArrayList<>();
        List<Long> actors = new ArrayList<>();
        List<Footprint> footprints = new ArrayList<>();
        List<Runnable> steps = new ArrayList<>();
        while (true) {
            if (stopsEverywhere != null) {
                places.askedAreLoud = stopsEverywhere.test(EVERY);
            }
            ready.clear();
            actors.clear();
            footprints.clear();
            steps.clear();
            boolean any = false;
            List<Memory.Pending> pending = mem.pending();
            // A pending store to a quiet place commutes with every other step: it reaches memory as soon as it is its thread's next.
            for (int i = 0; i < pending.size(); i++) {
                if (!places.loud(pending.get(i).loc().base, pending.get(i).loc().index)) {
                    mem.runPending(i);
                    events.laps.news();
                    pending = mem.pending();
                    i = -1;
                }
            }
            if (!jvmGoesOn() && pending.stream().allMatch(p -> threads.get(p.thread()).daemon)) {
                atTheEnd();
                return;
            }
            for (int i = 0; i < pending.size(); i++) {
                Memory.Pending p = pending.get(i);
                any = true;
                long actor = (1L << 32) | p.thread() | (p.number() << 34);
                if (sleep == null || !sleep.asleep(actor)) {
                    actors.add(actor);
                    Footprint f = Footprint.of(Places.holderId(p.loc().base), p.loc().index, p.write());
                    for (Loc l : p.also()) {
                        f = f.and(Places.holderId(l.base), l.index, true);
                    }
                    footprints.add(f.by(p.thread(), p.dependsOnThread() || mem.ownStepsDependOnThread()));
                    int index = i;
                    steps.add(() -> {
                        mem.runPending(index);
                        events.laps.news();
                    });
                }
            }
            events.offerTime(sleep, actors, footprints, steps, true);
            for (GuestThread t : inOrderOffered()) {
                if (t.canRun()) {
                    any = true;
                    if (sleep == null || !sleep.asleep(t.id)) {
                        actors.add((long) t.id);
                        Footprint f = t.next == null ? Footprint.NOTHING : t.next;
                        if (f != Footprint.REACHES && !f.all() && (f.places().isEmpty() || f.writes())) {
                            // Only a step that writes (a locked instruction, a barrier) may send the thread's pending stores.
                            for (Loc l : mem.buffered(t.id)) {
                                f = f.and(Places.holderId(l.base), l.index, true);
                            }
                        }
                        footprints.add(f.by(t.id, false));
                        steps.add(() -> slice(t));
                    }
                }
            }
            events.offerTime(sleep, actors, footprints, steps, false);
            if (any && concurrent && mem.promises()) {
                promiseActors(sleep, actors, footprints, steps);
            }
            if (any && events.on()) {
                events.offer(sleep, actors, footprints, steps);
            }
            if (!any) {
                if (!timePasses()) {
                    atTheEnd();
                    return;
                }
                continue;
            }
            if (actors.isEmpty()) {
                throw new Sleep.Redundant();
            }
            if (seen != null) {
                seen.step(this, actors.size());
            }
            if (watch != null) {
                watch.before(this, () -> Look.options(this, actors, footprints));
            }
            if (++turns > maxTurns) {
                throw new StepLimit(maxTurns);
            }
            int pick = chooser.pick(nz.rd.determino.interp.sched.Offer.of(actors, footprints));
            if (sleep != null && chooser.triesAll()) {
                if (DEBUG) {
                    Footprint f = footprints.get(pick);
                    debug.append(actors.get(pick)).append(f.all() ? "*" : f.places().stream().map(x -> (x[2] == 1 ? "w" : "r") + Long.toHexString(x[0] & 0xfffff) + "." + x[1]).toList()).append(sleep.asleepActors()).append(' ');
                }
                sleep.chose(actors, footprints, pick);
            }
            try {
                if (ledger != null) {
                    ledger.begin(actors.get(pick), footprints.get(pick));
                    try {
                        steps.get(pick).run();
                    } finally {
                        ledger.end();
                    }
                } else {
                    steps.get(pick).run();
                }
                if (watch != null) {
                    watch.after(this);
                }
            } catch (nz.rd.determino.interp.cpu.Squashed e) {
                if (Boolean.getBoolean("interp.squashes")) {
                    System.out.println(e.getMessage());
                }
                throw new Sleep.Redundant(); // no run of the program: see cpu.Core
            }
        }
    }

    /** A JVM runs the shutdown hooks now. Those of the JDK's own (logging's) do nothing that a run shows. */
    private void noHookIsLeft() {
        Klass all = klasses.get("java/lang/ApplicationShutdownHooks");
        Object hooks = all == null ? null : all.peek(all.field("hooks").slot);
        if (hooks == null) {
            return;
        }
        for (Object o : (Object[]) ((Arr) getField((Obj) hooks, "table")).data) { // an IdentityHashMap's: keys and values in turn
            if (o instanceof Obj hook) {
                Object task = getField((Obj) getField(hook, "holder"), "task");
                Klass does = task == null ? hook.klass : ((Obj) task).klass;
                if (!source.isJdks(LoaderNatives.sourceName(this, does))) {
                    throw unmodelled("a shutdown hook (" + does.name + "), which a JVM would run now");
                }
            }
        }
    }

    /** The run is over: every thread that the JVM waits for has ended, or nothing can happen any more. */
    private void atTheEnd() {
        for (GuestThread t : threads) {
            if (mem.owes(t.id)) {
                throw new Sleep.Redundant(); // a promise not kept: no run of the model
            }
        }
        events.atTheEnd();
        if (!jvmGoesOn()) {
            noHookIsLeft();
        }
        if (watch != null) {
            watch.before(this, List::of);
        }
    }

    /**
     * With nothing else able to happen, the clock moves to the first deadline, and every wait ends whose time has
     * come by then: which of those threads goes first is for the scheduler. (Ending only one let its thread run as
     * far as it could before the next woke: two threads that sleep equally long and then race were never seen to.)
     * Waits that would end up to {@link #wakeSlack} later end too, the clock moving on to the latest of them: a wait
     * may always end late.
     */
    boolean timePasses() {
        GuestThread first = null;
        for (GuestThread t : threads) {
            if (t.alive() && t.deadline >= 0 && (first == null || t.deadline < first.deadline)) {
                first = t;
            }
        }
        if (first == null) {
            return false;
        }
        long until = first.deadline + wakeSlack;
        long latest = first.deadline;
        for (GuestThread t : threads) {
            if (t.alive() && t.deadline >= 0 && t.deadline <= until) {
                latest = Math.max(latest, t.deadline);
                t.timedOut = true;
            }
        }
        os.clock.advanceTo(latest);
        return true;
    }

    private void slice(GuestThread t) {
        inHand = t;
        long began = steps;
        // A thread that has not stopped before a scheduled step (it is new) runs only up to its first one.
        t.granted = t.next != null;
        t.grantedFor = t.next;
        t.wantsGrant = false;
        t.letOthersGo = events.laps.stands(t, events.someTimeLimit) ? turns : 0;
        long stood = events.someTimeLimit ? os.files.positions() + os.net.taken() : 0;
        while (t.alive()) {
            if (t.blocker != null) {
                if (!t.canRun()) {
                    break;
                }
                t.blocker = null;
                t.waits = null;
                events.laps.goesOn(t);
            }
            if (t.frames.isEmpty()) {
                if (!threadEnds(t)) {
                    break;
                }
                continue;
            }
            t.doing = null;
            try {
                interp.step(t);
            } catch (GuestError e) {
                throwNew(t, e.klass, e.getMessage());
            } catch (Collector.HeapFull e) {
                collector.throwing(() -> throwNew(t, "java/lang/OutOfMemoryError", "Java heap space"));
            }
            if (t.wantsGrant) {
                break;
            }
            if (t.granted && t.blocker == null) {
                // The step the thread was chosen for is done, and needed no leave (a wait that was over; stores that
                // have reached memory since it asked). What it does next that others can see is a step of its own:
                // done on this leave, it would be part of a step whose footprint says nothing of it.
                t.granted = false;
                t.next = null;
            }
            if (++steps > maxSteps) {
                if (steps - began > 10_000) {
                    places.goesRound(t);
                }
                throw new StepLimit(maxSteps);
            }
        }
        t.granted = false;
        t.grantedFor = null;
        t.worked += steps - began;
        if (t.blocker != null) {
            events.laps.waits(t);
        }
        if (events.someTimeLimit) {
            events.laps.moves(t, os.files.positions() + os.net.taken() - stood);
        }
    }

    /** Everything strongly reachable: from the threads' frames, the statics, the interned strings and what the machine holds. Weak references' referents are not followed. */
    public void markStrong(java.util.Set<Object> live, List<Obj> weak) {
        java.util.ArrayList<Object> todo = new java.util.ArrayList<>();
        for (GuestThread t : threads) {
            todo.add(t.object);
            for (Frame f : t.frames) {
                java.util.Collections.addAll(todo, f.locals);
                java.util.Collections.addAll(todo, f.stack);
            }
        }
        for (Klass k : klasses.values()) {
            java.util.Collections.addAll(todo, k.statics);
            todo.add(k.mirror);
            todo.add(k.failedWith);
        }
        todo.addAll(interned.values());
        todo.addAll(held);
        todo.add(result);
        mem.held(todo::add);
        Klass.Field referent = klass("java/lang/ref/Reference").field("referent");
        while (!todo.isEmpty()) {
            Object o = todo.remove(todo.size() - 1);
            if (o instanceof nz.rd.determino.interp.cpu.Late late) {
                todo.add(late.held());
                continue;
            }
            if (!(o instanceof Ref) || !live.add(o)) {
                continue;
            }
            if (o instanceof Obj obj) {
                if (obj.vmData instanceof Holds h) {
                    h.refs(todo);
                }
                boolean isWeak = weak.contains(obj);
                for (int i = 0; i < obj.fields.length; i++) {
                    if (!(isWeak && i == referent.slot)) {
                        todo.add(obj.fields[i]);
                    }
                }
            } else if (((Arr) o).data instanceof Object[] elements) {
                java.util.Collections.addAll(todo, elements);
            }
        }
    }

    /** The top of a thread's stack, for the machine's own error messages. */
    public String stack(GuestThread t, int max) {
        StringBuilder b = new StringBuilder();
        for (int i = t.frames.size() - 1; i >= 0 && i >= t.frames.size() - max; i--) {
            Frame f = t.frames.get(i);
            b.append("  at ").append(f.m.key()).append(" @").append(f.pc).append('\n');
        }
        return b.toString();
    }

    void met(String model) {
        modelsMet.merge(model, 1, Integer::sum);
    }

    Unmodelled unmodelled(String what) {
        return new Unmodelled(what);
    }
}
