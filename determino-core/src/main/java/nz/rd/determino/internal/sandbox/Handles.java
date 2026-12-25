package nz.rd.determino.internal.sandbox;

import java.lang.constant.ClassDesc;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * The program's {@code VarHandle} accesses: on fields, on array elements, and through byte views of a
 * {@code byte[]} or a {@code ByteBuffer}. The access mode is the call's, whatever the field's declaration, so a
 * {@code getAcquire} of a plain field is an acquiring read of that field's location, the same location its
 * {@code GETFIELD} reads. Handles made outside the program, or accesses the JDK would refuse, are made for real, as
 * one step that may touch anything.
 */
final class Handles {
    /** How a mode's name ends, if it names an order. Compiled once, for {@code UnsafeAccess.ACCESS_TYPE}'s reason. */
    private static final Pattern MODE_SUFFIX = Pattern.compile("^.*?(Volatile|Acquire|Release|Opaque|Plain)?$");

    private final Machine machine;

    Handles(Machine machine) {
        this.machine = machine;
    }

    /** For each handle called, the calls of its accesses, by mode: each {@code toMethodHandle} makes another. */
    private final Map<VarHandle, ArrayCall[]> calls = new IdentityHashMap<>();

    /** {@code h}'s own access of kind {@code mode}, on memory. */
    private Object call(VarHandle h, VarHandle.AccessMode mode, Object[] args) throws Throwable {
        ArrayCall[] byMode = calls.computeIfAbsent(h, k -> new ArrayCall[MODES]);
        ArrayCall c = byMode[mode.ordinal()];
        if (c == null) {
            byMode[mode.ordinal()] = c = new ArrayCall(h.toMethodHandle(mode));
        }
        return c.call(args);
    }

    private static final int MODES = VarHandle.AccessMode.values().length;

    /** {@link #call}, for an access that throws nothing checked. */
    Object invoke(VarHandle h, VarHandle.AccessMode mode, Object[] args) {
        try {
            return call(h, mode, args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    // ---- VarHandles on fields: the access mode is the call's, whatever the field's declaration ----

    private final Map<String, Integer> handleSites = new HashMap<>();

    /** What a handle is on, and the site its accesses at one place in the code have. */
    private static final class Described {
        final VarHandle handle;
        /** The access's method, and its name for the trace. */
        final String mode;

        final String label;
        /** The method that made it, as {@link VarHandle#describeConstable} names it; "" if it isn't known. */
        final String kind;
        /** A field handle's class and field. */
        final String owner;

        final String field;
        /** Whether that class is one of the JDK's own, which the run leaves alone. */
        final boolean outside;
        /** The field's site as accessed there; -1 until it is asked for. */
        int site = -1;

        Described(VarHandle handle, String mode, String kind, String owner, String field) {
            this.handle = handle;
            this.mode = mode;
            this.label = "VarHandle." + mode;
            this.kind = kind;
            this.owner = owner;
            this.field = field;
            this.outside = owner != null
                    && !owner.startsWith(Program.SURROGATE_BINARY)
                    && !SiteRewriter.isGuest(owner.replace('.', '/'));
        }
    }

    /**
     * By call site, the handle last used there: nearly always the only one. A map, as sites are numbered over the whole
     * program: an array would cost a short run more than it saves.
     */
    private final Map<Integer, Described> describedAt = new HashMap<>();

    private Described described(VarHandle vh, String mode, int callSite) {
        Integer at = callSite;
        Described d = describedAt.get(at);
        if (d == null || d.handle != vh || !d.mode.equals(mode)) {
            d = describe(vh, mode);
            describedAt.put(at, d);
        }
        return d;
    }

    private Described describe(VarHandle vh, String mode) {
        AtomicsRt.HandleField known = AtomicsRt.HANDLES.get(vh);
        if (known != null) {
            return new Described(
                    vh,
                    mode,
                    known.isStatic() ? "staticFieldVarHandle" : "fieldVarHandle",
                    known.owner(),
                    known.name());
        }
        VarHandle.VarHandleDesc described;
        try {
            described = vh.describeConstable().orElse(null);
        } catch (InternalError e) {
            described = null; // An inherited field's handle made where nothing recorded it.
        }
        String kind = described == null ? "" : described.bootstrapMethod().methodName();
        if (!kind.equals("fieldVarHandle") && !kind.equals("staticFieldVarHandle")) {
            return new Described(vh, mode, kind, null, null);
        }
        String owner = ((ClassDesc) described.bootstrapArgsList().get(0)).descriptorString();
        // A copy of a JDK class describes itself by the JDK's name: by that name, the run's is its copy.
        owner = machine.program.loadNameIn(
                owner.substring(1, owner.length() - 1).replace('/', '.'));
        return new Described(vh, mode, kind, owner, described.constantName());
    }

    /** {@link Model#readByTheJvm}, of what {@code vh} reads at {@code coordinates}. */
    void readByTheJvm(Ctx ctx, VarHandle vh, Object[] coordinates) {
        Described d = describe(vh, "get");
        switch (d.kind) {
            case "staticFieldVarHandle" -> machine.memory.readByTheJvm(ctx, null, d.owner + "." + d.field);
            case "fieldVarHandle" -> {
                if (coordinates[0] != null) { // Else it throws.
                    machine.memory.readByTheJvm(ctx, coordinates[0], d.owner + "." + d.field);
                }
            }
            case "arrayVarHandle" -> machine.memory.readByTheJvm(ctx, coordinates[0], "[" + coordinates[1] + "]");
            default -> viewReadByTheJvm(ctx, vh, coordinates);
        }
    }

    /** How many bytes a view of {@code type}, not of single bytes, reads or writes at once. */
    private static int viewWidth(Class<?> type) {
        return type == long.class || type == double.class ? 8 : type == int.class || type == float.class ? 4 : 2;
    }

    /** The same for a byte view: every byte it covers, and all of them as the one location that {@link ByteSpans} makes of them. */
    private void viewReadByTheJvm(Ctx ctx, VarHandle vh, Object[] coordinates) {
        if (coordinates.length != 2 || !(coordinates[1] instanceof Integer index) || !vh.varType().isPrimitive()) {
            return;
        }
        int width = viewWidth(vh.varType());
        Object bytes = coordinates[0];
        if (bytes instanceof ByteBuffer b) {
            if (index < 0 || index > b.limit() - width) {
                return; // It throws.
            }
            if (b.isDirect()) {
                machine.unsafe.readByTheJvm(ctx, address(b) + index, width);
                return;
            }
            if (!b.hasArray()) {
                return; // Read-only: its array isn't to be had.
            }
            bytes = b.array();
            index += b.arrayOffset();
        }
        if (bytes instanceof byte[]) {
            for (int i = index; i < index + width; i++) {
                machine.memory.readByTheJvm(ctx, bytes, "[" + i + "]");
            }
            machine.memory.readByTheJvm(ctx, bytes, "[" + index + ".." + (index + width - 1) + "]");
        }
    }

    private int handleSite(Ctx ctx, Described handle, int callSite) {
        return handleSites.computeIfAbsent(handle.owner + "." + handle.field + "@" + callSite, k -> {
            try {
                int modifiers = machine.world
                        .nodes
                        .node(ctx)
                        .loader
                        .owner(handle.owner)
                        .getDeclaredField(handle.field)
                        .getModifiers();
                return machine.program.sites.field(
                        handle.owner,
                        handle.field,
                        handle.kind.equals("staticFieldVarHandle"),
                        Modifier.isVolatile(modifiers),
                        machine.site(callSite).where(),
                        -1 - callSite,
                        machine.site(callSite).code());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    Object varHandle(Ctx ctx, VarHandle vh, String mode, Object[] args, int callSite) throws Throwable {
        widen(vh, mode, args);
        Described handle = described(vh, mode, callSite);
        String kind = handle.kind;
        if (kind.equals("arrayVarHandle")
                && args.length >= 2
                && args[0] != null
                && args[0].getClass().isArray()
                && args[1] instanceof Integer i) {
            return arrayHandle(ctx, vh, mode, handle.label, args, i, callSite);
        }
        if (!kind.equals("fieldVarHandle") && !kind.equals("staticFieldVarHandle")) {
            Object viewed = byteView(ctx, vh, mode, args, callSite);
            if (viewed != NOT_A_VIEW) {
                return viewed;
            }
            // A handle made outside, or a view's access the JDK refuses: not modelled. One step that may touch
            // anything, on memory, so the
            // thread's buffered stores reach it first (it reads them, and none lands later on top of what it writes).
            machine.drain(ctx);
            machine.step(
                    ctx,
                    Op.change(handle.label, Op.ANYTHING)
                            .at(machine.site(callSite).where()));
            return call(vh, VarHandle.AccessMode.valueFromMethodName(mode), args);
        }
        boolean isStatic = kind.equals("staticFieldVarHandle");
        if (handle.outside) {
            // A field of the JDK's own class (Thread's random probe): not the program's shared state, made for real.
            return call(vh, VarHandle.AccessMode.valueFromMethodName(mode), args);
        }
        String where = machine.site(callSite).where();
        if (handle.site < 0) {
            handle.site = handleSite(ctx, handle, callSite);
        }
        int fieldSite = handle.site;
        Site site = machine.site(fieldSite);
        Object receiver = isStatic ? null : args[0];
        Jmm.Mode m = mode.endsWith("Volatile")
                ? Jmm.Mode.VOLATILE
                : mode.equals("getAcquire")
                        ? Jmm.Mode.ACQUIRE
                        : mode.equals("setRelease")
                                ? Jmm.Mode.RELEASE
                                : mode.endsWith("Opaque") ? Jmm.Mode.OPAQUE : Jmm.Mode.PLAIN;
        if (mode.startsWith("get") && !mode.startsWith("getAnd")) {
            return machine.memory.read(ctx, receiver, site, m, callSite, null, handle.label);
        }
        if (mode.startsWith("set")) {
            machine.memory.write(ctx, receiver, args[args.length - 1], site, m, handle.label);
            return null;
        }
        // A compare-and-set, an exchange, a get-and-update: one locked step on the latest value, made by the
        // JDK's own handle on memory. Under a model it reads the latest write in every mode, and acquires and
        // releases as its mode does.
        machine.beforeReadModifyWrite(ctx, m);
        String location = site.location(receiver == null ? null : machine.names.name(ctx, receiver));
        machine.step(
                ctx,
                machine.barriers(
                        Op.change(handle.label, location).at(where), Model.Accessing.READ_MODIFY_WRITE, rmwMode(mode)));
        machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
        if (machine.atomics.spuriousFailure(
                ctx,
                mode,
                machine.memory.get(site, machine.world.nodes.node(ctx), receiver),
                args[isStatic ? 0 : 1],
                location,
                site.codeId())) {
            machine.uses.access(ctx, location, rmwMode(mode), true, false);
            return machine.tried(ctx, false);
        }
        Object before = machine.memory.get(site, machine.world.nodes.node(ctx), receiver);
        VarHandle.AccessMode strongest = UnsafeAccess.strongest(VarHandle.AccessMode.valueFromMethodName(mode));
        Object result = machine.model == null
                ? call(vh, strongest, args)
                : machine.model.updating(
                        ctx,
                        receiver,
                        machine.program.sites.key(site),
                        before,
                        rmwMode(mode),
                        machine.initialising(ctx),
                        location,
                        value -> machine.memory.set(site, machine.world.nodes.node(ctx), receiver, value),
                        () -> call(vh, strongest, args));
        Object after = machine.memory.get(site, machine.world.nodes.node(ctx), receiver);
        machine.compiler.readModifyWrote(ctx, receiver, machine.program.sites.key(site), before, after);
        boolean wrote =
                Atomics.wrote(mode, result, args[isStatic ? 0 : 1], vh.varType().isPrimitive());
        machine.uses.access(ctx, location, rmwMode(mode), true, wrote);
        if (machine.model != null) {
            Object holds = machine.model.readModifyWrite(
                    ctx,
                    receiver,
                    machine.program.sites.key(site),
                    before,
                    after,
                    wrote,
                    rmwMode(mode),
                    callSite,
                    machine.initialising(ctx),
                    location);
            if (holds != after) { // It came before later writes: memory keeps the last.
                machine.memory.set(site, machine.world.nodes.node(ctx), receiver, holds);
            }
        }
        return Atomics.tried(
                machine, ctx, mode, result, args[isStatic ? 0 : 1], vh.varType().isPrimitive());
    }

    /**
     * Makes {@code args} of the handle's own types, as the JVM does at the call ({@code MethodHandle.asType}): in
     * {@code floats.compareAndSet(o, 0f, 2)} the 2 is an int, which the handle takes as 2.0f. One that doesn't widen is
     * left, for the handle to refuse.
     */
    private static void widen(VarHandle vh, String mode, Object[] args) {
        int values = mode.startsWith("compareAnd") || mode.startsWith("weakCompareAnd")
                ? 2
                : mode.startsWith("set") || mode.startsWith("getAnd") ? 1 : 0;
        int first = args.length - values;
        for (int i = 1; i < first; i++) {
            args[i] = widened(args[i], int.class); // An index.
        }
        if (values > 0) {
            Class<?> type = vh.varType();
            if (type.isPrimitive()) {
                for (int i = Math.max(0, first); i < args.length; i++) {
                    args[i] = widened(args[i], type);
                }
            }
        }
    }

    /** A boxed primitive as a wider {@code type}, by Java's widening conversions; anything else as it is. */
    static Object widened(Object v, Class<?> type) {
        if (v instanceof Character c) {
            return type == int.class || type == long.class || type == float.class || type == double.class
                    ? widened((Object) (int) c, type)
                    : v;
        }
        boolean toInt = v instanceof Byte || v instanceof Short || v instanceof Integer;
        boolean toLong = toInt || v instanceof Long;
        if (type == double.class && (toLong || v instanceof Float)) {
            return ((Number) v).doubleValue();
        }
        if (type == float.class && toLong) {
            return ((Number) v).floatValue();
        }
        if (type == long.class && toInt) {
            return ((Number) v).longValue();
        }
        if (type == int.class && toInt) {
            return ((Number) v).intValue();
        }
        return type == short.class && v instanceof Byte b ? (Object) (short) b : v;
    }

    /** What {@link #byteView} returns for an access it leaves to the handle itself. */
    private static final Object NOT_A_VIEW = new Object();

    /** Each byte view's byte order: whether it is big-endian. */
    private final Map<VarHandle, Boolean> viewOrders = new IdentityHashMap<>();

    private static final long BUFFER_ADDRESS = bufferAddress();

    /** Whether this JDK's views of a heap buffer take any mode but plain: JDK 21's do, JDK 25's throw. */
    private static final boolean HEAP_BUFFER_ATOMICS = heapBufferAtomics();

    private static boolean heapBufferAtomics() {
        try {
            VarHandle view =
                    java.lang.invoke.MethodHandles.byteBufferViewVarHandle(long[].class, ByteOrder.nativeOrder());
            Object unused = view.getVolatile(ByteBuffer.allocate(8), 0);
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static long bufferAddress() {
        try {
            return nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(
                    java.nio.Buffer.class.getDeclaredField("address"));
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Where a direct buffer's memory is. */
    static long address(ByteBuffer direct) {
        return nz.rd.determino.internal.host.HostUnsafe.getLong(direct, BUFFER_ADDRESS);
    }

    /**
     * A byte view's access ({@code MethodHandles.byteArrayViewVarHandle}, {@code byteBufferViewVarHandle}): the
     * {@code Unsafe} access of its type and mode to the bytes it covers, in its byte order: a {@code byte[]}'s or a
     * heap buffer's elements ({@link ByteSpans#spanning}), a direct buffer's memory ({@link UnsafeAccess#offHeap}). Or
     * {@link #NOT_A_VIEW}: not a view, or an access the handle refuses (out of bounds, misaligned for its mode, a
     * mode its type hasn't, a write to a read-only buffer, a heap buffer in any mode but plain from JDK 25), which the
     * handle itself makes, to throw.
     */
    private Object byteView(Ctx ctx, VarHandle vh, String mode, Object[] args, int callSite) {
        List<Class<?>> coordinates = vh.coordinateTypes();
        Class<?> type = vh.varType();
        if (coordinates.size() != 2
                || coordinates.get(1) != int.class
                || !type.isPrimitive()
                || type == byte.class
                || type == boolean.class
                || !(coordinates.get(0) == byte[].class || coordinates.get(0) == ByteBuffer.class)
                || args.length < 2
                || !(args[1] instanceof Integer index)
                || args[0] == null) {
            return NOT_A_VIEW;
        }
        VarHandle.AccessMode accessMode = VarHandle.AccessMode.valueFromMethodName(mode);
        if (!vh.isAccessModeSupported(accessMode)) {
            return NOT_A_VIEW;
        }
        for (int k = 2; k < args.length; k++) {
            if (args[k] == null
                    || java.lang.invoke.MethodType.methodType(args[k].getClass())
                                    .unwrap()
                                    .returnType()
                            != type) {
                return NOT_A_VIEW; // Not of the view's type, nor of one that widens to it.
            }
        }
        int width = viewWidth(type);
        boolean plain = mode.equals("get") || mode.equals("set");
        boolean big = viewOrders.computeIfAbsent(vh, h -> {
            byte[] probe = new byte[8];
            Object target = coordinates.get(0) == byte[].class ? probe : ByteBuffer.wrap(probe);
            invoke(h, VarHandle.AccessMode.SET, new Object[] {target, 0, Bytes.elementOf(type, 1)});
            return probe[0] == 0;
        });
        boolean swap = big != (SystemRt.nativeOrder() == ByteOrder.BIG_ENDIAN);
        String suffix = MODE_SUFFIX.matcher(mode).replaceFirst("$1");
        String op = mode.substring(0, mode.length() - suffix.length());
        String typeName =
                Character.toUpperCase(type.getName().charAt(0)) + type.getName().substring(1);
        String name = (op.equals("set") ? "put" : op) + typeName + suffix;
        Object[] unsafeArgs = args.clone();
        Object array;
        long address;
        if (args[0] instanceof byte[] bytes) {
            if (index < 0 || index > bytes.length - width) {
                return NOT_A_VIEW;
            }
            array = bytes;
            address = nz.rd.determino.internal.host.HostUnsafe.arrayBaseOffset(byte[].class) + index;
        } else {
            ByteBuffer bb = (ByteBuffer) args[0];
            if (index < 0
                    || index > bb.limit() - width
                    || bb.isReadOnly() && !(mode.startsWith("get") && !mode.startsWith("getAnd"))) {
                return NOT_A_VIEW;
            }
            if (bb.isDirect()) {
                array = null;
                address = address(bb) + index;
            } else if (!plain && !HEAP_BUFFER_ATOMICS) {
                return NOT_A_VIEW;
            } else if (bb.hasArray()) {
                array = bb.array();
                index += bb.arrayOffset();
                address = nz.rd.determino.internal.host.HostUnsafe.arrayBaseOffset(byte[].class) + index;
            } else {
                return NOT_A_VIEW;
            }
        }
        if (!plain && address % width != 0) {
            return NOT_A_VIEW;
        }
        String what = "VarHandle." + mode + " at " + index + " of a byte view";
        if (array == null) {
            if (swap && (op.startsWith("getAndAdd") || op.startsWith("getAndBitwise"))) {
                return NOT_A_VIEW; // The JDK's own compare-and-set loop on reversed bytes: left to it, on memory.
            }
            unsafeArgs[0] = null;
            unsafeArgs[1] = address;
            for (int k = 2; k < unsafeArgs.length; k++) {
                unsafeArgs[k] = swap ? Bytes.reversed(unsafeArgs[k], width) : unsafeArgs[k];
            }
            Object r = machine.unsafe.offHeap(
                    ctx, name, unsafeArgs, machine.site(callSite).codeId());
            return swap && r != null && !(r instanceof Boolean) ? Bytes.reversed(r, width) : r;
        }
        unsafeArgs[1] = address;
        return machine.spans.spanning(
                ctx, array, index, 1, width, name, what, unsafeArgs, swap, machine.site(callSite), callSite);
    }

    /**
     * An array element's VarHandle ({@code MethodHandles.arrayElementVarHandle}, an atomic array's): the element is a
     * location, as an {@code AALOAD}'s is, accessed in the call's mode.
     */
    private Object arrayHandle(
            Ctx ctx, VarHandle vh, String mode, String label, Object[] args, int index, int callSite) {
        return elementAccess(
                ctx, vh, VarHandle.AccessMode.valueFromMethodName(mode), label, args, index, callSite, callSite);
    }

    /**
     * One array element accessed in a VarHandle access mode, by an element VarHandle or by {@code Unsafe} (either
     * kind, an offset that is one whole element of the array's own type): the same location as the element's
     * {@code xALOAD} and {@code xASTORE}, so the three mix. Plain (and, with no model, opaque) reads and writes are
     * the instructions' own: buffered under X86_64, scheduled by the compiler layer, torn with {@link MachineConfig.MemoryConfig#wordTearing}.
     * Anything stronger is one step on memory after the thread's buffered stores, read or written through the model
     * in its mode; a compare-and-set, exchange or get-and-update reads the latest value and writes in one step.
     *
     * @param handle the element handle a read-modify-write is made with
     * @param args the array, the index, then the operation's own arguments
     * @param callSite where the access is (its {@code where()}, its faults)
     * @param loadSite the access's own site for the model ({@code -1}: none, as for {@code Unsafe}: no dependency is
     *     taken as known, nothing is hoisted)
     */
    Object elementAccess(
            Ctx ctx,
            VarHandle handle,
            VarHandle.AccessMode accessMode,
            String label,
            Object[] args,
            int index,
            int callSite,
            int loadSite) {
        Object array = args[0];
        Memory.checkIndex(array, index);
        String mode = accessMode.methodName();
        String key = "[" + index + "]";
        String location = machine.names.name(ctx, array) + key;
        String where = machine.site(callSite).where();
        Jmm.Mode m = vhMode(mode);
        boolean plain =
                m == Jmm.Mode.PLAIN || m == Jmm.Mode.OPAQUE && machine.model == null; // Opaque is a plain mov on x86.
        if (mode.startsWith("get") && !mode.startsWith("getAnd")) {
            if (plain) {
                Object read = machine.memory.arrayRead(ctx, array, index, callSite, loadSite, label);
                machine.uses.access(ctx, location, m, true, false);
                return read;
            }
            // On x86 an acquire or volatile load is a plain mov too: it reads the thread's own buffered stores, else
            // memory.
            machine.memory.barrierBefore(ctx, where, m, false);
            machine.step(ctx, machine.barriers(Op.use(label, location).at(where), Model.Accessing.LOAD, m));
            machine.uses.access(ctx, location, m, true, false);
            machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
            Object actual = machine.memory.element(array).get(array, index);
            if (machine.model == null) {
                Object own = machine.tso.forwarded(ctx, array, index, actual);
                return own == Tso.NOT_BUFFERED ? actual : own;
            }
            return machine.model.read(
                    ctx, array, key, actual, m, loadSite, null, machine.initialising(ctx), location, null);
        }
        if (mode.startsWith("set")) {
            Object value = args[args.length - 1];
            if (plain) {
                machine.memory.arrayWrite(ctx, array, index, value, callSite, label);
                machine.uses.access(ctx, location, m, false, true);
                return null;
            }
            Class<?> type = array.getClass().getComponentType();
            if (value != null && !type.isPrimitive() && !type.isInstance(value)) {
                throw new ArrayStoreException(value.getClass().getName());
            }
            if (machine.tso.on && !machine.initialising(ctx)) {
                // x86: a release or opaque store is a plain mov, into the store buffer, in order with the thread's
                // other stores; a volatile one is followed by a locked instruction, which waits for the buffer.
                machine.step(
                        ctx, machine.tso.stored(ctx, Op.change(label, location).at(where)));
                machine.uses.access(ctx, location, m, false, true);
                machine.memory.rewrote(ctx, location, machine.memory.stored(type, value), type.isPrimitive());
                machine.compiler.barrier(ctx);
                machine.tso.buffered(
                        ctx,
                        new Tso.Store(
                                machine.site(callSite), machine.world.nodes.node(ctx), array, index, value, location),
                        false);
                machine.afterStore(ctx, m);
                return null;
            }
            machine.drain(ctx);
            machine.memory.barrierBefore(ctx, where, m, true);
            machine.step(ctx, machine.barriers(Op.change(label, location).at(where), Model.Accessing.STORE, m));
            machine.uses.access(ctx, location, m, false, true);
            machine.memory.rewrote(ctx, location, machine.memory.stored(type, value), type.isPrimitive());
            machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
            Object old = machine.memory.element(array).get(array, index);
            machine.memory.element(array).set(array, index, value);
            if (machine.model != null) {
                Object written = machine.memory.element(array).get(array, index);
                Object holds = machine.model.write(ctx, array, key, old, written, m, machine.initialising(ctx), -1);
                if (holds != written) {
                    machine.memory.element(array).set(array, index, holds); // Placed before later writes.
                }
            }
            return null;
        }
        // A compare-and-set, an exchange, a get-and-update: one locked step on the latest value.
        machine.beforeReadModifyWrite(ctx, m);
        machine.step(
                ctx,
                machine.barriers(
                        Op.change(label, location).at(where), Model.Accessing.READ_MODIFY_WRITE, rmwMode(mode)));
        machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
        if (machine.atomics.spuriousFailure(
                ctx,
                mode,
                machine.memory.element(array).get(array, index),
                args[2],
                location,
                machine.site(callSite).codeId())) {
            machine.uses.access(ctx, location, rmwMode(mode), true, false);
            return machine.tried(ctx, false);
        }
        Object before = machine.memory.element(array).get(array, index);
        Object result = machine.model == null
                ? invoke(handle, UnsafeAccess.strongest(accessMode), args)
                : machine.model.updating(
                        ctx,
                        array,
                        key,
                        before,
                        rmwMode(mode),
                        machine.initialising(ctx),
                        location,
                        value -> machine.memory.element(array).set(array, index, value),
                        () -> invoke(handle, UnsafeAccess.strongest(accessMode), args));
        Object after = machine.memory.element(array).get(array, index);
        machine.compiler.readModifyWrote(ctx, array, key, before, after);
        boolean wrote = Atomics.wrote(mode, result, args[2], handle.varType().isPrimitive());
        machine.uses.access(ctx, location, rmwMode(mode), true, wrote);
        if (machine.model != null) {
            Object holds = machine.model.readModifyWrite(
                    ctx,
                    array,
                    key,
                    before,
                    after,
                    wrote,
                    rmwMode(mode),
                    loadSite,
                    machine.initialising(ctx),
                    location);
            if (holds != after) { // It came before later writes: memory keeps the last.
                machine.memory.element(array).set(array, index, holds);
            }
        }
        return Atomics.tried(
                machine, ctx, mode, result, args[2], handle.varType().isPrimitive());
    }

    /** What a VarHandle access mode orders, by its method's name: a read's or a write's (a read-modify-write's is {@link #rmwMode}). */
    static Jmm.Mode vhMode(String mode) {
        return mode.endsWith("Volatile")
                ? Jmm.Mode.VOLATILE
                : mode.endsWith("Acquire")
                        ? Jmm.Mode.ACQUIRE
                        : mode.endsWith("Release")
                                ? Jmm.Mode.RELEASE
                                : mode.endsWith("Opaque") ? Jmm.Mode.OPAQUE : Jmm.Mode.PLAIN;
    }

    /**
     * A read-modify-write's mode by its method's name, a VarHandle's or an {@code Unsafe}'s
     * ({@code weakCompareAndSetPlain}, {@code getAndAddIntRelease}, {@code compareAndExchangeAcquire}): as its suffix
     * says, else volatile.
     */
    static Jmm.Mode rmwMode(String name) {
        return name.endsWith("Plain")
                ? Jmm.Mode.PLAIN
                : name.endsWith("Acquire")
                        ? Jmm.Mode.ACQUIRE
                        : name.endsWith("Release") ? Jmm.Mode.RELEASE : Jmm.Mode.VOLATILE;
    }
}
