package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * The JDK's atomics left outside the sandbox ({@code AtomicInteger} and the like, their arrays and their field
 * updaters), whose operations the rewriter routes here. Each operation becomes a step on the location it touches,
 * read or written through the memory model in the operation's own mode, with the real operation made on memory; under
 * X86_64 a plain or release write waits in the thread's store buffer as the same field's {@code PUTFIELD} would.
 */
final class Atomics {
    private final Machine machine;

    Atomics(Machine machine) {
        this.machine = machine;
    }

    /**
     * Whether two values are the same, as a compare-and-set compares them: a reference by identity, a boxed primitive
     * by value (never a guest's {@code equals}), a float or a double by its bits: two NaNs can differ.
     */
    static boolean same(Object a, Object b) {
        if (a == b) {
            return true;
        }
        return switch (a) {
            case Float f -> b instanceof Float g && Float.floatToRawIntBits(f) == Float.floatToRawIntBits(g);
            case Double d -> b instanceof Double e && Double.doubleToRawLongBits(d) == Double.doubleToRawLongBits(e);
            case Number n -> n.equals(b);
            case Boolean x -> x.equals(b);
            case Character c -> c.equals(b);
            case null, default -> false;
        };
    }

    /**
     * Whether a read-modify-write that returned {@code result} wrote. A get-and-set of the value already there did, and
     * releases as any write does, so whether the value changed doesn't say. Only a compare-and-set or exchange can
     * not write: its answer says, or the value it saw, which is what it {@code expected} if it wrote.
     */
    static boolean wrote(String op, Object result, Object expected, boolean primitive) {
        if (op.contains("ompareAndExchange")) {
            return primitive ? same(result, expected) : result == expected;
        }
        return !op.contains("ompareAnd") || Boolean.TRUE.equals(result);
    }

    /**
     * After the step of {@code op}, a read-modify-write that returned {@code result}: a compare-and-set that failed, or a
     * get-and-set that put back the value it found ({@code while (lock.getAndSet(true))}), changed nothing that anyone
     * waits for, which is what a spin loop around it wants known ({@link Ctx#unchanged}). For the memory model the latter
     * wrote all the same ({@link #wrote}).
     *
     * @param operand what it sets, or null if it takes nothing
     */
    static Object tried(Machine machine, Ctx ctx, String op, Object result, Object operand, boolean primitive) {
        boolean putBack = op.startsWith("getAndSet") && (primitive ? same(result, operand) : result == operand);
        if (putBack) {
            machine.tried(ctx, false);
            return result;
        }
        return machine.tried(ctx, result);
    }

    /**
     * Whether a weak compare-and-set fails spuriously here: only if asked for ({@code Scenario.spuriousCasFailures}),
     * only one that would have succeeded, and as the oracle chooses. {@code code}: the class whose code calls it
     * ({@link Sites.Site#codeId}), for {@code Sandbox.spuriousCasFailures(scope)}; -1 where it isn't known (through
     * {@code Unsafe}): as for the whole program.
     */
    boolean spuriousFailure(Ctx ctx, String mode, Object current, Object expected, String location, int code) {
        return spurious(ctx, mode, same(current, expected), location, code);
    }

    /** {@link #spuriousFailure}, given whether the compare-and-set would succeed. */
    boolean spurious(Ctx ctx, String mode, boolean wouldSucceed, String location, int code) {
        return machine.config.memory().on(ScopedAnomaly.SPURIOUS_CAS)
                && mode.startsWith("weakCompareAndSet")
                && !machine.initialising(ctx)
                && wouldSucceed
                && machine.compiler.inScope(code, ScopedAnomaly.SPURIOUS_CAS)
                && ctx.choose(
                                "a spurious failure of " + mode + " on " + location,
                                List.of("succeeds", "fails spuriously"),
                                0.3)
                        == 1;
    }

    /**
     * Before an operation on one of the JDK's atomics: a scheduling point that says which, on what. The operation
     * itself is the JDK's own, made at once after it: atomic in the run because nothing else steps meanwhile. On
     * x86 every one of them is a locked instruction or a volatile access, so the thread's stores go first.
     */
    void atomic(Ctx ctx, Object atomic, boolean changes, String what, int siteId) {
        machine.drain(ctx);
        String location = machine.names.name(ctx, atomic) + ".value";
        machine.step(
                ctx,
                (changes ? Op.change(what, location) : Op.use(what, location))
                        .at(machine.site(siteId).where()));
        if (machine.model != null) { // A volatile variable: whoever touches it has seen what everyone before it had.
            machine.model.acquire(ctx, atomic);
            machine.model.release(ctx, atomic);
        }
        machine.uses.access(ctx, location, Jmm.Mode.VOLATILE, true, true);
    }

    /** Field updaters the program made: the field each updates (declaring class's binary name, field name). */
    static final Map<Object, String[]> UPDATERS = Collections.synchronizedMap(new WeakHashMap<>());

    /** An operation of one of the JDK's public atomic classes. */
    private record AtomicOp(Class<?> base, String name, String desc) {}

    private static final Map<AtomicOp, ArrayCall> ATOMIC_OPS = new ConcurrentHashMap<>();

    /** The public atomic class an object's operations are the JDK's of. */
    private static Class<?> atomicBase(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (k.getName().startsWith("java.util.concurrent.atomic.")
                    && Modifier.isPublic(k.getModifiers())
                    && !Program.isCopy(k)) {
                return k;
            }
        }
        throw new IllegalArgumentException(c.getName());
    }

    private static ArrayCall atomicOpHandle(Class<?> base, String name, String desc) {
        AtomicOp op = new AtomicOp(base, name, desc);
        ArrayCall known = ATOMIC_OPS.get(op);
        return known != null
                ? known
                : ATOMIC_OPS.computeIfAbsent(op, k -> {
                    try {
                        return new ArrayCall(MethodHandles.publicLookup()
                                .findVirtual(base, name, MethodType.fromMethodDescriptorString(desc, null)));
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                });
    }

    /** Which of an object's variables an atomic's operation is on. */
    private enum On {
        VALUE,
        ELEMENT,
        FIELD
    }

    /** What an operation is, for objects of one class: worked out from its names once, not at each step. */
    private static final class Resolved {
        final Class<?> type;
        final String name;
        final String desc;
        final Class<?> base;
        final String kind;
        final On on;
        /** Whether a class of the program's overrides it: its own code, which takes its own steps. */
        final boolean overridden;
        /** Whether what it is on is a reference. */
        final boolean reference;

        final ArrayCall getter;
        final ArrayCall real;
        /** The operation's name for the trace. */
        final String what;

        final boolean functional;
        final boolean reads;
        final boolean writes;
        final Jmm.Mode mode;

        Resolved(Class<?> type, String name, String desc) {
            this.type = type;
            this.name = name;
            this.desc = desc;
            base = atomicBase(type);
            kind = base.getSimpleName();
            overridden = AtomicCalls.NUMBERS.contains(name) && type != base && overrides(type, base, name);
            on = kind.endsWith("FieldUpdater") ? On.FIELD : kind.endsWith("Array") ? On.ELEMENT : On.VALUE;
            reference = kind.startsWith("AtomicReference");
            String value = kind.startsWith("AtomicInteger")
                    ? "I"
                    : kind.startsWith("AtomicLong") ? "J" : kind.equals("AtomicBoolean") ? "Z" : "Ljava/lang/Object;";
            getter = atomicOpHandle(
                    base, "get", (on == On.FIELD ? "(Ljava/lang/Object;)" : on == On.ELEMENT ? "(I)" : "()") + value);
            real = atomicOpHandle(base, name, desc);
            what = kind + "." + name;
            functional = ATOMIC_FUNCTIONAL.contains(name);
            reads = ATOMIC_READS.contains(name);
            writes = ATOMIC_WRITES.contains(name);
            mode = atomicMode(name);
        }

        /** Whether {@code type}, or a class between it and {@code base}, has its own {@code name}, which takes nothing. */
        private static boolean overrides(Class<?> type, Class<?> base, String name) {
            for (Class<?> c = type; c != base; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals(name) && m.getParameterCount() == 0) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    /** By call site, the operation there on the class it was last on: nearly always the only one. */
    private final Map<Integer, Resolved> resolvedAt = new HashMap<>();

    private Resolved resolved(Class<?> type, int siteId, String name, String desc) {
        Integer at = siteId;
        Resolved r = resolvedAt.get(at);
        if (r == null || r.type != type || !r.name.equals(name) || !r.desc.equals(desc)) {
            r = new Resolved(type, name, desc);
            resolvedAt.put(at, r);
        }
        return r;
    }

    private static final Object[] NO_ARGUMENTS = {};

    /** Sets the atomic's location (as {@code getter} reads it) to {@code value}, with the atomic's own {@code set}. */
    private static void putBack(Class<?> base, ArrayCall getter, Object atomic, Object[] getterArgs, Object value)
            throws Throwable {
        MethodType read = getter.handle.type().dropParameterTypes(0, 1);
        MethodType set = read.changeReturnType(void.class).appendParameterTypes(read.returnType());
        Object[] args = Arrays.copyOf(getterArgs, getterArgs.length + 1);
        args[getterArgs.length] = value;
        call(atomicOpHandle(base, "set", set.toMethodDescriptorString()), atomic, args);
    }

    private static Object call(ArrayCall h, Object receiver, Object... args) throws Throwable {
        Object[] all = new Object[args.length + 1];
        all[0] = receiver;
        System.arraycopy(args, 0, all, 1, args.length);
        return h.call(all);
    }

    private static final Set<String> ATOMIC_READS =
            Set.of("get", "getPlain", "getOpaque", "getAcquire", "intValue", "longValue", "floatValue", "doubleValue");
    private static final Set<String> ATOMIC_WRITES = Set.of("set", "lazySet", "setPlain", "setOpaque", "setRelease");
    private static final Set<String> ATOMIC_FUNCTIONAL =
            Set.of("updateAndGet", "getAndUpdate", "accumulateAndGet", "getAndAccumulate");

    /** An atomic's operation's mode; the deprecated {@code weakCompareAndSet} is plain, as its javadoc says since 9. */
    private static Jmm.Mode atomicMode(String name) {
        return switch (name) {
            case "getPlain", "setPlain", "weakCompareAndSetPlain", "weakCompareAndSet" -> Jmm.Mode.PLAIN;
            case "getOpaque", "setOpaque" -> Jmm.Mode.OPAQUE;
            case "getAcquire", "compareAndExchangeAcquire", "weakCompareAndSetAcquire" -> Jmm.Mode.ACQUIRE;
            case "lazySet", "setRelease", "compareAndExchangeRelease", "weakCompareAndSetRelease" -> Jmm.Mode.RELEASE;
            default -> Jmm.Mode.VOLATILE;
        };
    }

    /**
     * An operation of one of the JDK's atomics left outside ({@code AtomicInteger} and the like, their arrays, their
     * field updaters): a step on the location it touches (the atomic's value, an element, the updated field), and
     * under a model read or written in the operation's own mode, the real operation made on memory. A functional
     * update ({@code updateAndGet}) is a read, the function (the program's code), and a compare-and-set, each a
     * step, retried as the JDK does.
     */
    Object atomicOp(Ctx ctx, Object atomic, int siteId, String name, String desc, Object[] args) throws Throwable {
        Resolved op = resolved(atomic.getClass(), siteId, name, desc);
        if (op.overridden) {
            return call(op.real, atomic, args);
        }
        Object result = atomicOp(ctx, atomic, siteId, name, desc, args, op);
        if (op.reads
                && op.mode == Jmm.Mode.PLAIN
                && op.reference
                && machine.compiler.keepsRegisterCopies()
                && machine.compiler.hoistingAt(siteId)) {
            // A load of a reference that a compiler may move, as an element's.
            machine.compiler.gave(ctx, atomic, args.length == 1 && args[0] instanceof Integer i ? i : -1, siteId, result);
        }
        return result;
    }

    private Object atomicOp(Ctx ctx, Object atomic, int siteId, String name, String desc, Object[] args, Resolved op)
            throws Throwable {
        Class<?> base = op.base;
        String kind = op.kind;
        Object obj;
        String key;
        String location;
        Object[] rest;
        Object[] getterArgs;
        switch (op.on) {
            case FIELD -> {
                String[] field = UPDATERS.get(atomic);
                obj = args[0];
                if (field == null || obj == null) {
                    return realAtomic(ctx, atomic, base, kind, name, desc, args, siteId);
                }
                key = field[0] + "." + field[1];
                location = machine.names.name(ctx, obj) + "." + field[1];
                rest = Arrays.copyOfRange(args, 1, args.length);
                getterArgs = new Object[] {obj};
            }
            case ELEMENT -> {
                if (args.length == 0 || !(args[0] instanceof Integer i)) {
                    return realAtomic(ctx, atomic, base, kind, name, desc, args, siteId);
                }
                obj = atomic;
                key = "[" + i + "]";
                location = machine.names.name(ctx, atomic) + key;
                rest = Arrays.copyOfRange(args, 1, args.length);
                getterArgs = new Object[] {i};
            }
            default -> {
                obj = atomic;
                key = "value";
                location = machine.names.name(ctx, atomic) + ".value";
                rest = args;
                getterArgs = NO_ARGUMENTS;
            }
        }
        ArrayCall getter = op.getter;
        ArrayCall real = op.real;
        String what = op.what;
        String where = machine.site(siteId).where();
        if (op.functional) {
            return functional(
                    ctx, atomic, base, kind, name, desc, args, siteId, obj, key, location, getter, getterArgs);
        }
        boolean reads = op.reads;
        boolean writes = op.writes;
        Jmm.Mode mode = op.mode;
        boolean init = machine.initialising(ctx);
        if (machine.tso.on && !init && (reads || writes)) {
            return bufferedAtomic(
                    ctx,
                    atomic,
                    base,
                    kind,
                    name,
                    desc,
                    args,
                    siteId,
                    obj,
                    key,
                    location,
                    getter,
                    getterArgs,
                    reads,
                    mode);
        }
        if (mode != Jmm.Mode.PLAIN || machine.tso.on) {
            machine.drain(ctx);
        }
        if (machine.model != null && (reads || writes)) {
            call(getter, atomic, getterArgs); // An index out of bounds, an updater of another class: thrown first.
            machine.memory.barrierBefore(ctx, where, mode, writes);
        }
        machine.step(
                ctx,
                machine.barriers(
                        (reads ? Op.use(what, location) : Op.change(what, location)).at(where),
                        reads
                                ? Model.Accessing.LOAD
                                : writes ? Model.Accessing.STORE : Model.Accessing.READ_MODIFY_WRITE,
                        mode));
        if (reads || writes) {
            machine.uses.access(ctx, location, mode, reads, writes);
        }
        if (writes) {
            Object value = rest[rest.length - 1];
            machine.memory.rewrote(ctx, location, value, !op.reference);
        }
        if (mode != Jmm.Mode.PLAIN) {
            machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
        }
        if (name.startsWith("weakCompareAndSet")
                && machine.atomics.spuriousFailure(
                        ctx,
                        name,
                        call(getter, atomic, getterArgs),
                        rest[0],
                        location,
                        machine.site(siteId).codeId())) {
            machine.uses.access(ctx, location, mode, true, false);
            if (machine.model != null) {
                machine.model.read(
                        ctx, obj, key, call(getter, atomic, getterArgs), mode, siteId, null, init, location, null);
            }
            return machine.tried(ctx, false);
        }
        if (machine.model == null) {
            boolean recorded = machine.tso.on && machine.compiler.loadScheduling();
            Object before = recorded ? call(getter, atomic, getterArgs) : null;
            Object result = call(real, atomic, args);
            if (recorded) {
                machine.compiler.readModifyWrote(ctx, obj, key, before, call(getter, atomic, getterArgs));
            }
            if (!reads && !writes) {
                boolean wrote = wrote(name, result, rest.length == 0 ? null : rest[0], !op.reference);
                machine.uses.access(ctx, location, mode, true, wrote);
            }
            return tried(machine, ctx, name, result, rest.length == 0 ? null : rest[0], !op.reference);
        }
        if (reads) {
            Object actual = call(getter, atomic, getterArgs);
            return asRead(name, machine.model.read(ctx, obj, key, actual, mode, siteId, null, init, location, null));
        }
        Object before = call(getter, atomic, getterArgs);
        Object result = writes
                ? call(real, atomic, args)
                : machine.model.updating(
                        ctx,
                        obj,
                        key,
                        before,
                        mode,
                        init,
                        location,
                        value -> putBack(base, getter, atomic, getterArgs, value),
                        () -> call(real, atomic, args));
        Object after = call(getter, atomic, getterArgs);
        if (writes) {
            Object holds = machine.model.write(ctx, obj, key, before, after, mode, init, -1);
            if (holds != after) { // By identity: two Integers of one value are two references.
                putBack(base, getter, atomic, getterArgs, holds); // Placed before later writes: memory keeps the last.
            }
        } else {
            boolean wrote = wrote(name, result, rest.length == 0 ? null : rest[0], !op.reference);
            machine.uses.access(ctx, location, mode, true, wrote);
            Object holds =
                    machine.model.readModifyWrite(ctx, obj, key, before, after, wrote, mode, siteId, init, location);
            if (holds != after) {
                putBack(base, getter, atomic, getterArgs, holds); // It came before later writes: memory keeps the last.
            }
        }
        return tried(machine, ctx, name, result, rest.length == 0 ? null : rest[0], !op.reference);
    }

    /** Whether {@code o} is one of the JDK's atomics that hold values here, as {@link #atomicOp} has them. */
    static boolean holdsValues(Object o) {
        return o instanceof AtomicInteger
                || o instanceof AtomicLong
                || o instanceof AtomicBoolean
                || o instanceof AtomicReference<?>
                || o instanceof AtomicIntegerArray
                || o instanceof AtomicLongArray
                || o instanceof AtomicReferenceArray<?>;
    }

    /**
     * After the step of a call where the JDK's code, unseen, reads what an atomic holds ({@code toString}, {@code byteValue},
     * {@code "" + counter}): it does so by its {@code get}, so what the latest write there released is seen.
     */
    void readUnseen(Ctx ctx, Object atomic) {
        if (machine.initialising(ctx)) {
            return;
        }
        machine.memory.readAtomic(ctx, atomic);
        String name = machine.uses.on ? machine.names.nameIfAny(atomic) : null;
        if (name == null) {
            return; // Nothing has been written to it by an operation of its own.
        }
        int length = atomic instanceof AtomicIntegerArray a
                ? a.length()
                : atomic instanceof AtomicLongArray l
                        ? l.length()
                        : atomic instanceof AtomicReferenceArray<?> r ? r.length() : -1;
        if (length < 0) {
            machine.uses.access(ctx, name + ".value", Jmm.Mode.VOLATILE, true, false);
        }
        for (int i = 0; i < length; i++) {
            machine.uses.access(ctx, name + "[" + i + "]", Jmm.Mode.VOLATILE, true, false);
        }
    }

    /** What a read of an atomic returns, given its value: {@code intValue} and the like convert it. */
    private static Object asRead(String name, Object value) {
        if (name.endsWith("Value") && value instanceof Number n) {
            return switch (name) {
                case "intValue" -> n.intValue();
                case "longValue" -> n.longValue();
                case "floatValue" -> n.floatValue();
                default -> n.doubleValue();
            };
        }
        return value;
    }

    private final Map<String, Integer> updaterSites = new HashMap<>();

    /**
     * A read or a write of an atomic under X86_64, as x86 makes it: a load or a store short of a volatile one is a plain
     * mov, so a store waits in the thread's buffer, in order with its other stores (a volatile one then drains
     * it), and a load reads the thread's own buffered stores first. A field updater's field is the field itself, as
     * its {@code GETFIELD} and {@code PUTFIELD} have it.
     */
    private Object bufferedAtomic(
            Ctx ctx,
            Object atomic,
            Class<?> base,
            String kind,
            String name,
            String desc,
            Object[] args,
            int siteId,
            Object obj,
            String key,
            String location,
            ArrayCall getter,
            Object[] getterArgs,
            boolean reads,
            Jmm.Mode mode)
            throws Throwable {
        String what = kind + "." + name;
        String where = machine.site(siteId).where();
        if (kind.endsWith("FieldUpdater")) {
            String[] field = UPDATERS.get(atomic);
            Class<?> declaring = Class.forName(field[0], false, machine.world.nodes.node(ctx).loader);
            if (!declaring.isInstance(obj)) {
                throw new ClassCastException("Cannot cast " + obj.getClass().getName() + " to " + declaring.getName());
            }
            Site site = machine.site(updaterSites.computeIfAbsent(
                    key + "@" + siteId,
                    k -> machine.program.sites.field(
                            field[0],
                            field[1],
                            false,
                            false,
                            where,
                            -3,
                            machine.site(siteId).code())));
            if (reads) {
                return machine.memory.read(ctx, obj, site, mode, -1, null, what);
            }
            machine.memory.write(ctx, obj, args[args.length - 1], site, mode, what);
            return null;
        }
        if (reads) {
            machine.step(ctx, Op.use(what, location).at(where));
            machine.uses.access(ctx, location, mode, true, false);
            // AtomicInteger.get and its like read a field declared volatile; an array's get is a VarHandle's, which C2
            // leaves.
            boolean early = mode == Jmm.Mode.VOLATILE
                    && !kind.endsWith("Array")
                    && machine.compiler.volatileEarly(ctx, machine.site(siteId));
            long loadsSince = early ? machine.compiler.lastLoadBarrier(ctx) : 0;
            if (mode != Jmm.Mode.PLAIN) {
                machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
            }
            Object value = call(getter, atomic, getterArgs);
            Tso.Buffer b = machine.tso.buffers.get(ctx.id());
            if (b != null) {
                for (Tso.Store s : b.stores) {
                    if (s.apply() != null && s.object() == atomic && s.key().equals(key)) {
                        value = s.value();
                        early = false; // The thread's own.
                    }
                }
            }
            if (early) {
                value = machine.compiler.volatileRead(ctx, atomic, key, value, -1, null, location, loadsSince);
            } else {
                machine.compiler.loaded(ctx, value, siteId);
            }
            return asRead(name, value);
        }
        ArrayCall setter = atomicOpHandle(base, "set", desc);
        Object[] prefix = Arrays.copyOf(args, args.length - 1);
        Object value = args[args.length - 1];
        if (kind.endsWith("Array")) {
            Objects.checkIndex((Integer) args[0], (Integer) call(atomicOpHandle(base, "length", "()I"), atomic));
        }
        machine.step(ctx, machine.tso.stored(ctx, Op.change(what, location).at(where)));
        machine.uses.access(ctx, location, mode, false, true);
        machine.memory.rewrote(ctx, location, value, !kind.startsWith("AtomicReference"));
        if (mode != Jmm.Mode.PLAIN) {
            machine.compiler.barrier(ctx); // No load is kept in a register across it, nor scheduled above it.
        }
        machine.tso.buffered(
                ctx,
                new Tso.Store(
                        machine.site(siteId),
                        machine.world.nodes.node(ctx),
                        atomic,
                        -1,
                        value,
                        location,
                        null,
                        key,
                        v -> {
                            Object[] all = Arrays.copyOf(prefix, prefix.length + 1);
                            all[prefix.length] = v;
                            try {
                                Object old =
                                        machine.compiler.loadScheduling() ? call(getter, atomic, getterArgs) : null;
                                call(setter, atomic, all);
                                if (machine.compiler.loadScheduling()) {
                                    machine.compiler.written(ctx.id(), atomic, key, old, v);
                                }
                            } catch (Throwable t) {
                                throw new IllegalStateException(t);
                            }
                        }),
                mode == Jmm.Mode.PLAIN);
        machine.afterStore(ctx, mode); // HotSpot follows a volatile store with a locked instruction.
        return null;
    }

    /** An operation this doesn't model ({@code toString}, an updater on a null target): one step, a fence. */
    private Object realAtomic(
            Ctx ctx, Object atomic, Class<?> base, String kind, String name, String desc, Object[] args, int siteId)
            throws Throwable {
        atomic(ctx, atomic, true, kind + "." + name, siteId);
        return call(atomicOpHandle(base, name, desc), atomic, args);
    }

    private Object functional(
            Ctx ctx,
            Object atomic,
            Class<?> base,
            String kind,
            String name,
            String desc,
            Object[] args,
            int siteId,
            Object obj,
            String key,
            String location,
            ArrayCall getter,
            Object[] getterArgs)
            throws Throwable {
        Object fn = args[args.length - 1];
        boolean accumulates = name.contains("ccumulate");
        Object x = accumulates ? args[args.length - 2] : null; // Null may be what the program accumulates.
        Class<?> iface = MethodType.fromMethodDescriptorString(desc, null).parameterType(args.length - 1);
        Method apply = null;
        for (Method c : iface.getMethods()) {
            if (Modifier.isAbstract(c.getModifiers())) {
                apply = c;
            }
        }
        String type = kind.contains("Integer") ? "I" : kind.contains("Long") ? "J" : "Ljava/lang/Object;";
        String getDesc = kind.endsWith("FieldUpdater")
                ? "(Ljava/lang/Object;)" + type
                : kind.endsWith("Array") ? "(I)" + type : "()" + type;
        String casDesc =
                "(" + (kind.endsWith("FieldUpdater") ? "Ljava/lang/Object;" : kind.endsWith("Array") ? "I" : "") + type
                        + type + ")Z";
        Object[] prefix =
                kind.endsWith("FieldUpdater") || kind.endsWith("Array") ? new Object[] {args[0]} : new Object[0];
        apply.setAccessible(true);
        boolean updater = kind.endsWith("FieldUpdater");
        boolean reference = kind.startsWith("AtomicReference");
        Object prev = null;
        Object next = null;
        for (boolean tried = false; ; tried = true) {
            Object was = prev;
            prev = atomicOp(ctx, atomic, siteId, "get", getDesc, prefix);
            // The JDK keeps the function's result if it finds the value it was made from again; an updater asks again.
            if (!tried || updater || !(reference ? was == prev : same(was, prev))) {
                try {
                    // The function crossed as the host's, and so its result: the atomic keeps the program's own, as set
                    // does.
                    next = SeamsRt.runsOwn(accumulates ? apply.invoke(fn, prev, x) : apply.invoke(fn, prev));
                } catch (InvocationTargetException e) {
                    throw e.getCause(); // What the program's function threw.
                }
            }
            Object[] casArgs = Arrays.copyOf(prefix, prefix.length + 2);
            casArgs[prefix.length] = prev;
            casArgs[prefix.length + 1] = next;
            if ((Boolean) atomicOp(ctx, atomic, siteId, "compareAndSet", casDesc, casArgs)) {
                return name.startsWith("getAnd") ? prev : next;
            }
        }
    }
}
