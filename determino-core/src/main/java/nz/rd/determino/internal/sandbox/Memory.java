package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Nodes.Node;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * The program's plain reads and writes of fields and array elements, as the rewritten code makes them. Each is a
 * step; real memory is then read or written, and the run's model (or X86_64's buffers, and the compiler layer)
 * decides what a read returns. Word tearing, pending loads, final fields and {@code System.arraycopy} are here too,
 * and the record of each location's last write that tells a spin from progress.
 */
final class Memory {
    private final Machine machine;

    Memory(Machine machine) {
        this.machine = machine;
    }

    /** Each array class's element handle, made when first needed. */
    private final Map<Class<?>, VarHandle> elements = new HashMap<>();

    // ---- fields: each a location, named by its object and field ----

    /**
     * A field site's handle, and its get and set as method handles on {@code Object}s: a {@link VarHandle} called with
     * types other than its own makes an adapter each time, and these calls are on every step.
     */
    record Access(VarHandle handle, java.lang.invoke.MethodHandle get, java.lang.invoke.MethodHandle set) {
        static Access of(VarHandle h, boolean isStatic) {
            java.lang.invoke.MethodType getType = isStatic
                    ? java.lang.invoke.MethodType.methodType(Object.class)
                    : java.lang.invoke.MethodType.methodType(Object.class, Object.class);
            java.lang.invoke.MethodType setType = isStatic
                    ? java.lang.invoke.MethodType.methodType(void.class, Object.class)
                    : java.lang.invoke.MethodType.methodType(void.class, Object.class, Object.class);
            return new Access(
                    h,
                    h.toMethodHandle(VarHandle.AccessMode.GET).asType(getType),
                    h.isAccessModeSupported(VarHandle.AccessMode.SET)
                            ? h.toMethodHandle(VarHandle.AccessMode.SET).asType(setType)
                            : null);
        }
    }

    /** How many {@link Access}es have been made, in every run: for a test that they are kept from run to run. */
    static final java.util.concurrent.atomic.LongAdder ACCESSES_MADE = new java.util.concurrent.atomic.LongAdder();

    /**
     * The site's field, through its node's loader: kept there, so a run on reused classes finds it made
     * ({@link LoaderReset} drops them all after a run that defined classes of its own).
     */
    private Access access(Site site, Node node) {
        Program.Loader loader = node.loader;
        Access[] accesses = loader.accesses;
        int id = site.id();
        if (id >= accesses.length) {
            accesses = loader.accesses = Arrays.copyOf(accesses, Math.max(id + 1, accesses.length * 2));
        }
        Access a = accesses[id];
        if (a == null) {
            try {
                Class<?> owner = loader.owner(site.owner());
                Field f = owner.getDeclaredField(site.name());
                VarHandle h = MethodHandles.privateLookupIn(owner, MethodHandles.lookup())
                        .unreflectVarHandle(f);
                a = accesses[id] = Access.of(h, site.isStatic());
                ACCESSES_MADE.increment();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("determino can't reach " + site.owner() + "." + site.name(), e);
            }
        }
        return a;
    }

    /** What a site to be linked is with {@code owner} as the class the JVM links it to: kept by the run's loader. */
    record Linked(Class<?> owner, int site) {}

    /** {@link MemoryRt#linked}. */
    int linked(Ctx ctx, int siteId, Class<?> owner) {
        Program.Loader loader = machine.world.nodes.node(ctx).loader;
        Linked known = loader.linked.get(siteId);
        if (known == null || known.owner() != owner) {
            Site site = machine.site(siteId);
            Field f = declared(owner, site.name());
            if (f == null || java.lang.reflect.Modifier.isStatic(f.getModifiers()) != site.isStatic()) {
                throw new NoSuchFieldError(site.name());
            }
            known = new Linked(
                    owner,
                    machine.program.sites.linked(siteId, loader.nameOf(f.getDeclaringClass()), f.getModifiers()));
            loader.linked.put(siteId, known);
        }
        return known.site();
    }

    /** The field the JVM finds by that name from a class (JVMS 5.4.3.2), or null. */
    private static Field declared(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                for (Class<?> i : k.getInterfaces()) {
                    Field f = declared(i, name);
                    if (f != null) {
                        return f;
                    }
                }
            }
        }
        return null;
    }

    private VarHandle handle(Site site, Node node) {
        return access(site, node).handle();
    }

    Object get(Site site, Node node, Object o) {
        Access a = access(site, node);
        try {
            return site.isStatic()
                    ? (Object) a.get().invokeExact()
                    : (Object) a.get().invokeExact(o);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    void set(Site site, Node node, Object o, Object value) {
        Access a = access(site, node);
        value = stored(a.handle().varType(), value); // The JVM's stack has only ints for the small types.
        if (a.set() == null) {
            // A final field: as the VarHandle would say.
            if (site.isStatic()) {
                a.handle().set(value);
            } else {
                a.handle().set(o, value);
            }
            return;
        }
        try {
            if (site.isStatic()) {
                a.set().invokeExact(value);
            } else {
                a.set().invokeExact(o, value);
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * A full barrier the model puts before an access to a field in {@code mode}, as a step of its own
     * ({@link Model#splitsBarrierBefore}): ARMv7's {@code DMB} before a release or volatile store, POWER's {@code sync}
     * before a volatile load. The access must follow, whatever it finds: what can throw comes first.
     */
    void barrierBefore(Ctx ctx, String where, Jmm.Mode mode, boolean store) {
        if (machine.model != null && !machine.initialising(ctx) && machine.model.splitsBarrierBefore(mode, store)) {
            machine.step(ctx, Op.change("barrier", Op.ANYTHING).at(where));
            machine.fenced(ctx);
            machine.model.barrierBefore(ctx, mode, store);
        }
    }

    Object read(Ctx ctx, Object o, int siteId) {
        Site site = machine.site(siteId);
        machine.faults.internalError(ctx, site);
        if (machine.config.memory().wordTearing()
                && !site.isVolatile()
                && !site.isFinal()
                && tears(ctx, handle(site, machine.world.nodes.node(ctx)).varType())) {
            return torn(
                    ctx,
                    machine.program.sites.location(site, o == null ? null : machine.names.name(ctx, o)),
                    () -> read(ctx, o, site, Jmm.Mode.PLAIN, siteId, machine.program.sites.sources(siteId)));
        }
        return read(
                ctx,
                o,
                site,
                site.isVolatile() ? Jmm.Mode.VOLATILE : Jmm.Mode.PLAIN,
                siteId,
                machine.program.sites.sources(siteId));
    }

    // ---- pending loads (Sandbox.pendingLoads): a load issued here, read at its value's first use ----

    /** A thread's load issued and not read yet: its object (null for a static) and site. */
    private record Pending(Object o, int site) {}

    /** Each thread's pending load, at most one. */
    private final Map<String, Pending> pending = new HashMap<>();
    /** What {@link #resolve} returns when the load at its site isn't pending: the value the issue read stands. */
    static final Object NOT_PENDING = new Object();

    /**
     * The issue of a plain load the rewriter split ({@code SiteRewriter}, pending loads): the null check, then a choice
     * between reading now (the usual: an ordinary {@link #read}) and leaving the load pending, which returns null for
     * the rewritten code to hold until {@link #resolve} reads it. Only one load per thread is pending; a thread with one
     * reads now. One still pending at its own site again was left by an exception between issue and use: it is dropped
     * (a load whose value nothing used).
     */
    Object issue(Ctx ctx, Object o, int siteId) {
        Site site = machine.site(siteId);
        if (!site.isStatic() && o == null) {
            throw machine.nulls().at(site);
        }
        Pending mine = pending.get(ctx.id());
        if (mine != null && mine.site == siteId) {
            pending.remove(ctx.id());
            mine = null;
        }
        if (mine == null
                && !site.isVolatile()
                && !site.isFinal()
                && !machine.initialising(ctx)
                && Engine.current() == ctx
                && ctx.choose(
                                "load of "
                                        + machine.program.sites.location(
                                                site, o == null ? null : machine.names.name(ctx, o)),
                                List.of("now", "at its first use"),
                                0.2)
                        == 1) {
            pending.put(ctx.id(), new Pending(o, siteId));
            return null;
        }
        return read(ctx, o, siteId);
    }

    /**
     * The value's first use (or a point a pending load may not pass): the load at {@code siteId}, if this thread left it
     * pending, is read now, through the model as any read; else {@link #NOT_PENDING}, and the value issued stands.
     */
    Object resolve(Ctx ctx, int siteId) {
        Pending mine = pending.get(ctx.id());
        if (mine == null || mine.site != siteId) {
            return NOT_PENDING;
        }
        pending.remove(ctx.id());
        return read(ctx, mine.o, siteId);
    }

    // ---- word tearing (JLS 17.7): a plain long or double as two 32-bit halves, as on a 32-bit JVM ----

    private boolean tears(Ctx ctx, Class<?> type) {
        return machine.config.memory().wordTearing()
                && (type == long.class || type == double.class)
                && !machine.initialising(ctx);
    }

    /** Two reads of the location, one for each half, in either order (a choice, made once both are read). */
    private Object torn(Ctx ctx, String location, Supplier<Object> read) {
        Object first = read.get();
        Object second = read.get();
        boolean highFirst =
                ctx.choose("the halves of the read of " + location, List.of("high half first", "low half first"), 0.5)
                        == 0;
        return halves(highFirst ? first : second, highFirst ? second : first);
    }

    /** {@code high}'s high 32 bits and {@code low}'s low 32 bits, as {@code high}'s type ({@code Long} or {@code Double}). */
    private static Object halves(Object high, Object low) {
        long bits = (bits(high) & 0xFFFF_FFFF_0000_0000L) | (bits(low) & 0xFFFF_FFFFL);
        return high instanceof Double ? (Object) Double.longBitsToDouble(bits) : (Object) bits;
    }

    private static long bits(Object v) {
        return v instanceof Double d ? Double.doubleToRawLongBits(d) : (Long) v;
    }

    /**
     * Which half of a torn write this is: {@code half} (1 high, 2 low; 0 the whole), or for -1, the first of the two,
     * chosen at its step.
     */
    private static int half(Ctx ctx, String location, int half) {
        return half >= 0
                ? half
                : ctx.choose(
                                "the halves of the write to " + location,
                                List.of("high half first", "low half first"),
                                0.5)
                        + 1;
    }

    /** What memory holds after half {@code half} (1 high, 2 low; 0 the whole) of a write of {@code value} over {@code old}. */
    private static Object written(Object old, Object value, int half) {
        return half == 0 ? value : half == 1 ? halves(value, old) : halves(old, value);
    }

    /** @param loadSite the site this load is, and {@code sources} the sites that produced {@code o} (for dependency ordering) */
    Object read(Ctx ctx, Object o, Site site, Jmm.Mode mode, int loadSite, int[] sources) {
        return read(ctx, o, site, mode, loadSite, sources, null);
    }

    /**
     * As {@link #read(Ctx, Object, Site, Jmm.Mode, int, int[])}, for a call that reads the field
     * ({@code Unsafe.getInt}, {@code VarHandle.getAcquire}, {@code AtomicIntegerFieldUpdater.get}): its step is named
     * {@code what}, the call, whatever the model, as every other path such a call takes names it. Null: {@code read},
     * the instruction's.
     */
    Object read(Ctx ctx, Object o, Site site, Jmm.Mode mode, int loadSite, int[] sources, String what) {
        if (!site.isStatic() && o == null) {
            throw machine.nulls().at(site);
        }
        if (site.isFinal()) {
            machine.uses.finalRead(ctx, o);
        }
        if (site.isFinal()
                && machine.model == null
                && !((machine.compiler.hoisting(site) || machine.compiler.compiled(site)) && !site.isStatic())) {
            if (site.seenUnwritten()) {
                // Whether it has been written yet is a race with the constructor.
                machine.compiler.plainStep = true;
                machine.step(
                        ctx,
                        Op.use(
                                        what == null ? "read" : what,
                                        machine.program.sites.location(site, machine.names.name(ctx, o)))
                                .at(site.where()));
                return machine.tso.isWaiting(ctx, o, site)
                        ? zero(site, machine.world.nodes.node(ctx))
                        : get(site, machine.world.nodes.node(ctx), o);
            }
            return get(
                    site,
                    machine.world.nodes.node(ctx),
                    o); // Only the JMM lets a final be seen unwritten; elsewhere it is constant once shared.
        }
        // Compiled, an instance final is a plain load to C2 (it trusts finals only of a few JDK classes, records and
        // hidden classes, and folds them only for a constant object): read through an escaped this, it may be kept in
        // a register and scheduled like any other.
        String location = machine.program.sites.location(site, o == null ? null : machine.names.name(ctx, o));
        barrierBefore(ctx, site.where(), mode, false);
        boolean promised = machine.model != null
                && machine.compiler.loadBuffering(site)
                && !site.isFinal()
                && loadSite >= 0
                && !machine.initialising(ctx)
                && (!machine.compiler.compiled(site) || machine.compiler.mayPromise(ctx, location))
                && machine.model.promises(ctx, o, machine.program.sites.key(site), mode, location);
        // A read that is promised its value puts that value at its location for others to read: a change.
        machine.compiler.plainStep = mode == Jmm.Mode.PLAIN; // Of a volatile field too, by a VarHandle: C2 moves it.
        String named = what == null ? "read" : what;
        machine.step(
                ctx,
                machine.barriers(
                        (promised ? Op.change(named, location) : Op.use(named, location)).at(site.where()),
                        Model.Accessing.LOAD,
                        mode));
        // The instruction's own read alone: C2 leaves a VarHandle's or an updater's where it is.
        boolean early = what == null
                && site.isVolatile()
                && mode == Jmm.Mode.VOLATILE
                && machine.compiler.volatileEarly(ctx, site);
        long loadsSince = early ? machine.compiler.lastLoadBarrier(ctx) : 0;
        if (mode != Jmm.Mode.PLAIN) {
            machine.compiler.barrier(ctx); // What comes after a volatile read is read again.
            machine.uses.access(ctx, location, mode, true, false);
        }
        if (machine.model != null) {
            Object seen = machine.model.read(
                    ctx,
                    o,
                    machine.program.sites.key(site),
                    get(site, machine.world.nodes.node(ctx), o),
                    mode,
                    loadSite,
                    sources,
                    machine.initialising(ctx),
                    location,
                    site.isFinal() ? site.owner() : null);
            // The JMM hoists its own reads; under ARM (the CPU) the JIT's register copy is the machine's, as under
            // SEQUENTIAL.
            return machine.compiler.hoisting(site)
                            && machine.compiler.keepsRegisterCopies()
                            && mode == Jmm.Mode.PLAIN
                            && !(site.isFinal() && site.isStatic())
                    ? machine.compiler.hoisted(ctx, o, site, loadSite, seen, location)
                    : seen;
        }
        Object value = null;
        boolean buffered = false;
        Object own = machine.compiler.held(ctx, o, site, loadSite);
        if (own != Tso.NOT_BUFFERED) {
            value = own;
            buffered = true;
        }
        if (!buffered) {
            own = machine.tso.forwarded(ctx, o, site);
            if (own != Tso.NOT_BUFFERED) {
                value = own;
                buffered = true;
            }
        }
        if (!buffered) {
            value = site.seenUnwritten() && machine.tso.isWaiting(ctx, o, site)
                    ? zero(site, machine.world.nodes.node(ctx))
                    : get(site, machine.world.nodes.node(ctx), o);
            Object open = machine.compiler.promised(ctx, o, site, loadSite);
            if (early) {
                value = machine.compiler.volatileRead(
                        ctx, o, machine.program.sites.key(site), value, loadSite, sources, location, loadsSince);
            } else if (open != CompilerLayer.NO_PROMISE) {
                value = open; // Read again before the write it was promised: the same load to C2, or after it.
            } else if ((machine.compiler.compiled(site) || machine.compiler.loadScheduling())
                    && mode == Jmm.Mode.PLAIN
                    && !machine.initialising(ctx)) {
                // Where load scheduling is on for some class's code, a load in code it is off for is still recorded
                // (reordered, with no choice): the loads it is on for are bound by what this one saw.
                Object ahead = machine.compiler.compiled(site)
                        ? machine.compiler.promise(ctx, o, site, loadSite, value, location)
                        : CompilerLayer.NO_PROMISE;
                value = ahead != CompilerLayer.NO_PROMISE
                        ? ahead
                        : !machine.compiler.loadScheduling()
                                ? value
                                : machine.compiler.reordered(
                                        ctx,
                                        o,
                                        machine.program.sites.key(site),
                                        value,
                                        loadSite,
                                        sources,
                                        location,
                                        machine.compiler.compiled(site) && machine.compiler.loadScheduling(site));
            }
        }
        return machine.compiler.hoisting(site) && mode == Jmm.Mode.PLAIN
                ? machine.compiler.hoisted(ctx, o, site, loadSite, value, location)
                : value;
    }

    /** A call into instrumented code is about to be made: its arguments' sources, for its callee's parameters. */
    void handOver(Ctx ctx, int site) {
        if (machine.model != null) {
            machine.model.handOver(ctx, machine.program.sites.handOver(site));
        }
    }

    void parameter(Ctx ctx, Object value, int site) {
        if (machine.model != null) {
            machine.model.parameter(ctx, value, machine.program.sites.parameter(site));
        }
    }

    void write(Ctx ctx, Object o, Object value, int siteId) {
        Site site = machine.site(siteId);
        machine.faults.internalError(ctx, site);
        if (machine.config.memory().wordTearing()
                && !site.isVolatile()
                && tears(ctx, handle(site, machine.world.nodes.node(ctx)).varType())) {
            write(ctx, o, value, site, Jmm.Mode.PLAIN, 3 - write(ctx, o, value, site, Jmm.Mode.PLAIN, -1, null), null);
            return;
        }
        write(ctx, o, value, site, site.isVolatile() ? Jmm.Mode.VOLATILE : Jmm.Mode.PLAIN);
    }

    void write(Ctx ctx, Object o, Object value, Site site, Jmm.Mode mode) {
        write(ctx, o, value, site, mode, 0, null);
    }

    /**
     * A write by a call ({@code Unsafe.putInt}, {@code VarHandle.setRelease}): its step is named {@code what}, the
     * call, whatever the model ({@link #read(Ctx, Object, Site, Jmm.Mode, int, int[], String)}).
     */
    void write(Ctx ctx, Object o, Object value, Site site, Jmm.Mode mode, String what) {
        write(ctx, o, value, site, mode, 0, what);
    }

    /**
     * @param half which half of a torn write this is ({@link #half}); 0 for the whole. Returns the half written.
     * @param what the call that writes, or null for the instruction: {@code write}, or under X86_64 {@code store}
     */
    private int write(Ctx ctx, Object o, Object value, Site site, Jmm.Mode mode, int half, String what) {
        if (!site.isStatic() && o == null) {
            throw machine.nulls().at(site);
        }
        String location = machine.program.sites.location(site, o == null ? null : machine.names.name(ctx, o));
        // Under X86_64 memory changes when the buffer steps, but the store declares the location: when it is made
        // decides when that can be.
        barrierBefore(ctx, site.where(), mode, true);
        machine.compiler.plainStep = mode == Jmm.Mode.PLAIN; // Of a volatile field too, by a VarHandle: C2 moves it.
        machine.step(
                ctx,
                machine.barriers(
                        machine.tso.stored(
                                ctx,
                                Op.change(what != null ? what : machine.tso.on ? "store" : "write", location)
                                        .at(site.where())),
                        Model.Accessing.STORE,
                        mode));
        machine.uses.access(ctx, location, mode, false, true);
        if (mode != Jmm.Mode.PLAIN) {
            machine.compiler.barrier(ctx); // No load is kept in a register across it, nor scheduled above it.
        }
        half = half(ctx, location, half);
        if (half != 0) {
            value = written(
                    get(site, machine.world.nodes.node(ctx), o),
                    value,
                    half); // X86_64 refuses tearing: memory is what the half goes over.
            before = null; // Half a write: what the location then holds is not the value.
        } else {
            Class<?> type = handle(site, machine.world.nodes.node(ctx)).varType();
            rewrote(ctx, location, stored(type, value), type.isPrimitive());
        }
        if (machine.model != null) {
            // Memory holds the latest write; the model decides what each read returns. It is told the value as
            // memory holds it (a boolean, not the int the JVM's stack had).
            Object old = get(site, machine.world.nodes.node(ctx), o);
            set(site, machine.world.nodes.node(ctx), o, value);
            Object written = get(site, machine.world.nodes.node(ctx), o);
            Object holds = machine.model.write(
                    ctx, o, machine.program.sites.key(site), old, written, mode, machine.initialising(ctx), site.id());
            if (holds != written) {
                set(
                        site,
                        machine.world.nodes.node(ctx),
                        o,
                        holds); // Placed before later writes: memory keeps the last.
            }
            return half;
        }
        if (!machine.tso.on || machine.initialising(ctx)) {
            set(site, machine.world.nodes.node(ctx), o, value);
            return half;
        }
        Tso.Store store = new Tso.Store(site, machine.world.nodes.node(ctx), o, -1, value, location);
        if (mode == Jmm.Mode.PLAIN && machine.compiler.holds(ctx, store)) {
            return half; // Held back until the thread's promises are kept (compilerPromise).
        }
        machine.tso.buffered(ctx, store, mode == Jmm.Mode.PLAIN);
        machine.afterStore(ctx, mode); // HotSpot follows a volatile store with a locked instruction.
        return half;
    }

    // ---- array elements: each a location, named by its array and index ----

    VarHandle element(Object array) {
        return elements.computeIfAbsent(array.getClass(), MethodHandles::arrayElementVarHandle);
    }

    /** {@link #checkIndex(Object, int)} for the instruction at a site, which a null's exception names. */
    private void checkIndex(Object array, int index, int siteId) {
        if (array == null) {
            throw machine.nulls().at(machine.site(siteId));
        }
        checkIndex(array, index);
    }

    static int checkIndex(Object array, int index) {
        if (array == null) {
            throw new NullPointerException();
        }
        int length = Array.getLength(array);
        if (index < 0 || index >= length) {
            throw new ArrayIndexOutOfBoundsException("Index " + index + " out of bounds for length " + length);
        }
        return index;
    }

    /** An array element's value, as the memory model has the thread see it (boxed: a boolean array's as a Boolean). */
    Object arrayRead(Ctx ctx, Object array, int index, int siteId) {
        return arrayRead(ctx, array, index, siteId, siteId);
    }

    /** @param loadSite the load's own site for the model (-1: none, as for an {@code Unsafe} call), {@code siteId} where it is */
    Object arrayRead(Ctx ctx, Object array, int index, int siteId, int loadSite) {
        return arrayRead(ctx, array, index, siteId, loadSite, null);
    }

    /**
     * As {@link #arrayRead(Ctx, Object, int, int, int)}, for a call that reads the element: its step is named
     * {@code what}, the call ({@code VarHandle.get}, {@code Unsafe.getReference}), whatever the model; null:
     * {@code read}, the instruction's.
     */
    Object arrayRead(Ctx ctx, Object array, int index, int siteId, int loadSite, String what) {
        if (array != null && tears(ctx, array.getClass().getComponentType())) {
            checkIndex(array, index, siteId);
            return torn(
                    ctx,
                    machine.names.name(ctx, array) + "[" + index + "]",
                    () -> arrayReadWhole(ctx, array, index, siteId, loadSite, what));
        }
        Object value = arrayReadWhole(ctx, array, index, siteId, loadSite, what);
        if (machine.compiler.keepsRegisterCopies() && machine.compiler.hoistingAt(siteId)) {
            machine.compiler.gave(ctx, array, index, loadSite, value);
        }
        return value;
    }

    private Object arrayReadWhole(Ctx ctx, Object array, int index, int siteId, int loadSite, String what) {
        machine.faults.internalError(ctx, machine.site(siteId));
        checkIndex(array, index, siteId);
        String location = machine.names.name(ctx, array) + "[" + index + "]";
        machine.step(
                ctx,
                Op.use(what == null ? "read" : what, location)
                        .at(machine.site(siteId).where()));
        Object actual = element(array).get(array, index);
        if (machine.model != null) {
            return machine.model.read(
                    ctx,
                    array,
                    "[" + index + "]",
                    actual,
                    Jmm.Mode.PLAIN,
                    loadSite,
                    null,
                    machine.initialising(ctx),
                    location,
                    null);
        }
        Object own = machine.tso.forwarded(ctx, array, index, actual);
        if (own != Tso.NOT_BUFFERED) {
            return own;
        }
        return machine.compiler.loadScheduling() && !machine.initialising(ctx)
                ? machine.compiler.reordered(
                        ctx,
                        array,
                        "[" + index + "]",
                        actual,
                        loadSite,
                        null,
                        location,
                        machine.compiler.loadScheduling(machine.site(siteId)))
                : actual;
    }

    /** Copies longer than this are the JVM's own, one step. */
    static final int MODELLED_COPY = 4096;

    /**
     * {@code System.arraycopy} in the program's code: element by element, each a read and a write of the model's
     * (a copy can be torn, and read stale), after the JVM's own checks and exceptions. Overlapping copies go the
     * way that keeps them right, as the JVM's does.
     */
    void arraycopy(Ctx ctx, Object src, int srcPos, Object dest, int destPos, int length, int siteId) {
        System.arraycopy(
                src, srcPos, dest, destPos, 0); // Nulls, non-arrays, mismatched types: the JVM's own exceptions.
        if (length < 0
                || srcPos < 0
                || destPos < 0
                || srcPos > Array.getLength(src) - length
                || destPos > Array.getLength(dest) - length) {
            System.arraycopy(src, srcPos, dest, destPos, length); // Throws, copying nothing.
            return;
        }
        if (length == 0 || machine.initialising(ctx)) {
            System.arraycopy(src, srcPos, dest, destPos, length);
            return;
        }
        if (length > MODELLED_COPY) {
            machine.drain(ctx);
            machine.step(
                    ctx,
                    Op.change("System.arraycopy", Op.ANYTHING)
                            .at(machine.site(siteId).where()));
            if (machine.model != null) {
                machine.model.fence(ctx, Model.Fence.FULL);
            }
            System.arraycopy(src, srcPos, dest, destPos, length);
            return;
        }
        Class<?> component = dest.getClass().getComponentType();
        boolean refs = !component.isPrimitive();
        boolean down = src == dest && destPos > srcPos;
        boolean overlaps = src == dest && Math.abs(destPos - srcPos) < length;
        if (!overlaps && length > 1 && machine.config.jvm().bulkCopyOrder()) {
            // Sandbox.bulkCopyOrder: a copy stub may go either way; ascending is the usual.
            down = ctx.choose("order of System.arraycopy", java.util.List.of("ascending", "descending"), 0.3) == 1;
        }
        for (int k = 0; k < length; k++) {
            int j = down ? length - 1 - k : k;
            Object v = arrayRead(ctx, src, srcPos + j, siteId);
            if (refs && v != null && !component.isInstance(v)) {
                throw new ArrayStoreException("arraycopy: element type mismatch: can not cast one of the elements of "
                        + src.getClass().getComponentType().getName() + "[] to the type of the destination array, "
                        + component.getName());
            }
            arrayWrite(ctx, dest, destPos + j, v, siteId);
        }
    }

    /**
     * Before {@code System.arraycopy} in the code of a copy of one of the JDK's classes, which is part of the thread's last
     * step: a search is told of the elements it reads and writes, which are memory's, so the thread's own stores go there
     * first.
     */
    void copysArraycopy(Ctx ctx, Object src, int srcPos, Object dest, int destPos, int length) {
        CrossingsRt.arrays();
        if (length <= 0
                || machine.initialising(ctx)
                || src == null
                || dest == null
                || !src.getClass().isArray()
                || !dest.getClass().isArray()
                || srcPos < 0
                || destPos < 0
                || srcPos > Array.getLength(src) - length
                || destPos > Array.getLength(dest) - length) {
            return; // Copies nothing: the JVM's own exceptions.
        }
        machine.engine().unseen(elements("System.arraycopy", false, ctx, src, srcPos, length));
        readUnseen(ctx, src, srcPos, length);
        machine.engine().unseen(elements("System.arraycopy", true, ctx, dest, destPos, length));
    }

    /**
     * Before the run's own code writes {@code length} elements of the program's {@code array}, as part of a call's last step.
     * More than {@link #NAMED_ELEMENTS} are not told to the search, to which each such step would conflict with every other.
     */
    void arrayFilled(Ctx ctx, String what, Object array, int from, int length) {
        if (length > 0 && !machine.initialising(ctx)) {
            CrossingsRt.arrays();
            if (length <= NAMED_ELEMENTS) {
                machine.engine().unseen(elements(what, true, ctx, array, from, length));
            }
            writesUnseen(ctx, array, from, length);
        }
    }

    /** Before the run's own code reads them, as {@link #arrayFilled}: no later read of the program's is older. */
    void arrayRead(Ctx ctx, String what, Object array, int from, int length) {
        if (length > 0 && !machine.initialising(ctx)) {
            CrossingsRt.arrays();
            if (length <= NAMED_ELEMENTS) {
                machine.engine().unseen(elements(what, false, ctx, array, from, length));
            }
            readUnseen(ctx, array, from, length);
        }
    }

    /** Before the JDK's code reads all of the program's {@code array} for the hash of a list or a buffer over it: a step. */
    void hashed(Ctx ctx, Object array) {
        int length = Array.getLength(array);
        if (length > 0 && !machine.initialising(ctx)) {
            machine.step(ctx, elements("hashCode", false, ctx, array, 0, length));
            readUnseen(ctx, array, 0, length);
        }
    }

    /** The JDK's code reads elements of {@code array}, unseen, in a call that is no step on them: no later read is older. */
    void readUnseen(Ctx ctx, Object array) {
        if (!machine.initialising(ctx)) {
            readUnseen(ctx, array, 0, Array.getLength(array));
        }
    }

    /** Tells the model that code nobody sees inside reads elements of an array: {@link Model#readUnseen}. */
    private void readUnseen(Ctx ctx, Object array, int from, int length) {
        if (array == null) {
            return;
        }
        String[] elements = null; // All of a longer one's.
        if (length <= NAMED_ELEMENTS) {
            elements = new String[length];
            for (int i = 0; i < length; i++) {
                elements[i] = "[" + (from + i) + "]";
            }
        }
        readUnseen(ctx, array, elements);
    }

    /** {@link #readUnseen(Ctx, Object, int, int)}, of an object's fields or an array's elements by their keys; null: all. */
    private void readUnseen(Ctx ctx, Object o, String[] fields) {
        if (machine.model != null) {
            machine.model.readUnseen(ctx, o, fields);
        }
        machine.compiler.readUnseen(ctx, o, fields);
    }

    /**
     * Code nobody sees inside has read what one of the JDK's atomics holds, by volatile reads: they acquire what they saw
     * released, and come after the thread's own volatile writes.
     */
    void readAtomic(Ctx ctx, Object atomic) {
        readUnseen(ctx, atomic, null);
        if (machine.model != null) {
            machine.model.fence(ctx, Model.Fence.FULL);
        }
    }

    /** {@link Model#readByTheJvm}. */
    void readByTheJvm(Ctx ctx, Object o, String field) {
        if (machine.model != null && !machine.initialising(ctx)) { // Of null, or out of bounds, it throws: nothing is known there.
            machine.model.readByTheJvm(ctx, o, field);
        }
    }

    /** Tells the model that such code writes an array: {@link Model#writesUnseen}. Not of one longer than a copy it follows. */
    private void writesUnseen(Ctx ctx, Object array, int length) {
        writesUnseen(ctx, array, 0, length);
    }

    private void writesUnseen(Ctx ctx, Object array, int from, int length) {
        if (machine.model == null || length == 0 || length > MODELLED_COPY) {
            return;
        }
        VarHandle element = element(array);
        Map<String, Object> elements = new LinkedHashMap<>();
        for (int i = from; i < from + length; i++) {
            elements.put("[" + i + "]", element.get(array, i));
        }
        machine.model.writesUnseen(ctx, array, elements);
    }

    private Op elements(String what, boolean writes, Ctx ctx, Object array, int from, int length) {
        if (length > NAMED_ELEMENTS) {
            return writes ? Op.change(what, Op.ANYTHING) : Op.use(what, Op.ANYTHING);
        }
        String name = machine.names.name(ctx, array);
        String[] targets = new String[length];
        for (int i = 0; i < length; i++) {
            targets[i] = name + "[" + (from + i) + "]";
        }
        return touching(what, writes, targets);
    }

    /** Elements a step names one by one; an array with more is anything. */
    private static final int NAMED_ELEMENTS = 64;

    /**
     * A call hands arrays to code not stepped inside: one step on all their elements, which the call then reads or writes
     * in memory, so the thread's own stores go there first.
     *
     * @param step whether it is a step of its own, or part of the thread's last
     */
    void arraysGiven(Ctx ctx, Object a, Object b, boolean writes, boolean step, int siteId) {
        int first = a == null ? 0 : Array.getLength(a), second = b == null || b == a ? 0 : Array.getLength(b);
        if (first + second == 0 || machine.initialising(ctx)) {
            return;
        }
        machine.drain(ctx);
        Site s = machine.site(siteId);
        String what = s.owner().substring(s.owner().lastIndexOf('.') + 1) + "." + s.name();
        Op op;
        if (first + second > NAMED_ELEMENTS) {
            op = writes ? Op.change(what, Op.ANYTHING) : Op.use(what, Op.ANYTHING);
        } else {
            String[] targets = new String[first + second];
            for (int i = 0; i < targets.length; i++) {
                Object array = i < first ? a : b;
                targets[i] = machine.names.name(ctx, array) + "[" + (i < first ? i : i - first) + "]";
            }
            op = touching(what, writes, targets);
        }
        if (step) {
            machine.step(ctx, op.at(s.where()));
        } else {
            machine.engine().unseen(op);
        }
        readUnseen(ctx, a, 0, first);
        if (second > 0) {
            readUnseen(ctx, b, 0, second);
        }
        if (writes) {
            writesUnseen(ctx, a, first);
            writesUnseen(ctx, b, second);
        }
    }

    private static Op touching(String what, boolean writes, String[] targets) {
        Op op = writes ? Op.change(what, targets[0]) : Op.use(what, targets[0]);
        for (int i = 1; i < targets.length; i++) {
            op = writes ? op.changing(targets[i]) : op.using(targets[i]);
        }
        return op;
    }

    /** The names of a class's instance fields that can change, its superclasses' too. */
    private static final ClassValue<String[]> FIELDS = new ClassValue<>() {
        @Override
        protected String[] computeValue(Class<?> c) {
            List<String> names = new ArrayList<>();
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if ((f.getModifiers() & (java.lang.reflect.Modifier.STATIC | java.lang.reflect.Modifier.FINAL))
                            == 0) {
                        names.add("." + f.getName());
                    }
                }
            }
            return names.toArray(String[]::new);
        }
    };

    /** {@code super.clone()}: one step that reads the fields, which the JVM then copies from memory. */
    void copiesFields(Ctx ctx, Object o, int siteId) {
        if (o == null || o.getClass().isArray() || machine.initialising(ctx)) {
            return;
        }
        String[] fields = FIELDS.get(o.getClass());
        if (fields.length == 0) {
            readUnseen(ctx, o, null); // Its finals.
            return;
        }
        machine.drain(ctx);
        String name = machine.names.name(ctx, o);
        String[] targets = new String[fields.length];
        for (int i = 0; i < fields.length; i++) {
            targets[i] = name + fields[i];
        }
        machine.step(
                ctx,
                touching("Object.clone", false, targets).at(machine.site(siteId).where()));
        readUnseen(ctx, o, null);
    }

    /** {@code GETFIELD} or {@code GETSTATIC} whose value can't be cast back ({@link Casts}): the step; the JVM reads. */
    void readStep(Ctx ctx, Object o, int siteId) {
        Site site = machine.site(siteId);
        if (!site.isStatic() && o == null) {
            throw machine.nulls().at(site);
        }
        machine.drain(ctx); // The value read is memory's, so the thread's own stores must be there.
        String location = machine.program.sites.location(site, o == null ? null : machine.names.name(ctx, o));
        machine.step(ctx, Op.use("read", location).at(site.where()));
        if (!machine.initialising(ctx)) {
            readUnseen(ctx, o, new String[] {machine.program.sites.key(site)});
        }
    }

    /** {@code AALOAD} where the rewriter couldn't tell the element's type: the step, and the load is the JVM's own. */
    void arrayReadStep(Ctx ctx, Object array, int index, int siteId) {
        checkIndex(array, index, siteId);
        machine.drain(ctx); // The value read is memory's, so the thread's own stores must be there.
        machine.step(
                ctx,
                Op.use("read", machine.names.name(ctx, array) + "[" + index + "]")
                        .at(machine.site(siteId).where()));
        if (!machine.initialising(ctx)) {
            readUnseen(ctx, array, index, 1);
        }
    }

    void arrayWrite(Ctx ctx, Object array, int index, Object value, int siteId) {
        arrayWrite(ctx, array, index, value, siteId, (String) null);
    }

    /**
     * An element written by a call ({@code VarHandle.set}, {@code Unsafe.putReference}): its step is named
     * {@code what}, the call, whatever the model; null: {@code write}, or under X86_64 {@code store}, the
     * instruction's.
     */
    void arrayWrite(Ctx ctx, Object array, int index, Object value, int siteId, String what) {
        if (array != null && tears(ctx, array.getClass().getComponentType())) {
            checkIndex(array, index, siteId);
            arrayWrite(
                    ctx, array, index, value, siteId, 3 - arrayWrite(ctx, array, index, value, siteId, -1, what), what);
            return;
        }
        arrayWrite(ctx, array, index, value, siteId, 0, what);
    }

    private int arrayWrite(Ctx ctx, Object array, int index, Object value, int siteId, int half, String what) {
        machine.faults.internalError(ctx, machine.site(siteId));
        checkIndex(array, index, siteId);
        Class<?> type = array.getClass().getComponentType();
        value = stored(type, value); // The JVM's stack has only ints for the small types.
        if (value != null && !type.isPrimitive() && !type.isInstance(value)) {
            throw new ArrayStoreException(value.getClass().getName());
        }
        String location = machine.names.name(ctx, array) + "[" + index + "]";
        machine.step(
                ctx,
                machine.tso.stored(
                        ctx,
                        Op.change(what != null ? what : machine.tso.on ? "store" : "write", location)
                                .at(machine.site(siteId).where())));
        half = half(ctx, location, half);
        if (half != 0) {
            value = written(element(array).get(array, index), value, half);
            before = null;
        } else {
            rewrote(ctx, location, value, type.isPrimitive());
        }
        if (machine.model != null) {
            Object old = element(array).get(array, index);
            element(array).set(array, index, value);
            Object written = element(array).get(array, index);
            Object holds = machine.model.write(
                    ctx, array, "[" + index + "]", old, written, Jmm.Mode.PLAIN, machine.initialising(ctx), -1);
            if (holds != written) {
                element(array).set(array, index, holds); // Placed before later writes: memory keeps the last.
            }
        } else if (!machine.tso.on || machine.initialising(ctx)) {
            element(array).set(array, index, value);
        } else {
            machine.tso.buffered(
                    ctx,
                    new Tso.Store(machine.site(siteId), machine.world.nodes.node(ctx), array, index, value, location),
                    true);
        }
        return half;
    }

    /**
     * Per location, the last step to change it (in the order steps were taken, which is the order of the writes to one
     * location: memory takes them in that order, and a store buffer keeps one thread's in its order): which thread
     * took it, and the value it wrote ({@link #NOT_KNOWN} for anything but a store of a value, see {@link #rewrote}): a
     * primitive boxed, a reference weakly (nothing here may keep an object of the program's alive for the host's
     * collector). Bounded: past {@link #LAST_WRITES} locations it starts again, and a write it has forgotten is a change.
     */
    private Map<String, LastWrite> lastWrites = new HashMap<>();

    private static final int LAST_WRITES = 1 << 16;

    private record LastWrite(String thread, Object value) {}

    private static final Object NOT_KNOWN = new Object();
    /** What {@link #lastWrites} held for the location the step just taken changes first, for {@link #rewrote}. */
    private LastWrite before;

    /**
     * {@code map} without its entries: cleared, or, if it holds many, a new one. A map keeps the table it grew, and to
     * clear it takes a time that goes with the table: once a run had written to tens of thousands of locations, each of
     * its later calls into the JDK would pay for them all.
     */
    static <K, V> Map<K, V> emptied(Map<K, V> map) {
        if (map.size() > 64) {
            return new HashMap<>();
        }
        map.clear();
        return map;
    }

    /** Keeps {@link #lastWrites} up to date with a step about to be taken. */
    void writing(Ctx ctx, Op op) {
        before = null;
        if (!op.changesAnything()) {
            return;
        }
        int touches = op.touchCount();
        for (int i = 0; i < touches; i++) {
            if (!op.touchChanges(i)) {
                continue;
            }
            Object target = op.touchTarget(i);
            if (target == Op.ANYTHING) {
                lastWrites = emptied(lastWrites); // Code nobody sees inside may have written anything.
            } else if (target instanceof String location) {
                if (lastWrites.size() >= LAST_WRITES) {
                    lastWrites = emptied(lastWrites);
                }
                LastWrite was = lastWrites.put(location, new LastWrite(ctx.id(), NOT_KNOWN));
                if (target == op.target()) {
                    before = was;
                }
            }
        }
    }

    /**
     * The step just taken stored {@code value} to {@code location}, in any mode. If the last write to the location was
     * this thread's own, of the same value (a primitive by its bits, a reference by identity), this one changes
     * nothing anyone can see that the last one didn't already: the location holds that value, as this thread sees it
     * and as every other thread will once the last one reaches it. It stays a write for the memory model (its store
     * buffer, its order, what a volatile or release write publishes); only for spin detection it is no change
     * ({@link Ctx#unchanged}), so that a loop that says "waiting" every time round ({@code while (!ready) waiting =
     * true;}) is seen to wait. A write by any other thread in between, or code nobody sees inside, makes it a change.
     */
    void rewrote(Ctx ctx, String location, Object value, boolean primitive) {
        LastWrite was = before;
        before = null;
        lastWrites.put(
                location, new LastWrite(ctx.id(), primitive || value == null ? value : new WeakReference<>(value)));
        if (was != null
                && was.thread().equals(ctx.id())
                && was.value() != NOT_KNOWN
                && !machine.initialising(ctx)
                && (primitive
                        ? Atomics.same(was.value(), value)
                        : value == null
                                ? was.value() == null
                                : was.value() instanceof WeakReference<?> w && w.get() == value)) {
            ctx.unchanged();
        }
    }

    /** As the JVM stores it: a boolean, byte, char or short from the int the stack had. */
    static Object stored(Class<?> type, Object value) {
        if (value instanceof Integer i && type != int.class && type.isPrimitive()) {
            return type == boolean.class
                    ? (Object) ((i & 1) != 0)
                    : type == byte.class
                            ? (Object) (byte) (int) i
                            : type == char.class
                                    ? (Object) (char) (int) i
                                    : type == short.class ? (Object) (short) (int) i : value;
        }
        return value;
    }

    /**
     * A final field about to be written by the JVM, in a constructor: a step, so that a reference that escaped the
     * constructor can be read, by another thread, before it (under any model: the field is then its default).
     */
    void finalWriting(Ctx ctx, Object o, int siteId) {
        Site site = machine.site(siteId);
        Op op = Op.change("write", machine.program.sites.location(site, machine.names.name(ctx, o)))
                .at(site.where());
        machine.compiler.plainStep = true;
        machine.step(ctx, site.seenUnwritten() ? machine.tso.stored(ctx, op) : op);
    }

    /**
     * A final field just written by the JVM, in a constructor: under the JMM a write in the field's history (from
     * its default), which a reader may not yet see until the freeze is published to it. Under X86_64 it waits behind the
     * thread's other stores ({@link Tso#finalWritten}). Elsewhere nothing.
     */
    void finalWritten(Ctx ctx, Object o, int siteId) {
        if (machine.engine().over()) {
            return;
        }
        Site site = machine.site(siteId);
        if (machine.model == null) {
            if (machine.tso.on && site.seenUnwritten() && !machine.initialising(ctx)) {
                Node node = machine.world.nodes.node(ctx);
                String location = machine.program.sites.location(site, machine.names.name(ctx, o));
                machine.tso.finalWritten(ctx, o, site, location, zero(site, node), get(site, node, o));
            }
            return;
        }
        Object value = get(site, machine.world.nodes.node(ctx), o);
        Object zero = zero(site, machine.world.nodes.node(ctx));
        machine.model.write(
                ctx, o, machine.program.sites.key(site), zero, value, Jmm.Mode.PLAIN, machine.initialising(ctx), -1);
    }

    /** The value a field has before it is written. */
    private Object zero(Site site, Node node) {
        Class<?> type = handle(site, node).varType();
        return type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0) : null;
    }

    /** The end of a constructor: under the JMM, the final fields {@code declaringClass} declares freeze. */
    void freeze(Ctx ctx, Object o, String declaringClass) {
        machine.compiler.storeBarrier(ctx); // HotSpot's barrier after a constructor that wrote a final.
        machine.uses.freeze(ctx, o);
        if (machine.model != null && !machine.engine().over()) {
            machine.model.freeze(ctx, o, declaringClass, machine.initialising(ctx));
        }
    }

    /** The end of a constructor that wrote a volatile field: a barrier where the JVM puts one (POWER). */
    void volatileConstructorEnd(Ctx ctx) {
        if (machine.model != null && !machine.engine().over() && !machine.initialising(ctx)) {
            machine.model.volatileConstructorEnd(ctx);
        }
    }

    /** The last number {@link #stepOrder} gave. */
    private final AtomicLong stepOrder = new AtomicLong();

    /**
     * {@code Guest.stepOrder}: the next number, if the order of the run's steps is the order in which their effects
     * happen, as under SEQUENTIAL with no compiler layer; else -1. One thread runs at a time, between its steps too, so the
     * numbers fall in step order. Not a step or a choice.
     */
    long stepOrder() {
        boolean stepOrderIsEffectOrder = !machine.tso.on
                && machine.model == null
                && !machine.compiler.hoisting()
                && !machine.compiler.compiled();
        return stepOrderIsEffectOrder ? stepOrder.incrementAndGet() : -1;
    }
}
