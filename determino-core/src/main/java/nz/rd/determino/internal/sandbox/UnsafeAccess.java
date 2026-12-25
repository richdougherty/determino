package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.host.HostUnsafe;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * The program's {@code Unsafe} calls, both {@code jdk.internal.misc.Unsafe} (the JDK's own classes run inside) and
 * {@code sun.misc.Unsafe} (libraries'). An offset handed out here stands for a named field, so every access through
 * it becomes a field access the machine already models; a real offset into an array becomes an element access, and
 * a null base becomes an access to off-heap memory, a location per address. Fields of classes the sandbox can't open
 * are kept aside here, per object.
 */
final class UnsafeAccess {
    private final Machine machine;

    UnsafeAccess(Machine machine) {
        this.machine = machine;
    }

    /** What an object reaches through fields kept aside for it, for the collector. */
    void kept(Object o, Consumer<Object> edge) {
        Map<String, Object> kept = aside.get(o);
        if (kept != null) {
            kept.values().forEach(edge);
        }
    }

    // ---- jdk.internal.misc.Unsafe on fields, for the JDK's own classes run inside the sandbox ----

    /**
     * A field an offset stands for. {@code handle} null: a field of a class the sandbox can't open (Thread's), kept
     * aside. A static field's "base" is its class.
     */
    private record FieldRef(
            Class<?> owner, String name, VarHandle handle, boolean isVolatile, Class<?> type, boolean isStatic) {}

    /** What {@code arrayBaseOffset} says: an "offset" from here up is this plus an index into the array given with it. */
    static final int ARRAY_BASE = 1 << 30;

    private final List<FieldRef> offsets = new ArrayList<>();
    private final Map<Object, Map<String, Object>> aside = new IdentityHashMap<>();

    /**
     * {@code objectFieldOffset}: not a real offset but a number that stands for the field, so every access through
     * it is an access to a field with a name, made with a VarHandle, and nothing is ever addressed raw.
     */
    long fieldOffset(Class<?> c, String name) {
        try {
            return fieldOffset(c.getDeclaredField(name));
        } catch (NoSuchFieldException e) {
            throw new InternalError(e);
        }
    }

    /** {@code objectFieldOffset(Field)} and {@code staticFieldOffset(Field)}. */
    long fieldOffset(Field f) {
        Class<?> c = f.getDeclaringClass();
        VarHandle handle = null;
        try {
            if (Program.loaderOf(c) instanceof Program.Loader) {
                handle =
                        MethodHandles.privateLookupIn(c, MethodHandles.lookup()).unreflectVarHandle(f);
            }
        } catch (ReflectiveOperationException e) {
            throw new InternalError(e);
        }
        offsets.add(new FieldRef(
                c,
                f.getName(),
                handle,
                Modifier.isVolatile(f.getModifiers()),
                f.getType(),
                Modifier.isStatic(f.getModifiers())));
        return offsets.size(); // From 1: 0 would pass for "no offset".
    }

    /**
     * Whether a call of {@code jdk.internal.misc.Unsafe} by a library's own code is a {@code get/putXUnaligned} on an
     * (object, offset): a plain access, as {@link #sunAccess} takes it.
     */
    static boolean unalignedAccess(String name, String desc) {
        return name.matches("(get|put)(Long|Int|Short|Char)Unaligned") && desc.startsWith("(Ljava/lang/Object;J");
    }

    /**
     * The type in an access's name. Compiled once: accesses are many, and to compile it on a stack that a program has
     * all but filled throws a PatternSyntaxException, where the program is to see the StackOverflowError.
     */
    private static final Pattern ACCESS_TYPE = Pattern.compile(
            "(Int|Long|Reference|Boolean|Byte|Short|Char|Float|Double)(?=$|Plain|Opaque|Acquire|Release|Volatile)");

    /**
     * The VarHandle access mode an {@code Unsafe} memory access is, by its name, or null if it isn't one:
     * {@code getIntOpaque} is {@code getOpaque}, {@code putLongRelease} {@code setRelease},
     * {@code compareAndExchangeReferenceAcquire} {@code compareAndExchangeAcquire}.
     */
    static VarHandle.AccessMode unsafeAccessMode(String unsafeName) {
        VarHandle.AccessMode known = MODES.get(unsafeName);
        return known != null ? known : accessModeOf(unsafeName);
    }

    private static VarHandle.AccessMode accessModeOf(String unsafeName) {
        String mode = ACCESS_TYPE.matcher(unsafeName).replaceFirst("");
        if (mode.equals(unsafeName)) {
            return null;
        }
        if (mode.startsWith("put")) {
            mode = "set" + mode.substring(3);
        }
        try {
            return VarHandle.AccessMode.valueFromMethodName(mode);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * An access through an offset. An element's is {@link Handles#elementAccess}, as the element's VarHandle's in the same
     * mode. A field's is a step that names the operation and the field, then the operation itself, by a VarHandle in
     * the strongest form of its kind, with nothing else stepping meanwhile, read or written through the model in the
     * access's own mode. Anything but a plain or opaque read or write is a locked instruction or a volatile access:
     * the thread's stores go first.
     *
     * @param args the object, the offset, then the operation's own arguments
     */
    Object access(Ctx ctx, String unsafeName, Object[] args) {
        return access(ctx, unsafeName, args, false);
    }

    /** @param indexed whether a load gave the offset, or part of it: an element is read after that load */
    Object access(Ctx ctx, String unsafeName, Object[] args, boolean indexed) {
        VarHandle.AccessMode mode = unsafeAccessMode(unsafeName);
        if (mode == null) {
            throw new UnsupportedOperationException("Unsafe." + unsafeName);
        }
        Object o = args[0];
        long offset = (Long) args[1];
        String m = mode.methodName();
        boolean reads = m.startsWith("get") && !m.startsWith("getAnd");
        boolean plain = m.equals("get") || m.equals("set") || m.endsWith("Opaque") || m.endsWith("Plain") && reads;
        if (offset >= ARRAY_BASE) {
            // An element: the same location, in the same modes, as the element's VarHandle access.
            int index = (int) (offset - ARRAY_BASE);
            if (o == null) {
                throw new NullPointerException();
            }
            Object[] operands = args.clone();
            operands[1] = index;
            return machine.handles.elementAccess(
                    ctx,
                    machine.memory.element(o),
                    mode,
                    "Unsafe." + unsafeName,
                    operands,
                    index,
                    unsafeSite(unsafeName),
                    indexed ? AddressDependencies.UNSITED_ELEMENT : AddressDependencies.UNSITED);
        }
        FieldRef ref = offsets.get((int) offset - 1);
        if (ref.handle() == null) {
            return aside(o, ref, m, args);
        }
        VarHandle h = ref.handle();
        String location;
        Object[] operands;
        if (ref.isStatic()) {
            String owner = Program.fieldOwner(ref.owner());
            location = owner.substring(owner.lastIndexOf('.') + 1) + "." + ref.name();
            operands = Arrays.copyOfRange(args, 2, args.length);
        } else {
            location = machine.names.name(ctx, o) + "." + ref.name();
            operands = new Object[args.length - 1];
            operands[0] = o;
            System.arraycopy(args, 2, operands, 1, args.length - 2);
        }
        Object receiver = ref.isStatic() ? null : o;
        boolean rmw = !reads && !m.startsWith("set");
        if (machine.model == null && !rmw && (reads || h.isAccessModeSupported(VarHandle.AccessMode.SET_VOLATILE))) {
            // As the field's own GETFIELD and PUTFIELD, in the access's mode: on x86 every load and every store but a
            // volatile one is a plain mov, so under X86_64 a store waits in the thread's buffer, in order with its
            // other
            // stores (a volatile one then drains it), and a load reads the thread's own buffered stores first.
            Site site = machine.site(unsafeFieldSite(ref, unsafeName));
            if (reads) {
                return machine.memory.read(ctx, receiver, site, Handles.vhMode(m), -1, null, "Unsafe." + unsafeName);
            }
            machine.memory.write(ctx, receiver, args[2], site, Handles.vhMode(m), "Unsafe." + unsafeName);
            if (ref.isStatic() && machine.program.unfinalled.contains(Program.definedName(ref.owner()) + "." + ref.name())) {
                // The program's code reads a static final field where it lies, and looks in no buffer. The thread that
                // wrote it is to see what it wrote.
                machine.tso.drainAll(ctx);
            }
            return null;
        }
        if (!plain || machine.tso.on) {
            machine.drain(ctx); // A locked instruction (or, under SEQUENTIAL, nothing).
        }
        if (!rmw) {
            machine.memory.barrierBefore(ctx, null, Handles.vhMode(m), !reads);
        }
        machine.step(
                ctx,
                machine.barriers(
                        reads ? Op.use("Unsafe." + unsafeName, location) : Op.change("Unsafe." + unsafeName, location),
                        reads ? Model.Accessing.LOAD : rmw ? Model.Accessing.READ_MODIFY_WRITE : Model.Accessing.STORE,
                        rmw ? Handles.rmwMode(m) : Handles.vhMode(m)));
        if (m.startsWith("set")) {
            machine.memory.rewrote(
                    ctx,
                    location,
                    machine.memory.stored(h.varType(), operands[operands.length - 1]),
                    h.varType().isPrimitive());
        }
        if (!plain) {
            machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
        }
        if (!rmw) {
            machine.uses.access(ctx, location, Handles.vhMode(m), reads, !reads);
        }
        Object[] bare = receiver == null ? new Object[0] : new Object[] {receiver};
        if (rmw
                && machine.atomics.spuriousFailure(
                        ctx,
                        m,
                        machine.handles.invoke(h, VarHandle.AccessMode.GET_VOLATILE, bare),
                        operands[ref.isStatic() ? 0 : 1],
                        location,
                        -1)) {
            machine.uses.access(ctx, location, Handles.rmwMode(m), true, false);
            return machine.tried(ctx, false);
        }
        if (machine.model != null) {
            // Through the model, like the same field's GETFIELD and PUTFIELD, so that what a compare-and-set wrote
            // carries its writer's clock to whoever reads it, by whatever means.
            String key = Program.fieldOwner(ref.owner()) + "." + ref.name();
            Jmm.Mode jm = Handles.vhMode(m); // A plain access is plain, whatever the declaration.
            if (reads) {
                return machine.model.read(
                        ctx,
                        receiver,
                        key,
                        machine.handles.invoke(h, VarHandle.AccessMode.GET_VOLATILE, bare),
                        jm,
                        -1,
                        null,
                        machine.initialising(ctx),
                        location,
                        null);
            }
            Object before = machine.handles.invoke(h, VarHandle.AccessMode.GET_VOLATILE, bare);
            boolean settable = h.isAccessModeSupported(VarHandle.AccessMode.SET_VOLATILE);
            Object[] put = Arrays.copyOf(bare, bare.length + 1);
            Object result = !h.isAccessModeSupported(strongest(mode))
                    ? setFinal(offsets.get((int) offset - 1), operands)
                    : m.startsWith("set") || !settable
                            ? machine.handles.invoke(h, strongest(mode), operands)
                            : machine.model.updating(
                                    ctx,
                                    receiver,
                                    key,
                                    before,
                                    Handles.rmwMode(m),
                                    machine.initialising(ctx),
                                    location,
                                    value -> {
                                        put[bare.length] = value;
                                        machine.handles.invoke(h, VarHandle.AccessMode.SET_VOLATILE, put);
                                    },
                                    () -> machine.handles.invoke(h, strongest(mode), operands));
            Object after = machine.handles.invoke(h, VarHandle.AccessMode.GET_VOLATILE, bare);
            if (m.startsWith("set")) {
                Object holds =
                        machine.model.write(ctx, receiver, key, before, after, jm, machine.initialising(ctx), -1);
                if (holds != after && settable) {
                    put[bare.length] = holds;
                    machine.handles.invoke(
                            h,
                            VarHandle.AccessMode.SET_VOLATILE,
                            put); // Placed before later writes: memory keeps the last.
                }
            } else {
                boolean wrote = wrote(m, result, operands, bare, h);
                machine.uses.access(ctx, location, Handles.rmwMode(m), true, wrote);
                Object holds = machine.model.readModifyWrite(
                        ctx,
                        receiver,
                        key,
                        before,
                        after,
                        wrote,
                        Handles.rmwMode(m),
                        -1,
                        machine.initialising(ctx),
                        location);
                if (holds != after && settable) { // It came before later writes: memory keeps the last.
                    put[bare.length] = holds;
                    machine.handles.invoke(h, VarHandle.AccessMode.SET_VOLATILE, put);
                }
            }
            return m.startsWith("set") ? result : machine.tried(ctx, result);
        }
        Object before = rmw ? machine.handles.invoke(h, VarHandle.AccessMode.GET_VOLATILE, bare) : null;
        Object result = !h.isAccessModeSupported(strongest(mode))
                ? setFinal(offsets.get((int) offset - 1), operands)
                : machine.handles.invoke(h, strongest(mode), operands);
        if (rmw) {
            machine.uses.access(ctx, location, Handles.rmwMode(m), true, wrote(m, result, operands, bare, h));
            machine.compiler.readModifyWrote(
                    ctx,
                    receiver,
                    Program.fieldOwner(ref.owner()) + "." + ref.name(),
                    before,
                    machine.handles.invoke(h, VarHandle.AccessMode.GET_VOLATILE, bare));
        }
        return reads || m.startsWith("set") ? result : machine.tried(ctx, result);
    }

    /** {@link Atomics#wrote}, of a field's read-modify-write: what it expected follows the receiver, if it has one, in {@code operands}. */
    private static boolean wrote(String m, Object result, Object[] operands, Object[] receiver, VarHandle h) {
        Object expected = operands.length <= receiver.length ? null : operands[receiver.length];
        return Atomics.wrote(m, result, expected, h.varType().isPrimitive());
    }

    private final Map<String, Integer> unsafeSites = new HashMap<>();
    private final Map<String, Integer> unsafeFieldSites = new HashMap<>();

    /**
     * The site of a field accessed through {@code Unsafe}, by the call's name: not volatile, as an access through it
     * is in its own mode, whatever the field's declaration.
     */
    private int unsafeFieldSite(FieldRef ref, String name) {
        String owner = Program.fieldOwner(ref.owner());
        return unsafeFieldSites.computeIfAbsent(
                owner + "." + ref.name() + "@" + name,
                k -> machine.program.sites.field(owner, ref.name(), ref.isStatic(), false, "Unsafe." + name, -2, null));
    }

    /** The site an {@code Unsafe} access is at, by its method's name (the rewriter gives its calls none): where it is said to be. */
    private int unsafeSite(String name) {
        return unsafeSites.computeIfAbsent(name, n -> machine.program.sites.call("Unsafe", n, "Unsafe." + n, null));
    }

    /** The value is the JDK's own and memory is real: an access is made in the strongest form of its kind, as one step. */
    static VarHandle.AccessMode strongest(VarHandle.AccessMode mode) {
        return switch (mode) {
            case GET, GET_OPAQUE, GET_ACQUIRE -> VarHandle.AccessMode.GET_VOLATILE;
            case SET, SET_OPAQUE, SET_RELEASE -> VarHandle.AccessMode.SET_VOLATILE;
            case WEAK_COMPARE_AND_SET,
                    WEAK_COMPARE_AND_SET_PLAIN,
                    WEAK_COMPARE_AND_SET_ACQUIRE,
                    WEAK_COMPARE_AND_SET_RELEASE -> VarHandle.AccessMode.COMPARE_AND_SET;
            default -> mode;
        };
    }

    /**
     * A write through Unsafe to a final field, which a VarHandle can't make: made as a volatile write would be, an
     * instance field's by reflection (the JDK's readObject methods set theirs so: CopyOnWriteArraySet's {@code al}), a
     * static one's, which reflection refuses, through the host's Unsafe (Apache Ignite sets two of an interface's).
     */
    private static Object setFinal(FieldRef ref, Object[] operands) {
        if (operands.length != (ref.isStatic() ? 1 : 2)) {
            throw new UnsupportedOperationException("Unsafe access of that kind to the final field "
                    + ref.owner().getName() + "." + ref.name());
        }
        try {
            Field f = ref.owner().getDeclaredField(ref.name());
            if (ref.isStatic()) {
                HostUnsafe.putStatic(f, operands[0]);
            } else {
                f.setAccessible(true);
                f.set(operands[0], operands[1]);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        VarHandle.fullFence();
        return null;
    }

    /** What is kept for that field of {@code o}, if anything: not a step. */
    Object kept(Object o, String field) {
        return aside.getOrDefault(o, Map.of()).get(field);
    }

    /**
     * A field of a class the sandbox can't open (Thread's park blocker, its random seed and probe): kept here, per
     * object. Each is one thread's own, so it is no shared state and no step.
     */
    private Object aside(Object o, FieldRef ref, String mode, Object[] args) {
        Map<String, Object> fields = aside.computeIfAbsent(o, k -> new HashMap<>());
        Object zero = ref.type() == int.class ? (Object) 0 : ref.type() == long.class ? (Object) 0L : null;
        Object old = fields.getOrDefault(ref.name(), zero);
        if (mode.startsWith("get") && !mode.startsWith("getAnd")) {
            return old;
        }
        if (mode.startsWith("set")) {
            fields.put(ref.name(), args[2]);
            return null;
        }
        switch (mode) {
            case "getAndAdd" -> fields.put(
                    ref.name(),
                    old instanceof Long l
                            ? (Object) (l + (Long) args[2])
                            : (Object) ((Integer) old + (Integer) args[2]));
            case "getAndSet" -> fields.put(ref.name(), args[2]);
            case "compareAndSet", "weakCompareAndSet", "weakCompareAndSetPlain" -> {
                boolean same = Objects.equals(old, args[2]);
                if (same) {
                    fields.put(ref.name(), args[3]);
                }
                return same;
            }
            default -> throw new UnsupportedOperationException(
                    "Unsafe " + mode + " on " + ref.owner().getName() + "." + ref.name());
        }
        return old;
    }

    // ---- sun.misc.Unsafe: real offsets, mapped back to the field or element they address ----

    static final sun.misc.Unsafe SUN_UNSAFE = sunUnsafe();

    private static sun.misc.Unsafe sunUnsafe() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (sun.misc.Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Whether an {@code Unsafe} access of that name writes: a {@code put}, a compare-and-set or swap, a {@code getAnd}. */
    static boolean writes(String name) {
        return !name.startsWith("get") || name.startsWith("getAnd");
    }

    static final Class<?> INTERNAL_UNSAFE_CLASS = internalUnsafeClass();

    private static Class<?> internalUnsafeClass() {
        try {
            return Class.forName("jdk.internal.misc.Unsafe");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The modes by name, of every access {@code Unsafe} has, and the names {@code sun.misc.Unsafe}'s methods have there:
     * worked out once, as each access through an offset asks. Not filled as they are asked for: a program may be out
     * of stack.
     */
    private static final Map<String, VarHandle.AccessMode> MODES = modes();

    private static final Map<String, String> INTERNAL_NAMES = internalNames();

    private static Map<String, VarHandle.AccessMode> modes() {
        Map<String, VarHandle.AccessMode> out = new HashMap<>();
        for (Method m : INTERNAL_UNSAFE_CLASS.getDeclaredMethods()) {
            VarHandle.AccessMode mode = accessModeOf(m.getName());
            if (mode != null) {
                out.put(m.getName(), mode);
            }
        }
        return Map.copyOf(out);
    }

    private static Map<String, String> internalNames() {
        Map<String, String> out = new HashMap<>();
        for (Method m : sun.misc.Unsafe.class.getDeclaredMethods()) {
            out.put(m.getName(), internalNameOf(m.getName()));
        }
        return Map.copyOf(out);
    }

    /** {@code sun.misc.Unsafe}'s name for an access as {@code jdk.internal.misc.Unsafe}'s: CAS for swap, Reference for Object, ordered puts as release. */
    static String sunToInternal(String name) {
        String known = INTERNAL_NAMES.get(name);
        return known != null ? known : internalNameOf(name);
    }

    private static String internalNameOf(String name) {
        String n = name.replace("compareAndSwap", "compareAndSet").replace("Object", "Reference");
        return n.startsWith("putOrdered") ? "put" + n.substring("putOrdered".length()) + "Release" : n;
    }

    /** What our offsets stand for, by real (class, offset): the same field always gets the same number in a run. */
    private final Map<Field, Long> fieldNumbers = new HashMap<>();

    /** By the JVM's own offset, the instance fields of an object of a class; and a class's own static fields. */
    private final Map<Class<?>, Map<Long, Field>> realOffsets = new HashMap<>(), realStaticOffsets = new HashMap<>();

    Object sunAccess(Ctx ctx, String name, Object[] args, boolean indexed) {
        if (name.endsWith("Address")) {
            name = name.replace("Address", "Long"); // An address is 8 bytes, on every JVM determino runs on.
        }
        if (name.endsWith("Unaligned")) {
            return unaligned(ctx, name, args);
        }
        Object o = args[0];
        long real = (Long) args[1];
        if (o == null) {
            return offHeap(ctx, name, args, -1); // Off-heap memory (a direct buffer's, allocateMemory's): by address.
        }
        Object[] mapped = args.clone();
        if (o.getClass().isArray()) {
            Class<?> component = o.getClass().getComponentType();
            long base = nz.rd.determino.internal.host.HostUnsafe.arrayBaseOffset(o.getClass());
            long scale = nz.rd.determino.internal.host.HostUnsafe.arrayIndexScale(o.getClass());
            long at = real - base;
            boolean reference = name.contains("Object") || name.contains("Reference");
            int width = reference ? (int) scale : Bytes.accessWidth(name);
            int length = Array.getLength(o);
            String what = "Unsafe." + name + " at offset " + real + " of a " + component.getName() + "[" + length + "]";
            if (at < 0 || at + width > (long) length * scale) {
                machine.unsupported(ctx, what + ": not within its elements");
            }
            if (reference != !component.isPrimitive()) {
                machine.unsupported(
                        ctx,
                        what + ": "
                                + (reference
                                        ? "a reference access to a primitive element"
                                        : "a primitive access to a reference element"));
            }
            if (at % scale != 0 || width != scale || !reference && Bytes.accessType(name) != component) {
                // Not one whole element of the array's own type: the bytes it covers, element by element.
                return machine.spans.spanning(
                        ctx,
                        o,
                        at,
                        (int) scale,
                        width,
                        name,
                        what,
                        args,
                        false,
                        null,
                        indexed ? AddressDependencies.UNSITED_ELEMENT : AddressDependencies.UNSITED);
            }
            mapped[1] = ARRAY_BASE + at / scale;
        } else {
            boolean isStatic = o instanceof Class<?>;
            Class<?> start = isStatic ? (Class<?>) o : o.getClass();
            Field f = (isStatic ? realStaticOffsets : realOffsets)
                    .computeIfAbsent(start, c -> {
                        Map<Long, Field> byOffset = new HashMap<>();
                        for (Class<?> k = c; k != null; k = isStatic ? null : k.getSuperclass()) {
                            for (Field d : k.getDeclaredFields()) {
                                if (Modifier.isStatic(d.getModifiers()) == isStatic) {
                                    @SuppressWarnings("deprecation")
                                    long off = isStatic
                                            ? nz.rd.determino.internal.host.HostUnsafe.staticFieldOffset(d)
                                            : nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(d);
                                    byOffset.putIfAbsent(off, d);
                                }
                            }
                        }
                        return byOffset;
                    })
                    .get(real);
            if (f == null) {
                machine.unsupported(
                        ctx, "sun.misc.Unsafe." + name + " on no field of " + start.getName() + " at offset " + real);
            }
            if (!(Program.loaderOf(f.getDeclaringClass()) instanceof Program.Loader)) {
                if (writes(name)) {
                    if (o instanceof Thread t
                            && name.startsWith("put")
                            && machine.threads.putField(ctx, t, f.getName(), args[2])) {
                        return null;
                    }
                    // A field of a class the run didn't load: a JDK object the JVM shares (the Integer cache, a
                    // string's
                    // bytes, a buffer's address) or a library's left outside. The write would reach the host's object
                    // and
                    // outlive the run, for every run after it, so the run stops here.
                    machine.unsupported(
                            ctx,
                            "sun.misc.Unsafe." + name + " on "
                                    + f.getDeclaringClass().getName() + "." + f.getName()
                                    + ", a field of a class the run didn't load (a JDK class, or a library's left outside):"
                                    + " a write there would reach the host JVM and outlive the run");
                }
                // A read of a field of the JDK's own object (a buffer's address, a string's bytes): harmless, and not
                // the program's shared state. One that says something about the platform is the run's platform's.
                Object platform = isStatic ? SystemRt.platformStatic(f) : SystemRt.NOT_PLATFORM;
                return platform != SystemRt.NOT_PLATFORM ? platform : realSunUnsafe(name, args);
            }
            mapped[1] = fieldNumbers.computeIfAbsent(f, this::fieldOffset);
        }
        return access(ctx, sunToInternal(name), mapped, indexed);
    }

    /**
     * {@code jdk.internal.misc.Unsafe}'s {@code getLongUnaligned}, {@code putIntUnaligned}... (a library's facade):
     * the plain access of that type, which may be unaligned anyway, its bytes swapped if it names the byte order
     * and that isn't the machine's.
     */
    private Object unaligned(Ctx ctx, String name, Object[] args) {
        String plain = name.substring(0, name.length() - "Unaligned".length());
        boolean reads = plain.startsWith("get");
        int own = reads ? 2 : 3;
        Object[] a = Arrays.copyOf(args, own);
        boolean swap = args.length > own && (Boolean) args[own] != (SystemRt.nativeOrder() == ByteOrder.BIG_ENDIAN);
        if (swap && !reads) {
            a[2] = Bytes.reversed(a[2]);
        }
        Object r = sunAccess(ctx, plain, a, false);
        return swap && reads ? Bytes.reversed(r) : r;
    }

    /**
     * {@code Unsafe.copyMemory} between two arrays of one primitive type, whole elements: {@link Memory#arraycopy}'s copy,
     * element by element. Anything else (off-heap, mixed types, part elements, long copies) is the real copy.
     */
    void copyMemory(Ctx ctx, Object src, long srcOffset, Object dest, long destOffset, long bytes) {
        if (bytes > 0
                && src != null
                && dest != null
                && src.getClass() == dest.getClass()
                && src.getClass().isArray()
                && src.getClass().getComponentType().isPrimitive()) {
            long base = nz.rd.determino.internal.host.HostUnsafe.arrayBaseOffset(src.getClass());
            long scale = nz.rd.determino.internal.host.HostUnsafe.arrayIndexScale(src.getClass());
            long from = srcOffset - base;
            long to = destOffset - base;
            long n = bytes / scale;
            if (from >= 0
                    && to >= 0
                    && from % scale == 0
                    && to % scale == 0
                    && bytes % scale == 0
                    && n <= Memory.MODELLED_COPY
                    && from / scale + n <= Array.getLength(src)
                    && to / scale + n <= Array.getLength(dest)) {
                int site = machine.program.sites.call("sun.misc.Unsafe", "copyMemory", "Unsafe.copyMemory", null);
                boolean down = src == dest && to > from; // Overlapping, as memmove: copy from the top.
                for (int i = 0; i < n; i++) {
                    int k = down ? (int) n - 1 - i : i;
                    Object v = machine.memory.arrayRead(ctx, src, (int) (from / scale) + k, site);
                    machine.memory.arrayWrite(ctx, dest, (int) (to / scale) + k, v, site);
                }
                return;
            }
        }
        machine.drain(ctx);
        machine.step(ctx, Op.change("Unsafe.copyMemory", Op.ANYTHING));
        SUN_UNSAFE.copyMemory(src, srcOffset, dest, destOffset, bytes);
    }

    /** What {@link #memory} returns for a call it leaves to the JDK. */
    static final Object NOT_MEMORY = new Object();

    /** Whether a call of {@code Unsafe}'s of that name allocates, fills or copies memory: {@link #memory}'s. */
    static boolean memoryCall(String name) {
        return name.equals("allocateMemory")
                || name.equals("reallocateMemory")
                || name.equals("setMemory")
                || name.equals("copyMemory");
    }

    /** Up to this many bytes, new memory is cleared: a larger piece the system allocator maps, and that is clear. */
    private static final long CLEARED = 32L << 20;

    /**
     * A call of an {@code Unsafe}'s that isn't an access of (object, offset), as either Unsafe has it: memory it
     * allocates holds zeros, not what the host JVM last left there, which would differ in each run; filling and
     * copying memory is one step that may touch anything; and an access by an address alone is that access. Or
     * {@link #NOT_MEMORY}.
     */
    Object memory(Ctx ctx, String name, String params, Object[] args) {
        if (name.equals("allocateMemory")) {
            long bytes = (Long) args[0];
            long address = SUN_UNSAFE.allocateMemory(bytes);
            if (address != 0 && bytes <= CLEARED) {
                SUN_UNSAFE.setMemory(address, bytes, (byte) 0);
            }
            offHeap.allocated(address, bytes);
            return address;
        }
        if (name.equals("reallocateMemory")) {
            // Whether the block grows where it is or moves is the host's choice: it is a new one either way.
            long old = (Long) args[0], bytes = (Long) args[1];
            long held = offHeap.size(old);
            long address = SUN_UNSAFE.reallocateMemory(old, bytes);
            if (address != 0 && held >= 0 && held < bytes && bytes - held <= CLEARED) {
                SUN_UNSAFE.setMemory(address + held, bytes - held, (byte) 0);
            }
            offHeap.allocated(address, bytes);
            return address;
        }
        if (name.equals("setMemory")) {
            machine.drain(ctx);
            machine.step(ctx, Op.change("Unsafe.setMemory", Op.ANYTHING));
            Object o = args.length == 4 ? args[0] : null;
            int at = args.length - 3;
            SUN_UNSAFE.setMemory(o, (Long) args[at], (Long) args[at + 1], (Byte) args[at + 2]);
            return null;
        }
        if (name.equals("copyMemory")) {
            if (args.length == 5) {
                copyMemory(ctx, args[0], (Long) args[1], args[2], (Long) args[3], (Long) args[4]);
            } else {
                copyMemory(ctx, null, (Long) args[0], null, (Long) args[1], (Long) args[2]);
            }
            return null;
        }
        boolean reads = name.startsWith("get") && params.equals("J");
        if (reads || name.startsWith("put") && params.startsWith("J") && args.length == 2) {
            Object[] access = new Object[args.length + 1];
            System.arraycopy(args, 0, access, 1, args.length);
            return sunAccess(ctx, name, access, false);
        }
        return NOT_MEMORY;
    }
    /** {@link Model#readByTheJvm}, of what is read off the heap, in one read. */
    void readByTheJvm(Ctx ctx, long address, int width) {
        if (machine.model != null) {
            machine.memory.readByTheJvm(ctx, OFF_HEAP, offHeap.place(ctx, address) + "/" + width);
        }
    }

    /** The run's names for places outside the heap. */
    final OffHeapNames offHeap = new OffHeapNames();

    /** Off-heap memory, as the model sees it: one object, a location per address and width. */
    private static final Object OFF_HEAP = new Object() {
        @Override
        public String toString() {
            return "memory";
        }
    };

    /**
     * An access to off-heap memory (a null base, or an address alone): a step on its address, read or written in its
     * mode through the model (a location per address and width), the real memory
     * read and written. {@code code}: the class whose code makes it ({@link Sites.Site#codeId}), for a weak
     * compare-and-set's spurious failure; -1 where it isn't known (through {@code Unsafe}).
     */
    Object offHeap(Ctx ctx, String name, Object[] args, int code) {
        long address = (Long) args[1];
        int width = Bytes.accessWidth(name);
        String type = name.contains("Long")
                ? "Long"
                : name.contains("Double")
                        ? "Double"
                        : name.contains("Int")
                                ? "Int"
                                : name.contains("Float")
                                        ? "Float"
                                        : name.contains("Short")
                                                ? "Short"
                                                : name.contains("Char")
                                                        ? "Char"
                                                        : name.contains("Boolean") ? "Boolean" : "Byte";
        if (width == 0 || name.contains("Object") || name.contains("Reference")) {
            return realSunUnsafe(name, args);
        }
        String place = offHeap.place(ctx, address);
        String key = place + "/" + width;
        String location = "memory" + place;
        boolean reads = name.startsWith("get") && !name.startsWith("getAnd");
        boolean writes = name.startsWith("put");
        Jmm.Mode jm = name.contains("Volatile")
                ? Jmm.Mode.VOLATILE
                : name.contains("Ordered") || name.contains("Release")
                        ? Jmm.Mode.RELEASE
                        : name.contains("Acquire")
                                ? Jmm.Mode.ACQUIRE
                                : name.contains("Opaque")
                                        ? Jmm.Mode.OPAQUE
                                        : reads || writes ? Jmm.Mode.PLAIN : Jmm.Mode.VOLATILE;
        Object[] at = {null, address};
        if (jm != Jmm.Mode.PLAIN || machine.tso.on) {
            // Under X86_64 every access to real memory waits for the thread's buffer: a store buffered here could
            // reach memory after the program had freed it.
            machine.drain(ctx);
        }
        Op op = reads ? Op.use("Unsafe." + name, location) : Op.change("Unsafe." + name, location);
        for (long word = address >> 3; word <= (address + width - 1) >> 3; word++) {
            // An access of another width, or at another address, may touch the same bytes: by the aligned eight bytes.
            Object bytes = "memory word" + offHeap.word(ctx, word);
            op = reads ? op.using(bytes) : op.changing(bytes);
        }
        machine.step(
                ctx,
                machine.barriers(
                        op,
                        reads
                                ? Model.Accessing.LOAD
                                : writes ? Model.Accessing.STORE : Model.Accessing.READ_MODIFY_WRITE,
                        reads || writes ? jm : Handles.rmwMode(name)));
        if (jm != Jmm.Mode.PLAIN) {
            machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
        }
        if (reads || writes) {
            machine.uses.access(ctx, location, jm, reads, writes);
        }
        if (reads) {
            Object actual = offHeapReal(type, width, name, args);
            return machine.model == null
                    ? actual
                    : machine.model.read(
                            ctx, OFF_HEAP, key, actual, jm, -1, null, machine.initialising(ctx), location, null);
        }
        if (!writes
                && name.startsWith("weakCompareAndSet")
                && machine.atomics.spurious(
                        ctx,
                        name,
                        Objects.equals(offHeapReal(type, width, "get" + type, at), args[2]),
                        location,
                        code)) {
            machine.uses.access(ctx, location, Handles.rmwMode(name), true, false);
            return machine.tried(ctx, false);
        }
        Object before = machine.model == null ? null : offHeapReal(type, width, "get" + type, at);
        Object result = machine.model == null || writes
                ? offHeapReal(type, width, name, args)
                : machine.model.updating(
                        ctx,
                        OFF_HEAP,
                        key,
                        before,
                        Handles.rmwMode(name),
                        machine.initialising(ctx),
                        location,
                        value -> offHeapReal(type, width, "put" + type, new Object[] {null, address, value}),
                        () -> offHeapReal(type, width, name, args));
        boolean wrote = writes || Atomics.wrote(name, result, args[2], true);
        if (!writes) {
            machine.uses.access(ctx, location, Handles.rmwMode(name), true, wrote);
        }
        if (machine.model != null) {
            Object after = offHeapReal(type, width, "get" + type, at);
            if (writes) {
                Object holds =
                        machine.model.write(ctx, OFF_HEAP, key, before, after, jm, machine.initialising(ctx), -1);
                if (!Atomics.same(holds, after)) {
                    offHeapReal(type, width, "put" + type, new Object[] {null, address, holds
                    }); // Placed before later writes: memory keeps the last.
                }
            } else {
                Object holds = machine.model.readModifyWrite(
                        ctx,
                        OFF_HEAP,
                        key,
                        before,
                        after,
                        wrote,
                        Handles.rmwMode(name),
                        -1,
                        machine.initialising(ctx),
                        location);
                if (!Atomics.same(holds, after)) { // It came before later writes: memory keeps the last.
                    offHeapReal(type, width, "put" + type, new Object[] {null, address, holds});
                }
            }
        }
        return result;
    }

    /**
     * The access to real off-heap memory, laid out in the run's byte order ({@link SystemRt#nativeOrder}): when that
     * isn't the host's, a value wider than a byte goes in and comes out reversed, so the bytes in memory are the
     * platform's (most significant first on a big-endian one) and a byte read of them, or the JDK's own direct buffer,
     * agrees. An update on the value (compare-and-set, get-and-add) is computed on the reversed bits here: one
     * thread runs at a time, so it is still atomic to the program.
     */
    private static Object offHeapReal(String type, int width, String name, Object[] args) {
        if (width < 2 || !SystemRt.swapsOffHeap() || args.length < 2 || args[0] != null) {
            return realSunUnsafe(name, args);
        }
        Object[] at = {null, args[1]};
        if (name.startsWith("get") && !name.startsWith("getAnd")) {
            return Bytes.reversed(realSunUnsafe(name, args));
        }
        if (name.startsWith("put")) {
            Object[] a = args.clone();
            a[2] = Bytes.reversed(a[2]);
            return realSunUnsafe(name, a);
        }
        Object current = Bytes.reversed(realSunUnsafe("get" + type + "Volatile", at));
        Object[] put = {null, args[1], null};
        if (name.startsWith("compareAndSet")
                || name.startsWith("weakCompareAndSet")
                || name.startsWith("compareAndSwap")) {
            boolean same = Atomics.same(current, args[2]);
            if (same) {
                put[2] = Bytes.reversed(args[3]);
                realSunUnsafe("put" + type + "Volatile", put);
            }
            return same;
        }
        if (name.startsWith("compareAndExchange")) {
            if (Atomics.same(current, args[2])) {
                put[2] = Bytes.reversed(args[3]);
                realSunUnsafe("put" + type + "Volatile", put);
            }
            return current;
        }
        Object next;
        if (name.startsWith("getAndSet")) {
            next = args[2];
        } else if (name.startsWith("getAndAdd")) {
            next = switch (current) {
                case Integer i -> i + (Integer) args[2];
                case Long l -> l + (Long) args[2];
                case Short x -> (short) (x + (Short) args[2]);
                case Character c -> (char) (c + (Character) args[2]);
                default -> throw new UnsupportedOperationException("Unsafe." + name + " off-heap, byte-swapped");
            };
        } else if (name.startsWith("getAndBitwise")) {
            long a = Bytes.toBits(current);
            long b = Bytes.toBits(args[2]);
            long r = name.contains("Or") ? a | b : name.contains("And") ? a & b : a ^ b;
            next = Bytes.elementOf(
                    current.getClass() == Integer.class
                            ? int.class
                            : current.getClass() == Long.class
                                    ? long.class
                                    : current.getClass() == Short.class ? short.class : char.class,
                    r);
        } else {
            throw new UnsupportedOperationException("Unsafe." + name + " off-heap, byte-swapped");
        }
        put[2] = Bytes.reversed(next);
        realSunUnsafe("put" + type + "Volatile", put);
        return current;
    }

    private static final Map<String, Method> SUN_METHODS = new ConcurrentHashMap<>();

    /** The access itself, by the real {@code sun.misc.Unsafe}: its method of that name taking these many arguments. */
    static Object realSunUnsafe(String name, Object[] args) {
        Method m = SUN_METHODS.computeIfAbsent(name + "/" + args.length, k -> {
            for (Method c : sun.misc.Unsafe.class.getMethods()) {
                if (c.getName().equals(name)
                        && c.getParameterCount() == args.length
                        && c.getParameterTypes()[0] == Object.class) {
                    return c;
                }
            }
            return null; // Only jdk.internal.misc.Unsafe has it (getLongUnaligned, putLongRelease).
        });
        if (m == null) {
            Class<?>[] types = null;
            for (Method c : INTERNAL_UNSAFE_CLASS.getMethods()) {
                if (c.getName().equals(name)
                        && c.getParameterCount() == args.length
                        && c.getParameterTypes()[0] == Object.class) {
                    types = c.getParameterTypes();
                }
            }
            if (types == null) {
                throw new UnsupportedOperationException("Unsafe." + name);
            }
            return UnsafeRt.realInternalUnsafe(name, types, args);
        }
        try {
            return m.invoke(SUN_UNSAFE, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
